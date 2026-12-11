package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.validation

import org.openstreetmap.josm.command.ChangePropertyCommand
import org.openstreetmap.josm.command.Command
import org.openstreetmap.josm.command.SequenceCommand
import org.openstreetmap.josm.data.UndoRedoHandler
import org.openstreetmap.josm.data.osm.*
import org.openstreetmap.josm.data.validation.Severity
import org.openstreetmap.josm.data.validation.Test
import org.openstreetmap.josm.data.validation.TestError
import org.openstreetmap.josm.gui.ExtendedDialog
import org.openstreetmap.josm.gui.MainApplication
import org.openstreetmap.josm.gui.progress.ProgressMonitor
import org.openstreetmap.josm.gui.widgets.JMultilineLabel
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.RussiaAddressHelperPlugin
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api.ParsingFlags
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.parsers.ParsedAddress
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.MassActionSettingsReader.Companion.EGRN_MASS_ACTION_NEW_PROCESS
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.GeometryHelper
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.TagHelper.Companion.splitLongValue
import org.openstreetmap.josm.tools.GBC
import org.openstreetmap.josm.tools.I18n
import java.awt.GridBagLayout
import java.awt.event.ActionEvent
import javax.swing.JPanel
import javax.swing.SwingUtilities


class EGRNFuzzyOrInitialsPlaceMatchTest : Test(
    I18n.tr("EGRN fuzzy or initials place match"),
    I18n.tr("EGRN test for parsed place name fuzzy/without initials match with OSM")
) {

    private var parsedPlaceToPrimitiveMap: Map<Pair<String, EGRNTestCode>, Pair<Set<OsmPrimitive>, String>> =
        mutableMapOf()
    private var cacheScanned :Boolean = false

    override fun visit(w: Way) {
        visitForPrimitive(w)
    }

    override fun visit(r: Relation) {
        visitForPrimitive(r)
    }

    override fun startTest(progressMonitor: ProgressMonitor?) {
        parsedPlaceToPrimitiveMap = mutableMapOf()
        cacheScanned = false
        super.startTest(progressMonitor)
    }

    fun visitForPrimitive(p: OsmPrimitive) {
        if (cacheScanned) return
        if (!p.isUsable) return
        if (parsedPlaceToPrimitiveMap.isNotEmpty()) return

        //составляем мапу из всех place с которыми было нечеткое или инициальное совпадение при парсинге адресов
        RussiaAddressHelperPlugin.cache.responses.forEach { entry ->
            val primitive = entry.key
            val addressInfo = entry.value.addressInfo
            val address = addressInfo?.getPreferredAddress()

            if (address != null && !(primitive.hasTag("addr:place") || primitive.hasTag("addr:street"))) {
                val code: EGRNTestCode = if (address.flags.contains(ParsingFlags.PLACE_NAME_FUZZY_MATCH)
                    && !entry.value.isIgnored(EGRNTestCode.EGRN_PLACE_FUZZY_MATCHING)) {
                    EGRNTestCode.EGRN_PLACE_FUZZY_MATCHING
                } else if (address.flags.contains(ParsingFlags.PLACE_NAME_INITIALS_MATCH)
                    && !entry.value.isIgnored(EGRNTestCode.EGRN_PLACE_MATCH_WITHOUT_INITIALS)) {
                    EGRNTestCode.EGRN_PLACE_MATCH_WITHOUT_INITIALS
                } else {
                    return@forEach
                }
                val parsedPlaceName = address.parsedPlace.extractedType?.name + " " + address.parsedPlace.extractedName
                val osmObjName = address.parsedPlace.name
                var affectedPrimitives =
                    parsedPlaceToPrimitiveMap.getOrDefault(
                        Pair(parsedPlaceName, code),
                        Pair(mutableSetOf(), osmObjName)
                    ).first
                affectedPrimitives = affectedPrimitives.plus(primitive)
                affectedPrimitives = affectedPrimitives.plus(address.parsedStreet.matchedPrimitives.toSet())
                parsedPlaceToPrimitiveMap = parsedPlaceToPrimitiveMap.plus(
                    Pair(
                        Pair(parsedPlaceName, code),
                        Pair(affectedPrimitives, osmObjName)
                    )
                )
            }
        }
        cacheScanned = true
    }

    override fun fixError(testError: TestError): Command? {
        val affectedHousenumbers = mutableSetOf<String>()
        var egrnPlaceName = ""
        var egrnPlaceType = ""
        var osmPlaceName = ""
        val affectedAddresses = mutableListOf<ParsedAddress>()
        testError.primitives.forEach {
            if (RussiaAddressHelperPlugin.cache.responses[it] != null) {
                val addressInfo = RussiaAddressHelperPlugin.cache.responses[it]?.addressInfo
                val preferredAddress = addressInfo?.getPreferredAddress()
                egrnPlaceName = preferredAddress!!.parsedPlace.extractedName
                egrnPlaceType = preferredAddress.parsedPlace.extractedType!!.name
                osmPlaceName = preferredAddress.parsedPlace.name
                affectedAddresses.add(preferredAddress)
                preferredAddress.parsedHouseNumber.houseNumber.let { it1 -> affectedHousenumbers.add(it1) }
            }
        }

        val p = JPanel(GridBagLayout())
        val label1 = JMultilineLabel(description)
        label1.setMaxWidth(800)
        p.add(label1, GBC.eop().anchor(GBC.CENTER).fill(GBC.HORIZONTAL))
        val errorCode = EGRNTestCode.getByCode(testError.code)
        val reason = if (errorCode == EGRNTestCode.EGRN_PLACE_FUZZY_MATCHING) {
            "нечетко сопоставлен"
        } else {
            "сопоставлен без учета инициалов"
        }
        val infoLabel = JMultilineLabel(
            "Несколько (${affectedHousenumbers.size}) зданий (номера ${affectedHousenumbers.joinToString(", ")})" +
                    "<br> получили из ЕГРН адрес с именем места:<br> <b>${egrnPlaceName}</b>, ($egrnPlaceType) " +
                    "<br>который был $reason с именем места, существующего в данных ОСМ:<br><b>${osmPlaceName}</b>" +
                    "<br>Для разрешения ошибки вы можете присвоить зданиям распознанный адрес," +
                    "<br> или повторить сопоставление после исправления названия места." +
                    "<br>В случае переименования места убедитесь в правильности наименования места по другим источникам!" +
                    "<br>Валидными источниками являются постановления местных органов власти." +
                    "<br>(Адрес зданий будет исправлен соответственно.)",
            false,
            true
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

        val buttonTexts = arrayOf(
            I18n.tr("Assign address by place") + ": $osmPlaceName",
            I18n.tr("Retry match with place"),
            I18n.tr("Cancel")
        )
        val dialog = ExtendedDialog(
            MainApplication.getMainFrame(),
            I18n.tr("Исправление ошибки - адрес был $reason"),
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
            val doubles = RussiaAddressHelperPlugin.cleanFromDoublesUsingCache(filteredPrimitives)
            RussiaAddressHelperPlugin.cache.ignoreValidator(doubles, EGRNTestCode.getByCode(testError.code)!!)
            filteredPrimitives.forEach {
                val preferredAddress = RussiaAddressHelperPlugin.cache.responses[it]!!.addressInfo!!.getPreferredAddress()
                val tags = preferredAddress!!.getOsmAddress().getBaseAddressTagsWithSource().toMutableMap()
                tags.plusAssign(splitLongValue("addr:RU:egrn", preferredAddress.egrnAddress))
                cmds.add(ChangePropertyCommand(listOf(it), tags))
            }
        }

        if (answer == 2) {
            SwingUtilities.invokeLater {
                if (EGRN_MASS_ACTION_NEW_PROCESS.get()) {
                    RussiaAddressHelperPlugin.selectAction.massRequestForSelection(testError.primitives.toList()) { command, _ ->
                        command?.let { UndoRedoHandler.getInstance().add(it) }
                        val toValidate = RussiaAddressHelperPlugin.cache.responses.keys.filter { !it.isDeleted }
                        RussiaAddressHelperPlugin.runEgrnValidation(toValidate)
                    }
                } else {
                    RussiaAddressHelperPlugin.runFixAfterDatasetUpdate {
                        val dataSet = OsmDataManager.getInstance().editDataSet
                        if (dataSet != null) {
                            dataSet.setSelected(testError.primitives)
                            RussiaAddressHelperPlugin.selectAction.actionPerformed(ActionEvent(this, 0, ""))
                        }
                        return@runFixAfterDatasetUpdate null
                    }
                }
            }
                return null
        }

        if (cmds.isNotEmpty()) {
            val c: Command = SequenceCommand(
                I18n.tr("Added tags from RussiaAddressHelper Place has Fuzzy or Initials Match validator"),
                cmds
            )
            return c
        }

        return null
    }

    override fun endTest() {
        parsedPlaceToPrimitiveMap.forEach { entry ->
            val errorPrimitives = entry.value.first
            val errorCode = entry.key.second
            val message: String = if (errorCode == EGRNTestCode.EGRN_PLACE_FUZZY_MATCHING) {
                EGRNTestCode.EGRN_PLACE_FUZZY_MATCHING.message
            } else {
                EGRNTestCode.EGRN_PLACE_MATCH_WITHOUT_INITIALS.message
            }

            RussiaAddressHelperPlugin.cache.markProcessed(errorPrimitives, errorCode)
            val highlightPrimitives: List<OsmPrimitive> = errorPrimitives.map { p -> GeometryHelper.getOuterWays(p)}.flatten()
            errors.add(
                TestError.builder(
                    this, Severity.ERROR,
                    errorCode.code
                )
                    .message(I18n.tr(message) + ": ${entry.key.first} " + " -> " + entry.value.second)
                    .primitives(errorPrimitives)
                    .highlight(highlightPrimitives)
                    .build()
            )
        }
        super.endTest()
    }

    override fun isFixable(testError: TestError): Boolean {
        return testError.tester is EGRNFuzzyOrInitialsPlaceMatchTest
    }

}