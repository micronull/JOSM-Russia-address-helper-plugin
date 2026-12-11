package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.validation

import org.apache.commons.lang3.StringUtils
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
import org.openstreetmap.josm.gui.widgets.JMultilineLabel
import org.openstreetmap.josm.gui.widgets.JosmTextField
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.RussiaAddressHelperPlugin
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api.ParsingFlags
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.parsers.ParsedAddress
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.MassActionSettingsReader.Companion.EGRN_MASS_ACTION_NEW_PROCESS
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.GeometryHelper
import org.openstreetmap.josm.tools.GBC
import org.openstreetmap.josm.tools.I18n
import org.openstreetmap.josm.tools.ImageProvider
import org.openstreetmap.josm.tools.ImageProvider.ImageSizes
import org.openstreetmap.josm.tools.Logging
import java.awt.Dimension
import java.awt.GridBagLayout
import java.awt.event.ActionEvent
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities


class EGRNStreetNotFoundTest : Test(
    I18n.tr("EGRN street not found"),
    I18n.tr("EGRN test for not found OSM street")
) {

    private var parsedStreetToPrimitiveMap: Map<String, Set<OsmPrimitive>> = mutableMapOf()

    override fun visit(w: Way) {
        visitForPrimitive(w)
    }

    override fun visit(r: Relation) {
        visitForPrimitive(r)
    }

    private fun visitForPrimitive(p: OsmPrimitive) {
        if (!p.isUsable) return
        if (parsedStreetToPrimitiveMap.isNotEmpty()) return
        //собираем в мапу домики которые не сопоставились, ключ - распознанное имя улицы
        RussiaAddressHelperPlugin.cache.responses.forEach { entry ->
            val primitive = entry.key
            val addressInfo = entry.value.addressInfo?: return@forEach
            val addresses = addressInfo.addresses
            addresses.forEach {
                if (it.flags.contains(ParsingFlags.CANNOT_FIND_STREET_OBJECT_IN_OSM)
                    && (StringUtils.isNotBlank(it.parsedHouseNumber.houseNumber))
                    && (!entry.value.isIgnored(EGRNTestCode.EGRN_NOT_MATCHED_OSM_STREET))
                    && !primitive.hasTag("addr:street")
                ) {
                    val parsedStreetName = it.parsedStreet.extractedType?.name + " " + it.parsedStreet.extractedName
                    var affectedPrimitives = parsedStreetToPrimitiveMap.getOrDefault(parsedStreetName, mutableSetOf())
                    affectedPrimitives = affectedPrimitives.plus(primitive)
                    parsedStreetToPrimitiveMap = parsedStreetToPrimitiveMap.plus(
                        Pair(parsedStreetName, affectedPrimitives)
                    )
                }
            }
        }

    }

    override fun fixError(testError: TestError): Command? {
        try {
            var egrnStreetName = ""
            val affectedHousenumbers = mutableListOf<String>()
            val affectedAddresses = mutableListOf<ParsedAddress>()
            testError.primitives.forEach { primitive ->
                if (RussiaAddressHelperPlugin.cache.contains(primitive)) {
                    val addresses = RussiaAddressHelperPlugin.cache[primitive]?.addressInfo?.addresses
                    if (addresses != null) {
                        val filteredAddresses =
                            addresses.filter { it.flags.contains(ParsingFlags.CANNOT_FIND_STREET_OBJECT_IN_OSM) }
                        val preferredAddress: ParsedAddress = filteredAddresses.first()
                        affectedAddresses.addAll(filteredAddresses)
                        egrnStreetName =
                            "${preferredAddress.parsedStreet.extractedType?.name} ${preferredAddress.parsedStreet.extractedName}"
                        preferredAddress.parsedHouseNumber.houseNumber.let { it1 -> affectedHousenumbers.add(it1) }
                    }
                }
            }

            val p = JPanel(GridBagLayout())
            val label1 = JMultilineLabel(description)
            label1.setMaxWidth(800)
            p.add(label1, GBC.eop().anchor(GBC.CENTER).fill(GBC.HORIZONTAL))
            affectedHousenumbers.sort()
            val infoLabel = JMultilineLabel(
                "Несколько (${affectedHousenumbers.size}) зданий (номера ${affectedHousenumbers.joinToString(", ")})" +
                        "<br> получили из ЕГРН адрес с именем улицы: <b>${egrnStreetName}</b>,<br>" +
                        "который не был сопоставлен с улицей, существующей в данных ОСМ.<br>" +
                        "Для разрешения ошибки вы можете вручную присвоить линии улицы имя согласно соответственно полученными из ЕГРН данным и<br> " +
                        "<a href =https://wiki.openstreetmap.org/wiki/RU:%D0%A0%D0%BE%D1%81%D1%81%D0%B8%D1%8F/%D0%A1%D0%BE%D0%B3%D0%BB%D0%B0%D1%88%D0%B5%D0%BD%D0%B8%D0%B5_%D0%BE%D0%B1_%D0%B8%D0%BC%D0%B5%D0%BD%D0%BE%D0%B2%D0%B0%D0%BD%D0%B8%D0%B8_%D0%B4%D0%BE%D1%80%D0%BE%D0%B3>правилам именования улиц в ОСМ</a>" +
                        "<br>(Кратко - прилагательное впереди, существительное сзади - Солнечная улица, улица Труда)" +
                        "<br><b>ИЛИ выберите линию улицы ДО</b> запуска исправления ошибки" +
                        "<br>" +
                        "<br>Если в ЕГРН содержится некорректное имя, не сопоставляемое плагином с именем улицы, " +
                        "<br>можно присвоить линии улицы тэг <b>egrn_name = $egrnStreetName</b> чтобы форсировать сопоставление",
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

            val dataSet: DataSet =
                MainApplication.getLayerManager().editDataSet //OsmDataManager.getInstance().editDataSet
            Logging.error("EGRN Plugin EgrnStreetNotFound fix found null EditDataSet")
            val selectedToProcess = dataSet.selected.toList()
            val isStreetWaySelected =
                selectedToProcess.isNotEmpty() && selectedToProcess.all { it -> it is Way && it.hasKey("highway") }
            val osmStreetNameEditBox = JosmTextField(egrnStreetName)
            osmStreetNameEditBox.isEnabled = isStreetWaySelected
            osmStreetNameEditBox.preferredSize = Dimension(100, 20)

            val reversePartsButton = JButton(ImageProvider.get("dialogs/refresh", ImageSizes.SMALLICON))
            reversePartsButton.isEnabled = isStreetWaySelected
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

            val button1Text = if (isStreetWaySelected) "Name selected street and retry" else "Retry address matching"
            val buttonTexts = arrayOf(
                I18n.tr(button1Text),
                I18n.tr("Ignore error"),
                I18n.tr("Cancel")
            )
            val dialog = ExtendedDialog(
                MainApplication.getMainFrame(),
                I18n.tr("Исправление адресов, для которых не найдена улица в ОСМ"),
                *buttonTexts
            )
            dialog.setContent(p, false)
            dialog.setButtonIcons("dialogs/edit", "dialogs/edit", "cancel")
            dialog.showDialog()

            val answer = dialog.value
            if (answer == 3) {
                return null
            }
            if (answer == 2) {
                RussiaAddressHelperPlugin.cache.ignoreValidator(
                    testError.primitives,
                    EGRNTestCode.getByCode(testError.code)!!
                )
                return null
            }

            if (answer == 1) {
                val streetName = if (isStreetWaySelected) osmStreetNameEditBox.text else null
                val selectedSnapshot = selectedToProcess.toList()

                SwingUtilities.invokeLater {
                    if (streetName != null) {
                        val cmds = selectedSnapshot.map { ChangePropertyCommand(it, "name", streetName) }
                        UndoRedoHandler.getInstance().add(
                            SequenceCommand(I18n.tr("Assigned street name from EGRN"), cmds)
                        )
                    }
                    if (EGRN_MASS_ACTION_NEW_PROCESS.get()) {
                        RussiaAddressHelperPlugin.selectAction.massRequestForSelection(
                            testError.primitives.toList()
                        ) { command, _ ->
                            command?.let { UndoRedoHandler.getInstance().add(it) }
                            val toValidate = RussiaAddressHelperPlugin.cache.responses.keys
                                .filter { !it.isDeleted }
                            RussiaAddressHelperPlugin.runEgrnValidation(toValidate)
                        }
                    } else {
                        RussiaAddressHelperPlugin.runFixAfterDatasetUpdate {
                            dataSet.setSelected(testError.primitives)
                            RussiaAddressHelperPlugin.selectAction.actionPerformed(
                                ActionEvent(this, 0, "")
                            )
                            return@runFixAfterDatasetUpdate null
                        }
                    }
                }
                return null
            }
            return null
        } catch (ex: Exception) {
            Logging.error("EGRN fix failed"); Logging.error(ex)
            return null
        }
    }

    override fun endTest() {
        parsedStreetToPrimitiveMap.forEach { (parsedName, primitives) ->
            RussiaAddressHelperPlugin.cache.markProcessed(primitives, EGRNTestCode.EGRN_NOT_MATCHED_OSM_PLACE)
            val highlightPrimitives: List<OsmPrimitive> = primitives.map { p ->
                GeometryHelper.getOuterWays(p)
            }.flatten()
            errors.add(
                TestError.builder(
                    this, Severity.ERROR,
                    EGRNTestCode.EGRN_NOT_MATCHED_OSM_STREET.code
                )
                    .message(I18n.tr(EGRNTestCode.EGRN_NOT_MATCHED_OSM_STREET.message) + ": $parsedName")
                    .primitives(primitives)
                    .highlight(highlightPrimitives)
                    .build()
            )
        }
        parsedStreetToPrimitiveMap = mutableMapOf()
        super.endTest()
    }

    override fun isFixable(testError: TestError): Boolean {
        return testError.tester is EGRNStreetNotFoundTest
    }

}