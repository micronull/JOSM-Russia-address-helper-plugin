package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.validation

import org.openstreetmap.josm.command.ChangePropertyCommand
import org.openstreetmap.josm.command.Command
import org.openstreetmap.josm.command.SequenceCommand
import org.openstreetmap.josm.data.osm.OsmPrimitive
import org.openstreetmap.josm.data.osm.Relation
import org.openstreetmap.josm.data.osm.Way
import org.openstreetmap.josm.data.validation.Severity
import org.openstreetmap.josm.data.validation.Test
import org.openstreetmap.josm.data.validation.TestError
import org.openstreetmap.josm.gui.ExtendedDialog
import org.openstreetmap.josm.gui.MainApplication
import org.openstreetmap.josm.gui.progress.ProgressMonitor
import org.openstreetmap.josm.gui.widgets.JMultilineLabel
import org.openstreetmap.josm.gui.widgets.JosmTextField
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.RussiaAddressHelperPlugin
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api.ParsingFlags
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.parsers.ParsedAddress
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.GeometryHelper
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.TagHelper.Companion.splitLongValue
import org.openstreetmap.josm.tools.GBC
import org.openstreetmap.josm.tools.I18n
import org.openstreetmap.josm.tools.ImageProvider
import org.openstreetmap.josm.tools.ImageProvider.ImageSizes
import java.awt.GridBagLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel


class EGRNFuzzyStreetMatchingTest : Test(
    I18n.tr("EGRN fuzzy street match"),
    I18n.tr("EGRN test for parsed street name fuzzy match with OSM")
) {

    private var parsedStreetToPrimitiveMap: Map<String, Pair<Set<OsmPrimitive>, String>> = mutableMapOf()
    private var editedOsmStreetName: String = ""
    private val osmStreetNameEditBox = JosmTextField("")
    private var cacheProcessed = false

    override fun visit(w: Way) {
        visitForPrimitive(w)
    }

    override fun visit(r: Relation) {
        visitForPrimitive(r)
    }

    override fun startTest(progressMonitor: ProgressMonitor?) {
        parsedStreetToPrimitiveMap = mutableMapOf()
        editedOsmStreetName = ""
        osmStreetNameEditBox.text = ""
        cacheProcessed = false
        super.startTest(progressMonitor)
    }

    fun visitForPrimitive(p: OsmPrimitive) {
        if (cacheProcessed) return
        if (!p.isUsable) return
        if (parsedStreetToPrimitiveMap.isNotEmpty()) return
        RussiaAddressHelperPlugin.cache.responses.forEach { entry ->
            val primitive = entry.key
            val addressInfo = entry.value.addressInfo
            val addresses = addressInfo?.addresses ?: listOf()
            addresses.forEach {
                if (addressInfo?.getPreferredAddress() == it) {
                    if (it.flags.contains(ParsingFlags.STREET_NAME_FUZZY_MATCH) && !primitive.hasTag("addr:street")
                        && !entry.value.isIgnored(EGRNTestCode.EGRN_STREET_FUZZY_MATCHING)
                    ) {
                        val parsedStreetName = it.parsedStreet.extractedType?.name + " " + it.parsedStreet.extractedName
                        val osmObjName = it.parsedStreet.name
                        var affectedPrimitives =
                            parsedStreetToPrimitiveMap.getOrDefault(
                                parsedStreetName,
                                Pair(mutableSetOf(), osmObjName)
                            ).first
                        affectedPrimitives = affectedPrimitives.plus(primitive)
                        affectedPrimitives = affectedPrimitives.plus(it.parsedStreet.matchedPrimitives.toSet())
                        parsedStreetToPrimitiveMap = parsedStreetToPrimitiveMap.plus(
                            Pair(
                                parsedStreetName,
                                Pair(affectedPrimitives, osmObjName)
                            )
                        )
                    }
                }
            }
        }
        cacheProcessed = true
    }

    override fun fixError(testError: TestError): Command? {

        val affectedHousenumbers = mutableSetOf<String>()
        val affectedHighways = mutableSetOf<OsmPrimitive>()
        var egrnStreetName = ""
        var osmStreetName = ""
        val affectedAddresses = mutableListOf<ParsedAddress>()
        testError.primitives.forEach {
            if (RussiaAddressHelperPlugin.cache.contains(it)) {
                val addressInfo = RussiaAddressHelperPlugin.cache.get(it)?.addressInfo
                val preferredAddress = addressInfo?.getPreferredAddress()
                affectedAddresses.add(preferredAddress!!)
                egrnStreetName =
                    "${preferredAddress.parsedStreet.extractedType?.name} ${preferredAddress.parsedStreet.extractedName}"
                osmStreetName = preferredAddress.parsedStreet.name
                preferredAddress.parsedHouseNumber.houseNumber.let { it1 -> affectedHousenumbers.add(it1) }
            } else {
                affectedHighways.add(it)
            }
        }

        val p = JPanel(GridBagLayout())
        val label1 = JMultilineLabel(description)
        label1.setMaxWidth(800)
        p.add(label1, GBC.eop().anchor(GBC.CENTER).fill(GBC.HORIZONTAL))
        val infoLabel = JMultilineLabel(
            "Несколько (${affectedHousenumbers.size}) зданий (номера ${affectedHousenumbers.joinToString(", ")})<br> получили из ЕГРН адрес с именем улицы:<br> <b>${egrnStreetName}</b>, <br>" +
                    "который был нечетко сопоставлен с именем улицы, существующей в данных ОСМ:<br><b>${osmStreetName}</b> (${affectedHighways.size} линии).<br>" +
                    "Для разрешения ошибки вы можете присвоить зданиям распознанный адрес,<br> ИЛИ <b>(НЕ РЕКОМЕНДУЕТСЯ)</b>" +
                    "<br> переименовать улицу соответственно полученными из ЕГРН данным и " +
                    "<a href =https://wiki.openstreetmap.org/wiki/RU:%D0%A0%D0%BE%D1%81%D1%81%D0%B8%D1%8F/%D0%A1%D0%BE%D0%B3%D0%BB%D0%B0%D1%88%D0%B5%D0%BD%D0%B8%D0%B5_%D0%BE%D0%B1_%D0%B8%D0%BC%D0%B5%D0%BD%D0%BE%D0%B2%D0%B0%D0%BD%D0%B8%D0%B8_%D0%B4%D0%BE%D1%80%D0%BE%D0%B3>правилам именования улиц в ОСМ</a>" +
                    "<br>В случае переименования улицы убедитесь в правильности наименования улицы по другим источникам!" +
                    "<br>Валидными источниками являются постановления местных органов власти о присвоении наименований улицам." +
                    "<br>(Адрес зданий будет исправлен соответственно.)"
        )
        infoLabel.setMaxWidth(600)

        p.add(infoLabel, GBC.eop().anchor(GBC.CENTER).fill(GBC.HORIZONTAL))

        var labelText = "Полученные из ЕГРН адреса: <br>"

        affectedAddresses.forEach {
            labelText += "${it.egrnAddress},<b> тип: ${if (it.isBuildingAddress()) "здание" else "участок"}</b><br>"
        }

        val egrnAddressesLabel = JMultilineLabel(labelText, false, true)
        egrnAddressesLabel.setMaxWidth(800)
        p.add(egrnAddressesLabel, GBC.eop().anchor(GBC.CENTER).fill(GBC.HORIZONTAL))

        osmStreetNameEditBox.text = egrnStreetName
        p.add(JLabel(I18n.tr("Переименовать улицу в:")), GBC.std())
        editedOsmStreetName = osmStreetNameEditBox.text

        val reversePartsButton = JButton(ImageProvider.get("dialogs/refresh", ImageSizes.SMALLICON))
        reversePartsButton.isEnabled = osmStreetNameEditBox.text.isNotBlank()
        reversePartsButton.toolTipText = "Поменять местами части названия"
        p.add(reversePartsButton, GBC.std().anchor(GBC.CENTER).fill(GBC.NONE).insets(5))
        p.add(osmStreetNameEditBox, GBC.eol().anchor(GBC.CENTER).fill(GBC.HORIZONTAL))
        reversePartsButton.addActionListener {
            run {
                val addressParts = osmStreetNameEditBox.text.split(' ').toMutableList()
                if (addressParts.size > 1) {
                    val first = addressParts.removeFirst()
                    addressParts.add(first)
                    osmStreetNameEditBox.text = addressParts.joinToString(" ")
                }
            }
        }

        val buttonTexts = arrayOf(
            I18n.tr("Assign address by street") + ": $osmStreetName",
            I18n.tr("Rename street"),
            I18n.tr("Cancel")
        )
        val dialog = ExtendedDialog(
            MainApplication.getMainFrame(),
            I18n.tr("Исправление ошибки нечеткого сопоставления"),
            *buttonTexts
        )
        dialog.setContent(p, false)
        dialog.setButtonIcons("dialogs/edit", "dialogs/edit", "cancel")
        dialog.showDialog()

        val answer = dialog.value
        if (answer == 3) {
            return null
        }
        val cmds: MutableList<Command> = mutableListOf()
        if (answer == 1) {
            val filteredPrimitives =
                testError.primitives.filter { RussiaAddressHelperPlugin.cache.contains(it) }.toMutableList()
            val doubled = RussiaAddressHelperPlugin.cleanFromDoublesUsingCache(filteredPrimitives)
            RussiaAddressHelperPlugin.cache.ignoreValidator(doubled, EGRNTestCode.EGRN_STREET_FUZZY_MATCHING)
            filteredPrimitives.forEach {
                val preferredAddress = RussiaAddressHelperPlugin.cache[it]!!.addressInfo?.getPreferredAddress()
                val tags = preferredAddress!!.getOsmAddress().getBaseAddressTagsWithSource().toMutableMap()
                tags.plusAssign(splitLongValue("addr:RU:egrn", preferredAddress.egrnAddress))
                cmds.add(ChangePropertyCommand(listOf(it), tags))
            }
        }

        if (answer == 2) {
            //переименование улицы.
            editedOsmStreetName = osmStreetNameEditBox.text
            val highways = testError.primitives.filter { it.hasTag("highway") }
            highways.forEach {
                cmds.add(ChangePropertyCommand(it, "name", editedOsmStreetName))
                cmds.add(ChangePropertyCommand(it, "source:name", "ЕГРН"))
            }

            val filteredPrimitives =
                testError.primitives.filter { RussiaAddressHelperPlugin.cache.contains(it) }.toMutableList()
            val doubled = RussiaAddressHelperPlugin.cleanFromDoublesUsingCache(filteredPrimitives)
            RussiaAddressHelperPlugin.cache.ignoreValidator(doubled, EGRNTestCode.EGRN_STREET_FUZZY_MATCHING)
            filteredPrimitives.forEach {
                val preferredAddress = RussiaAddressHelperPlugin.cache[it]!!.addressInfo?.getPreferredAddress()
                val tags = preferredAddress!!.getOsmAddress().getBaseAddressTagsWithSource().toMutableMap()
                tags.plusAssign(Pair("addr:street", editedOsmStreetName))
                tags.plusAssign(splitLongValue("addr:RU:egrn", preferredAddress.egrnAddress))
                cmds.add(ChangePropertyCommand(listOf(it), tags))
            }
        }

        if (cmds.isNotEmpty()) {
            val c: Command = SequenceCommand(I18n.tr("Added tags from RussiaAddressHelper FuzzyMatch validator"), cmds)
            return c
        }

        return null
    }

    override fun endTest() {
        parsedStreetToPrimitiveMap.forEach { entry ->
            val errorPrimitives = entry.value.first
            errorPrimitives.forEach {
                RussiaAddressHelperPlugin.cache.markProcessed(
                    it,
                    EGRNTestCode.EGRN_STREET_FUZZY_MATCHING
                )
            }
            val highlightPrimitives: List<OsmPrimitive> =
                errorPrimitives.map { p -> GeometryHelper.getOuterWays(p) }.flatten()
            errors.add(
                TestError.builder(
                    this, Severity.ERROR,
                    EGRNTestCode.EGRN_STREET_FUZZY_MATCHING.code
                )
                    .message(I18n.tr(EGRNTestCode.EGRN_STREET_FUZZY_MATCHING.message) + ": ${entry.key} " + " -> " + entry.value.second)
                    .primitives(errorPrimitives)
                    .highlight(highlightPrimitives)
                    .build()
            )
        }
        super.endTest()
    }

    override fun isFixable(testError: TestError): Boolean {
        return testError.tester is EGRNFuzzyStreetMatchingTest
    }

}