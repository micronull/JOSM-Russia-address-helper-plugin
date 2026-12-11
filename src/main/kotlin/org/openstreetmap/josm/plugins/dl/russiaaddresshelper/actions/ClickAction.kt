package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.actions

import com.github.kittinunf.fuel.jackson.jacksonDeserializerOf
import com.github.kittinunf.result.Result
import com.github.kittinunf.result.failure
import com.github.kittinunf.result.success
import org.openstreetmap.josm.actions.mapmode.MapMode
import org.openstreetmap.josm.command.AddCommand
import org.openstreetmap.josm.command.ChangePropertyCommand
import org.openstreetmap.josm.command.Command
import org.openstreetmap.josm.command.SequenceCommand
import org.openstreetmap.josm.data.UndoRedoHandler
import org.openstreetmap.josm.data.coor.EastNorth
import org.openstreetmap.josm.data.osm.Node
import org.openstreetmap.josm.data.osm.OsmPrimitive
import org.openstreetmap.josm.gui.MainApplication
import org.openstreetmap.josm.gui.Notification
import org.openstreetmap.josm.gui.util.KeyPressReleaseListener
import org.openstreetmap.josm.gui.util.ModifierExListener
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.RussiaAddressHelperPlugin
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api.GetFeatureInfoResponse
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api.NSPDLayer
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api.NSPDResponse
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.ClickActionSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.LayerFilterSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.MassActionSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.GeometryHelper
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.GeometryHelper.Companion.generateBuildingMultiPolygon
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.OoptDataLookup
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.TagHelper
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.TagHelper.Companion.getAddressTagsForClickAction
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.TagHelper.Companion.getMergedTags
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.TagHelper.Companion.splitLongValue
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.TagHelper.Companion.splitLongValues
import org.openstreetmap.josm.tools.I18n
import org.openstreetmap.josm.tools.ImageProvider
import org.openstreetmap.josm.tools.Logging
import org.openstreetmap.josm.tools.Shortcut
import java.awt.Cursor
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JOptionPane
import javax.swing.SwingUtilities

class ClickAction : MapMode(
    ACTION_NAME, ICON_NAME, null, Shortcut.registerShortcut(
        "data:egrn_click", I18n.tr("Data: {0}", I18n.tr(ACTION_NAME)), KeyEvent.KEY_LOCATION_UNKNOWN, Shortcut.NONE
    ), ImageProvider.getCursor("crosshair", "question")
), KeyPressReleaseListener, ModifierExListener {

    companion object {
        val ACTION_NAME = I18n.tr("By click")
        val ICON_NAME = "click.svg"
        val defaultCursor :Cursor = ImageProvider.getCursor("crosshair", "question")
        val bordersCursor :Cursor = ImageProvider.getCursor("crosshair", "settlementboundary")
        val lotCursor:Cursor = ImageProvider.getCursor("crosshair", "lotboundary")
        val naturalReserveCursor: Cursor = ImageProvider.getCursor("crosshair", "naturalreserve")
    }

    override fun enterMode() {
        super.enterMode()
        val map = MainApplication.getMap()
        map.mapView.addMouseListener(this)
        map.keyDetector.addKeyListener(this)
        map.keyDetector.addModifierExListener(this)
        updateCursor()
    }

    override fun exitMode() {
        super.exitMode()
        val map = MainApplication.getMap()
        map.mapView.removeMouseListener(this)
        map.keyDetector.removeKeyListener(this)
        map.keyDetector.removeModifierExListener(this)
    }

    override fun updateEnabledState() {
        isEnabled = MainApplication.isDisplayingMapView() && MainApplication.getMap().mapView.isActiveLayerDrawable
    }

    override fun mouseClicked(e: MouseEvent) {
        if (!SwingUtilities.isLeftMouseButton(e)) {
            return
        }

        val map = MainApplication.getMap()
        map.selectMapMode(map.mapModeSelect)

        val mapView = map.mapView
        if (!mapView.isActiveLayerDrawable) {
            return
        }
        val placeBoundariesMode = e.isAltDown && !e.isShiftDown
        val naturalReservesMode = e.isAltDown && e.isShiftDown
        mapView.setNewCursor(Cursor(Cursor.WAIT_CURSOR), this)
        val defaultTagsForNode: Map<String, String> = mapOf("source:addr" to "ЕГРН", "fixme" to "REMOVE ME!")
        val ds = layerManager.editDataSet
        val cmds: MutableList<Command> = mutableListOf()
        val mouseEN = mapView.getEastNorth(e.x, e.y)
        var index = 0
        var nodes: Set<Node> = setOf()
        val layersToRequest =
            if (placeBoundariesMode) setOf(NSPDLayer.PLACES_BOUNDARIES) else if (naturalReservesMode) setOf(NSPDLayer.DESIGNATED_NATURAL_RESERVES) else LayerFilterSettingsReader.getClickActionEnabledLayers()
        val projectionBounds = MainApplication.getMap().mapView.state.viewClipRectangle.cornerBounds
        val requestBBox = if (placeBoundariesMode || naturalReservesMode) projectionBounds.toBBox() else null
        val errorMessages: MutableSet<String> = mutableSetOf()
        var buildingPrimitive: OsmPrimitive? = null
        val fullResponse = NSPDResponse()
        val primitivesToValidate = mutableListOf<OsmPrimitive>()
        val mergeDataOnSingleNode = ClickActionSettingsReader.EGRN_CLICK_MERGE_FEATURES.get()
        val nodeTags: MutableMap<Pair<NSPDLayer, Int>, MutableMap<String, String>> = mutableMapOf()
        var repeatsExhausted = false
        var isBuildingGeometryImported = false
        layersToRequest.forEach { requestLayer ->
            if (repeatsExhausted) {
                val notification =
                    Notification(I18n.tr("Data downloading failed, reason: too much request errors, interrupting")).setIcon(
                        JOptionPane.WARNING_MESSAGE
                    )
                notification.duration = Notification.TIME_LONG
                notification.show()
                return@forEach
            }
            var needToRepeat = true
            val clickRetries = 1
            val clickDelay = 1000L
            var retries = clickRetries
            while (needToRepeat) {
                val (request, response, result) = RussiaAddressHelperPlugin.getNSPDClient()
                    .request(mouseEN, requestLayer, requestBBox)
                    .responseObject<GetFeatureInfoResponse>(jacksonDeserializerOf())
                RussiaAddressHelperPlugin.totalRequestsPerSession++
                if (response.statusCode == 200) {
                    needToRepeat = false
                    result.success { nspdResponse ->
                        RussiaAddressHelperPlugin.totalSuccessRequestsPerSession++
                        fullResponse.addResponse(nspdResponse, requestLayer)
                        if (nspdResponse.features.isEmpty()) {
                            Logging.info("EGRN PLUGIN empty response for request ${request.url}")
                            Logging.info("$nspdResponse")
                        } else {
                            val features = nspdResponse.features
                            features.forEachIndexed { localIndex, feature ->
                                val tagsForNode: MutableMap<String, String> = mutableMapOf()
                                tagsForNode.putAll(defaultTagsForNode)
                                val address = feature.parseAddress(mouseEN)

                                tagsForNode.putAll(getAddressTagsForClickAction(address))
                                tagsForNode.putAll(splitLongValues(feature.getTags("autoremove:egrn:")))
                                if (!placeBoundariesMode && !naturalReservesMode) {
                                    nodeTags[Pair(requestLayer, localIndex)] = tagsForNode
                                }
                                if (feature.geometry != null) {
                                    if (requestLayer == NSPDLayer.BUILDING || requestLayer == NSPDLayer.UNFINISHED) {
                                        if (!isBuildingGeometryImported) {
                                            val buildTags: MutableMap<String, String> = mutableMapOf()
                                            if (MassActionSettingsReader.EGRN_MASS_ACTION_USE_EXT_ATTRIBUTES.get()) {
                                                buildTags.plusAssign(TagHelper.getBuildingTags(feature, requestLayer))
                                            }
                                            val generatedBuilding =
                                                generateBuildingMultiPolygon(
                                                    feature.geometry,
                                                    ds,
                                                    buildTags,
                                                    mutableMapOf(),
                                                    ClickActionSettingsReader.EGRN_CLICK_GEOMETRY_IMPORT_THRESHOLD.get()
                                                )
                                            cmds.addAll(generatedBuilding.first)
                                            buildingPrimitive = generatedBuilding.second
                                            isBuildingGeometryImported = true
                                        } else {
                                            Logging.warn("EGRN-Plugin Skipping geometry from layer ${requestLayer.description} because building already imported")
                                        }
                                    } else if(requestLayer == NSPDLayer.CONSTRUCTS) {
                                       // tagsForNode.putAll(TagHelper.getConstructsTags(feature))

                                    } else if (e.isControlDown) {
                                        val geometryTags = mutableMapOf<String, String>(
                                            "fixme" to "REMOVE ME!",
                                            "source:geometry" to "ЕГРН",
                                            "autoremove:source:geometry" to requestLayer.name
                                        )
                                        geometryTags.putAll(TagHelper.getLotTags(feature))

                                        val generatedGeometry =
                                            generateBuildingMultiPolygon(
                                                feature.geometry,
                                                ds,
                                                geometryTags,
                                                mutableMapOf(),
                                                ClickActionSettingsReader.EGRN_CLICK_GEOMETRY_IMPORT_THRESHOLD.get()
                                            )
                                        cmds.addAll(generatedGeometry.first)
                                    } else if ((requestLayer == NSPDLayer.PLACES_BOUNDARIES || requestLayer == NSPDLayer.DESIGNATED_NATURAL_RESERVES) && (placeBoundariesMode || naturalReservesMode)) {
                                        val mainTags = mutableMapOf(
                                            "fixme" to "REMOVE ME!",
                                            "autoremove:source:geometry" to requestLayer.name
                                        )
                                        val multipolyPartsTags : MutableMap<String,String> = mutableMapOf("autoremove:source:geometry" to requestLayer.name,  "source:geometry" to "ЕГРН")
                                        if (naturalReservesMode) {
                                            val query = feature.properties?.descr
                                            if (query != null) {
                                                val ooptInfo = OoptDataLookup.searchOoptData(query)
                                                mainTags.putAll(TagHelper.getOoptTags(ooptInfo))
                                                multipolyPartsTags.putAll(TagHelper.getBaseOoptTags(ooptInfo))
                                            } else {
                                                mainTags["autoremove:oopt:error"] = "no feature.descr field found"
                                            }
                                        } else { //place boundaries
                                            mainTags.putAll(TagHelper.getPlaceTags(feature))
                                            multipolyPartsTags.putAll(TagHelper.getBasePlaceTags(feature))
                                        }
                                        mainTags.putAll(multipolyPartsTags)
                                        val generatedGeometry =
                                            generateBuildingMultiPolygon(
                                                feature.geometry,
                                                ds,
                                                mainTags,
                                                multipolyPartsTags,
                                                ClickActionSettingsReader.EGRN_CLICK_BOUNDARY_IMPORT_THRESHOLD.get()
                                            )
                                        cmds.addAll(generatedGeometry.first)
                                    }
                                }
                            }
                        }
                    }

                    result.failure {
                        needToRepeat = false
                        retries = 0
                        val errorMessage = (result as Result.Failure).error.message
                        errorMessages.plusAssign(errorMessage ?: "")
                        Logging.error("EGRN-Plugin $errorMessage")
                    }
                } else {
                    result.failure {
                        needToRepeat = if (retries > 0) {
                            true
                        } else {
                            repeatsExhausted = true
                            val errorMessage = (result as Result.Failure).error.message
                            errorMessages.plusAssign(errorMessage ?: "")
                            Logging.error("EGRN-Plugin $errorMessage")
                            false
                        }
                        if (response.statusCode == -1) {
                            Logging.warn("EGRN-Plugin Error connection refused, retries $retries")
                        } else {
                            Logging.warn("EGRN-Plugin Error on request: ${response.statusCode}")
                        }
                        retries--
                        Thread.sleep(clickDelay)
                    }
                }
            }
            index++
        }

        //generate nodes
        if (nodeTags.isNotEmpty()) {
            if (mergeDataOnSingleNode) {
                nodes = nodes.plus(Node(GeometryHelper.getNodePlacement(mouseEN, 0)))
                nodes.first().putAll(getMergedTags(nodeTags))
            } else {
                nodes = nodes.plus(getAllNodesWithTags(mouseEN, nodeTags))
            }
        }

        nodes.forEach { node -> cmds.add(AddCommand(ds, node)) }

        if (buildingPrimitive != null) {
            val parsedAddressInfo = fullResponse.parseAddresses(mouseEN)
            RussiaAddressHelperPlugin.cache.add(
                buildingPrimitive!!,
                mouseEN,
                fullResponse,
                parsedAddressInfo
            )
            val buildingsToCheck: MutableList<OsmPrimitive> = mutableListOf(buildingPrimitive!!)
            primitivesToValidate.add(buildingPrimitive!!)
            RussiaAddressHelperPlugin.cleanFromDoublesUsingCache(buildingsToCheck)
            if (buildingsToCheck.isNotEmpty() && parsedAddressInfo.canAssignAddress()) {
                val addressTags = mutableMapOf<String, String>()
                val preferredAddress = parsedAddressInfo.getPreferredAddress()!!
                addressTags.plusAssign(splitLongValue("addr:RU:egrn", preferredAddress.egrnAddress))
                addressTags.putAll(preferredAddress.getOsmAddress().getBaseAddressTagsWithSource())
                cmds.add(
                    ChangePropertyCommand(
                        ds,
                        listOf(buildingPrimitive),
                        addressTags
                    )
                )
            }
        }

        errorMessages.forEach { err ->
            val msg = I18n.tr("Data downloading failed, reason:")
            val notification = Notification("$msg $err").setIcon(JOptionPane.WARNING_MESSAGE)
            notification.duration = Notification.TIME_LONG
            notification.show()
        }

        if (cmds.isNotEmpty()) {
            val c: Command =
                SequenceCommand(I18n.tr("Added node from RussiaAddressHelper"), cmds)
            UndoRedoHandler.getInstance().add(c)
        }

        val simplifyCommands = GeometryHelper.simplifyWay(buildingPrimitive)
        if (simplifyCommands.isNotEmpty()) {
            UndoRedoHandler.getInstance().add(SequenceCommand(I18n.tr("Simplify imported geometry"), simplifyCommands))
            val msg = I18n.tr("Imported geometry was simplified, nodes removed")
            val notification = Notification(msg + ": ${simplifyCommands.size}").setIcon(JOptionPane.INFORMATION_MESSAGE)
            notification.duration = Notification.TIME_LONG
            notification.show()
        }

        val orthogonalizeCommands = GeometryHelper.orthogonalizePrimitive(buildingPrimitive)
        if (orthogonalizeCommands.isNotEmpty()) {
            UndoRedoHandler.getInstance()
                .add(SequenceCommand(I18n.tr("Orthogonalize imported geometry"), orthogonalizeCommands))
        }

        if (primitivesToValidate.isNotEmpty()) {
            RussiaAddressHelperPlugin.runEgrnValidation(RussiaAddressHelperPlugin.cache.responses.keys)
        }

        if (buildingPrimitive != null) {
            ds.setSelected(buildingPrimitive)
        } else {
            ds.setSelected(nodes)
        }
    }

    private fun getAllNodesWithTags(
        mouseEN: EastNorth,
        nodeTags: MutableMap<Pair<NSPDLayer, Int>, MutableMap<String, String>>
    ): List<Node> {
        val result = mutableListOf<Node>()
        var index = 0
        nodeTags.forEach { (info, tags) ->
            val n = Node(GeometryHelper.getNodePlacement(mouseEN, index))
            n.putAll(tags)
            n.put("addr:RU:layer", info.first.name)
            result.add(n)
            index++
        }

        return result
    }

    override fun doKeyPressed(e: KeyEvent) {
        if (e.keyCode == KeyEvent.VK_ESCAPE) {
            val map = MainApplication.getMap()
            map.selectMapMode(map.mapModeSelect)
        }
    }

    override fun doKeyReleased(e: KeyEvent?) {
        // Do nothing
    }

    override fun modifiersExChanged(modifiers: Int) {
        if (!isEnabled) return
        updateKeyModifiersEx(modifiers)
        updateCursor()
    }

    private fun updateCursor() {
        if (!isEnabled) {
            MainApplication.getMap().mapView.setNewCursor(null, this)
            return
        }

        var newCursor: Cursor? = defaultCursor
        if (alt && !ctrl && !shift) {
            newCursor = bordersCursor
        } else if (alt && !ctrl && shift) {
            newCursor = naturalReserveCursor
        } else if (ctrl && !alt && !shift) {
            newCursor = lotCursor
        }
        MainApplication.getMap().mapView.setNewCursor(newCursor, this)
    }
}