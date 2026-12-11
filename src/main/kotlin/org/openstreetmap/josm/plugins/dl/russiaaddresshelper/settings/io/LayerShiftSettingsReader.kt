package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io

import org.openstreetmap.josm.data.coor.EastNorth
import org.openstreetmap.josm.data.preferences.BooleanProperty
import org.openstreetmap.josm.data.preferences.StringProperty
import org.openstreetmap.josm.gui.MainApplication
import org.openstreetmap.josm.gui.Notification
import org.openstreetmap.josm.gui.layer.WMSLayer
import org.openstreetmap.josm.tools.I18n
import org.openstreetmap.josm.tools.Logging
import javax.swing.JOptionPane


class LayerShiftSettingsReader {
    companion object {
        /**
         * @since 0.7
         */

        val LAYER_SHIFT_SOURCE = StringProperty("dl.russiaaddresshelper.tag.layer_shift_source", "")

        /**
         * @since 0.9.8.3
         */

        val SHIFT_ALL_LAYERS = BooleanProperty("dl.russiaaddresshelper.tag.shift_all_layers", true)

        fun getValidShiftLayer(setting: StringProperty = LAYER_SHIFT_SOURCE): WMSLayer? {
            val shiftLayerName = setting.get()
            if (shiftLayerName.isBlank()) {
                return null
            }
            val layers: List<WMSLayer> = MainApplication.getLayerManager().getLayersOfType(WMSLayer::class.java)
            val shiftLayer = layers.find { it.name.contains(shiftLayerName) }
            if (layers.isNotEmpty() && shiftLayer == null) {
                val msg =
                    "Shift layer found in settings, but is absent in current layers, correction not applied. Name:"
                Logging.warn("$msg ${setting.key} $shiftLayerName")
                val msgLoc = I18n.tr(msg)
                Notification("$msgLoc $shiftLayerName").setIcon(JOptionPane.WARNING_MESSAGE).show()
                return null
            }
            return shiftLayer
        }

        fun correctCoordinate(coordinate: EastNorth): EastNorth {
            val shiftLayerSetting = LAYER_SHIFT_SOURCE
            val shiftLayer = getValidShiftLayer(shiftLayerSetting) ?: return coordinate
            return coordinate.subtract(shiftLayer.displaySettings.displacement)
        }

        fun reverseCorrection(coordinate: EastNorth): EastNorth {
            val shiftLayerSetting = LAYER_SHIFT_SOURCE
            val shiftLayer = getValidShiftLayer(shiftLayerSetting) ?: return coordinate
            return coordinate.add(shiftLayer.displaySettings.displacement)
        }
    }
}