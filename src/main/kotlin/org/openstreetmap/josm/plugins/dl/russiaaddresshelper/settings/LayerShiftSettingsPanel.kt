package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings

import org.openstreetmap.josm.gui.widgets.JosmComboBox
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.RussiaAddressHelperPlugin
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.LayerShiftSettingsReader
import org.openstreetmap.josm.tools.GBC
import org.openstreetmap.josm.tools.I18n
import java.awt.GridBagLayout
import javax.swing.*

class LayerShiftSettingsPanel : JPanel(GridBagLayout()) {
    private val shiftLayerCoordinatesShiftLabel =
        JLabel(I18n.tr("Enable requested coordinates shift for requests according to the layer:"))
    private val shiftLayerCombo: JosmComboBox<String> = JosmComboBox()

    private val enableShiftForAllLayers = JCheckBox(I18n.tr("Shift all EGRN layers together with selected shift layer"))

    init {
        val panel: JPanel = this
        panel.border = BorderFactory.createEmptyBorder(5, 5, 5, 5)

        panel.add(shiftLayerCoordinatesShiftLabel)

        panel.add(shiftLayerCombo, GBC.eol().insets(10, 0, 0, 0))

        fillComboWithLayers()

        enableShiftForAllLayers.isSelected = LayerShiftSettingsReader.SHIFT_ALL_LAYERS.get()

        panel.add(enableShiftForAllLayers, GBC.eol().insets(10, 0, 0, 0))
        panel.add(Box.createVerticalGlue(), GBC.eol().fill())
    }

    /**
     * Saves the current values to the preferences
     */
    fun saveToPreferences() {
        if (LayerShiftSettingsReader.LAYER_SHIFT_SOURCE.get() != shiftLayerCombo.selectedItem?.toString() && shiftLayerCombo.selectedItem?.toString()?.isNotBlank() == true) {
            LayerShiftSettingsReader.LAYER_SHIFT_SOURCE.put(shiftLayerCombo.selectedItem?.toString() ?: "")
            RussiaAddressHelperPlugin.layerShiftCorrector.selectShiftLayer(LayerShiftSettingsReader.getValidShiftLayer(LayerShiftSettingsReader.LAYER_SHIFT_SOURCE))
        }
        if (enableShiftForAllLayers.isSelected) RussiaAddressHelperPlugin.layerShiftCorrector.enableShift()
        LayerShiftSettingsReader.SHIFT_ALL_LAYERS.put(enableShiftForAllLayers.isSelected)
    }

    fun fillComboWithLayers() {
        val currentWMSLayers = RussiaAddressHelperPlugin.layerShiftCorrector.getAllLayersNames()
        shiftLayerCombo.removeAllItems()
        if (currentWMSLayers.isEmpty()) {
            shiftLayerCombo.addItem(LayerShiftSettingsReader.LAYER_SHIFT_SOURCE.get())
            shiftLayerCombo.selectedItem = LayerShiftSettingsReader.LAYER_SHIFT_SOURCE.get()
            shiftLayerCombo.isEnabled = false
        } else {
            shiftLayerCombo.isEnabled = true
            currentWMSLayers.forEach {
                shiftLayerCombo.addItem(it)
                if (it == LayerShiftSettingsReader.LAYER_SHIFT_SOURCE.get()) {
                    shiftLayerCombo.selectedItem = it
                }
            }
        }
    }
}