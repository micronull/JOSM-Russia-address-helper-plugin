package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools

import org.openstreetmap.josm.gui.MainApplication
import org.openstreetmap.josm.gui.layer.LayerManager
import org.openstreetmap.josm.gui.layer.WMSLayer
import org.openstreetmap.josm.gui.layer.imagery.TileSourceDisplaySettings
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.LayerShiftSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.LayerShiftSettingsReader.Companion.LAYER_SHIFT_SOURCE

private const val WMS_PKK_SUBSTRING = "WMS ПКК"
private const val SELECT_PREFIX = "★ "

class LayerShiftCorrector {
    private var currentShiftLayer:WMSLayer? = null
    val layerShiftListener = TileSourceDisplaySettings.DisplaySettingsChangeListener { e ->
        if (currentShiftLayer == null) return@DisplaySettingsChangeListener
        if (!LayerShiftSettingsReader.SHIFT_ALL_LAYERS.get()) return@DisplaySettingsChangeListener
        if (e.changedSetting == "displacement") {
        shiftAllEGRNLayers(currentShiftLayer)
    }}

    private val layerAddRemoveListener = object : LayerManager.LayerChangeListener {
        override fun layerRemoving(e: LayerManager.LayerRemoveEvent) {

            if (e.removedLayer === currentShiftLayer) {
                currentShiftLayer?.displaySettings?.removeSettingsChangeListener(layerShiftListener)
            }
        }
        override fun layerAdded(e: LayerManager.LayerAddEvent) {
            val addedLayer = e.addedLayer
            if (addedLayer.name.contains(WMS_PKK_SUBSTRING) && addedLayer is WMSLayer && currentShiftLayer!= null) {
                addedLayer.displaySettings.offsetBookmark = currentShiftLayer?.displaySettings?.offsetBookmark
            }
            if (addedLayer is WMSLayer && LAYER_SHIFT_SOURCE.get() == addedLayer.name) {
                selectShiftLayer(addedLayer)
            }
        }
        override fun layerOrderChanged(e: LayerManager.LayerOrderChangeEvent) {}
    }

    fun selectShiftLayer(selectShiftLayer: WMSLayer?) {
        if (selectShiftLayer == null || selectShiftLayer == currentShiftLayer) return
        currentShiftLayer?.displaySettings?.removeSettingsChangeListener(layerShiftListener)
        if (currentShiftLayer?.name?.contains(SELECT_PREFIX) == true) {
            currentShiftLayer?.name = currentShiftLayer?.name!!.replace(SELECT_PREFIX, "") }
        currentShiftLayer = selectShiftLayer
        currentShiftLayer?.name = SELECT_PREFIX+currentShiftLayer?.name
        currentShiftLayer?.displaySettings?.addSettingsChangeListener(layerShiftListener)

    }

    fun initListener() {
        MainApplication.getLayerManager().addLayerChangeListener(layerAddRemoveListener)
        selectShiftLayer(LayerShiftSettingsReader.getValidShiftLayer())
    }

    private fun shiftAllEGRNLayers(baseLayer: WMSLayer?) {
        if (baseLayer == null) return
        val currentWMSLayers: List<WMSLayer> = MainApplication.getLayerManager().getLayersOfType(WMSLayer::class.java)
        val egrnLayers = currentWMSLayers.filter { it.name.contains(WMS_PKK_SUBSTRING) && it != baseLayer }
        egrnLayers.forEach { it.displaySettings.offsetBookmark = baseLayer.displaySettings.offsetBookmark}
    }

    fun enableShift() {
        shiftAllEGRNLayers(currentShiftLayer)
    }

    fun getAllLayersNames(): List<String> {
        val currentWMSLayers: List<WMSLayer> = MainApplication.getLayerManager().getLayersOfType(WMSLayer::class.java)
        return currentWMSLayers.map { it.name.replace(SELECT_PREFIX,"") }
    }

}