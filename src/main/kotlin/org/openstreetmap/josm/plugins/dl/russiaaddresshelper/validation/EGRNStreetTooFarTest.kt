package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.validation

import org.openstreetmap.josm.command.ChangePropertyCommand
import org.openstreetmap.josm.command.Command
import org.openstreetmap.josm.command.SequenceCommand
import org.openstreetmap.josm.data.osm.*
import org.openstreetmap.josm.data.validation.Severity
import org.openstreetmap.josm.data.validation.Test
import org.openstreetmap.josm.data.validation.TestError
import org.openstreetmap.josm.gui.ExtendedDialog
import org.openstreetmap.josm.gui.MainApplication
import org.openstreetmap.josm.gui.progress.ProgressMonitor
import org.openstreetmap.josm.gui.widgets.JMultilineLabel
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.RussiaAddressHelperPlugin
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.parsers.ParsedAddress
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.ValidationSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.GeometryHelper
import org.openstreetmap.josm.tools.GBC
import org.openstreetmap.josm.tools.Geometry.getClosestPrimitive
import org.openstreetmap.josm.tools.Geometry.getDistance
import org.openstreetmap.josm.tools.I18n
import org.openstreetmap.josm.tools.Logging
import java.awt.Dimension
import java.awt.GridBagLayout
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.ScrollPaneConstants
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

class EGRNStreetTooFarTest : Test(
    I18n.tr("EGRN street too far"),
    I18n.tr("EGRN street way too far from street in OSM")
) {

    private var parsedStreetToPrimitiveMap: Map<String, Set<OsmPrimitive>> = mutableMapOf()
    private var parsedStreetToDistance: Map<String, Pair<Double, Double>> = mutableMapOf()
    private var cacheScanned = false

    override fun startTest( progressMonitor : ProgressMonitor) {
        parsedStreetToPrimitiveMap = mutableMapOf()
        parsedStreetToDistance = mutableMapOf()
        cacheScanned = false
        super.startTest(progressMonitor)
    }

    override fun visit(w: Way) {
        visitForPrimitive(w)
    }

    override fun visit(r: Relation) {
        visitForPrimitive(r)
    }

    private fun visitForPrimitive(p: OsmPrimitive) {
        if (cacheScanned) return
        if (!p.isUsable) return
        if (!RussiaAddressHelperPlugin.cache.contains(p)) return
        if (parsedStreetToPrimitiveMap.isEmpty()) {
            cacheScanned = true
            RussiaAddressHelperPlugin.cache.responses.forEach { entry ->
                val primitive = entry.key
                val validAddresses = entry.value.addressInfo?.getValidAddresses()?.filter { it.isMatchedByStreet() }
                if (validAddresses.isNullOrEmpty() || entry.value.isIgnored(EGRNTestCode.EGRN_STREET_FOUND_TOO_FAR)) return@forEach

                validAddresses.forEach {
                    val parsedStreet = it.parsedStreet
                    val matchingPrimitives = parsedStreet.getMatchingPrimitives()
                    if (matchingPrimitives.isEmpty()) {
                        Logging.warn("EGRN PLUGIN: Parent too far validator got street name ${parsedStreet.name}, but have no matched primitives! ")
                    } else {
                        val centroidNode = Node(GeometryHelper.getPrimitiveCentroid(primitive))
                        val closestStreet = getClosestPrimitive(centroidNode, matchingPrimitives)
                        //существуют ли улицы, заданные ТОЛЬКО отношениями?
                        val closestStreetNode = getClosestPrimitive(centroidNode, (closestStreet as Way).nodes)
                        val distanceToWay = getDistance(centroidNode, closestStreet)
                        val distanceToNode = getDistance(
                            centroidNode,
                            closestStreetNode
                        )
                        val distance = min(distanceToNode, distanceToWay)
                        if (distance > ValidationSettingsReader.DISTANCE_FOR_STREET_WAY_SEARCH.get()
                        ) {
                            val streetName = parsedStreet.name
                            var affectedPrimitives = parsedStreetToPrimitiveMap.getOrDefault(streetName, mutableSetOf())
                            affectedPrimitives = affectedPrimitives.plus(primitive)
                            parsedStreetToPrimitiveMap =
                                parsedStreetToPrimitiveMap.plus(Pair(streetName, affectedPrimitives))
                            val minMaxDistance = parsedStreetToDistance.getOrDefault(streetName, 100000.0 to 0.0)
                            val max = max(minMaxDistance.second, distance)
                            val min = min(minMaxDistance.first, distance)
                            parsedStreetToDistance = parsedStreetToDistance.plus(Pair(streetName, min to max))
                        }
                    }
                }
            }
        }
    }

    override fun endTest() {
        parsedStreetToPrimitiveMap.forEach { (parsedName, primitives) ->
            RussiaAddressHelperPlugin.cache.markProcessed(primitives, EGRNTestCode.EGRN_STREET_FOUND_TOO_FAR)
            val highlightPrimitives: List<OsmPrimitive> = primitives.map { p ->
                GeometryHelper.getOuterWays(p)
            }.flatten()
            val minMax = parsedStreetToDistance[parsedName]!!
            val averageDistance = (minMax.first + minMax.second) / 2
            errors.add(
                TestError.builder(
                    this, Severity.ERROR,
                    EGRNTestCode.EGRN_STREET_FOUND_TOO_FAR.code
                )
                    .message(I18n.tr(EGRNTestCode.EGRN_STREET_FOUND_TOO_FAR.message) + ": $parsedName (${averageDistance.roundToLong()} м)")
                    .primitives(primitives)
                    .highlight(highlightPrimitives)
                    .build()
            )
        }
        super.endTest()
    }

    override fun fixError(testError: TestError): Command? {
        val affectedAddresses = mutableListOf<ParsedAddress>()
        testError.primitives.forEach {
            if (RussiaAddressHelperPlugin.cache.contains(it)) {
                val addressInfo = RussiaAddressHelperPlugin.cache[it]?.addressInfo
                if (addressInfo != null) {
                    affectedAddresses.add(addressInfo.getPreferredAddress()!!)
                }
            }
        }

        val primitive =
            testError.primitives.find { RussiaAddressHelperPlugin.cache[it] != null } //должен быть в каждой ошибке только 1 примитив
        if (primitive == null) {
            Logging.error("EGRN PLUGIN trying to fix buildings without EGRN response")
            return null
        }
        val parsedResponse = RussiaAddressHelperPlugin.cache[primitive]!!
        val parsedAddress = parsedResponse.addressInfo!!

        val egrnTestCode = EGRNTestCode.getByCode(testError.code)
        val errorMessage = testError.message

        if (egrnTestCode != EGRNTestCode.EGRN_STREET_FOUND_TOO_FAR) {
            Logging.error("EGRN Street Too Far validator ran at error with wrong code: ${egrnTestCode!!.name}")
            return null
        }
        val osmObjectName = parsedAddress.getPreferredAddress()!!.parsedStreet.name
            val errorText =
                "$errorMessage<br>Здания получили из ЕГРН адрес с именем улицы: <b>${osmObjectName}</b>," +
                        "<br>линия которой в ОСМ находится слишком далеко (более заданного в настройках расстояния " +
                        "в ${ValidationSettingsReader.DISTANCE_FOR_STREET_WAY_SEARCH.get()} метров)" +
                        "<br>Присвойте это имя более близко расположенной линии проезжей части," +
                        " или, если ее действительно нет рядом - проигнорируйте эту ошибку." +
                        "<br>ИЛИ <b>выделите линии улицы</b> для переименования <b>ПЕРЕД</b> запуском" +
                        "исправления этой ошибки"


        val p = JPanel(GridBagLayout())
        val label1 = JMultilineLabel(description)
        label1.setMaxWidth(800)
        p.add(label1, GBC.eop().anchor(GBC.CENTER).fill(GBC.HORIZONTAL))

        val infoLabel = JMultilineLabel(
            errorText,
            false,
            true
        )
        infoLabel.setMaxWidth(800)

        p.add(infoLabel, GBC.eop().anchor(GBC.CENTER).fill(GBC.HORIZONTAL))

        var labelText = "Полученные из ЕГРН адреса: <br>"
        affectedAddresses.forEach {
            labelText += "${it.egrnAddress},<b> тип: ${if (it.isBuildingAddress()) "здание" else "участок"}</b><br>"
        }
        val egrnAddressesLabel = JMultilineLabel(labelText, false, true)
        egrnAddressesLabel.setMaxWidth(800)
        val addressesScroll = JScrollPane(egrnAddressesLabel)
        addressesScroll.preferredSize = Dimension(780, 220)
        addressesScroll.verticalScrollBarPolicy = ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED
        addressesScroll.horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        p.add(addressesScroll, GBC.eop().anchor(GBC.CENTER).fill(GBC.BOTH))


        val dataSet: DataSet = OsmDataManager.getInstance().editDataSet
        val selectedToProcess = dataSet.selected.toList()
        val isStreetWaySelected =
            selectedToProcess.isNotEmpty() && selectedToProcess.all { it -> it is Way && it.hasKey("highway") }
        if (isStreetWaySelected) {
            val nameLabel = JLabel(I18n.tr("Name of street to be assigned") + ": $osmObjectName")
            p.add(nameLabel, GBC.std())
        }

        val buttonList = mutableListOf(
            I18n.tr("Add name to selected ways"),
            I18n.tr("Ignore error"),
            I18n.tr("Cancel")
        )
        if (!isStreetWaySelected) {
            buttonList.removeAt(0)
        }
        val buttonTexts = buttonList.toTypedArray()
        val dialog = ExtendedDialog(
            MainApplication.getMainFrame(),
            I18n.tr("Исправление ошибки валидации геометрии"),
            *buttonTexts
        )
        dialog.setContent(p, false)
        if (isStreetWaySelected) {
            dialog.setButtonIcons("dialogs/edit", "dialogs/edit", "cancel")
        } else {
            dialog.setButtonIcons("dialogs/edit", "cancel")
        }

        dialog.showDialog()

        val answer = if (isStreetWaySelected) dialog.value else dialog.value + 1
        if (answer == 1) {
            //нужна ли ре-валидация после изменения имени?  если да, то нужен блок invokeLater
            val selectedSnapshot = selectedToProcess.toList()
            val cmds = selectedSnapshot.map { ChangePropertyCommand(it, "name", osmObjectName) }
            return SequenceCommand(I18n.tr("Assigned street name from EGRN"), cmds)
        }
        if (answer == 2) {
            RussiaAddressHelperPlugin.cache.ignoreValidator(
                testError.primitives,
                EGRNTestCode.getByCode(testError.code)!!
            )
            return null
        }
        if (answer == 3) {
            return null
        }
        return null
    }

    override fun isFixable(testError: TestError): Boolean {
        return testError.tester is EGRNStreetTooFarTest
    }
}