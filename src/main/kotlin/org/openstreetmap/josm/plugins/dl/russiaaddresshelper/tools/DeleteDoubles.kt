package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools

import org.apache.commons.lang3.StringUtils
import org.openstreetmap.josm.command.Command
import org.openstreetmap.josm.command.DeleteCommand.delete
import org.openstreetmap.josm.data.osm.Node
import org.openstreetmap.josm.data.osm.OsmPrimitive
import org.openstreetmap.josm.data.osm.Relation
import org.openstreetmap.josm.data.osm.Way
import org.openstreetmap.josm.gui.Notification
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.RussiaAddressHelperPlugin
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.models.Buildings.Building
import org.openstreetmap.josm.tools.Geometry
import org.openstreetmap.josm.tools.I18n
import org.openstreetmap.josm.tools.Logging
import javax.swing.JOptionPane

/**
 * Обработчик для удаления дублей.
 * Фильтрует переданный список по имеющимся адресам и оставляет здания с наибольшей площадью.
 * Сильно требует рефакторинга
 */
class DeleteDoubles {

    /**
     * Очистка переданного списка от дублей - не удаляем из списка, но очищаем адресную инфу, попутно помечая объекты для валиДатора.
     */
    fun clearAddresses(items: MutableList<Building>): MutableList<Building> {
        try {
            items.removeAll { (it.preparedTags.isEmpty() && it.osmPrimitive !is Node) || (it.osmPrimitive is Node && it.importedGeometry.isEmpty() && it.preparedTags.isEmpty()) }
            val byGeometryItems = items.partition { it.importedGeometry.isEmpty() }
            items.clear()
            items.addAll(byGeometryItems.first)
            val byUniqueGeometry = byGeometryItems.second.partitionFirstOccurrences(byImportedGeometry)
            items.addAll(byUniqueGeometry.first)
            byUniqueGeometry.second.forEach { processDouble(it) }
            val removedGeometry = removeGeometryCommand(byUniqueGeometry.second)
            items.addAll(removedGeometry)

            items.forEach {
                //костыль - просто пропускаем здания без адреса
                if (!it.preparedTags.contains("addr:housenumber")) return@forEach
                val primitive = if (it.osmPrimitive is Node && it.importedGeometry.isNotEmpty()) {
                    it.importedGeometry.first().second
                } else {
                    it.osmPrimitive
                }
                if (primitive != null &&  RussiaAddressHelperPlugin.addressRegistry.getDoubles(primitive, it.preparedTags).isNotEmpty()) {
                    processDouble(it)
                }
            }


            //если запрос идёт по большой площади, может оказаться что новые адреса находятся в разных местах! но будут считаться дублями
            val counter: MutableMap<String, MutableMap<String, MutableList<Building>>> = mutableMapOf()
            //оставшиеся прочесываем на дубликаты, выстраивая по приоритету площади
            items.forEach {
                val streetOrPlace = if (StringUtils.isNotBlank(it.preparedTags["addr:street"])) {
                    it.preparedTags["addr:street"]
                } else {
                    it.preparedTags["addr:place"]
                }
                if (streetOrPlace == null || (it.osmPrimitive is Node && it.importedGeometry.isEmpty())) return@forEach
                val house = it.preparedTags["addr:housenumber"] ?: return@forEach

                if (!counter.containsKey(streetOrPlace)) {
                    counter[streetOrPlace] = mutableMapOf()
                }

                if (!counter[streetOrPlace]!!.containsKey(house)) {
                    counter[streetOrPlace]!![house] = mutableListOf()
                }

                counter[streetOrPlace]!![house]!!.add(it)
            }

            counter.forEach { (_, houses) ->
                houses.forEach { (_, doubles) ->
                    if (doubles.size > 1) {
                        doubles.sortByDescending {
                            if (it.osmPrimitive is Node && it.importedGeometry.first().second != null) {
                                val geometry = it.importedGeometry.first().second
                                if (geometry is Relation) { //импортированные мультиполигоны пока не созданы, и не лежат в кэше мультполигонов. нельзя посчитать их площадь
                                    Geometry.computeArea(GeometryHelper.getBiggestPoly(GeometryHelper.getOuterWays(it.importedGeometry.first().second!!)))
                                } else {
                                    Geometry.computeArea(geometry)
                                }
                            } else {
                                Geometry.computeArea(it.osmPrimitive)
                            }
                        }
                        val street = if (doubles.first().preparedTags["addr:street"] != null) {
                            doubles.first().preparedTags["addr:street"]
                        } else {
                            doubles.first().preparedTags["addr:place"]
                        }
                        val house = doubles.first().preparedTags["addr:housenumber"]

                        Logging.info("EGRN PLUGIN remove found double address, leaving biggest building $street $house")
                        val msg = I18n.tr("Removed found in EGRN address doubles, leaving biggest area building")
                        Notification("$msg $street, $house").setIcon(JOptionPane.WARNING_MESSAGE).show()

                        doubles.toList().drop(1).forEach {
                            processDouble(it)
                        }
                    }
                }
            }

            return items
        } catch (ex: Exception) {
            Logging.error(ex)
        }
        return mutableListOf()
    }

    private fun removeGeometryCommand(doubledItems: List<Building>): List<Building> {
        doubledItems.forEach { item ->
            val geometry = item.importedGeometry.toList()

            item.importedGeometry.clear()
            item.importedGeometry.addAll(
                geometry.map { geom ->
                    val waysToDelete = mutableSetOf<OsmPrimitive>()
                    when (val p = geom.second) {
                        is Relation -> p.memberPrimitives.forEach { waysToDelete.add(it) }
                    }
                    if (waysToDelete.isNotEmpty()) {
                        Pair(listOf(delete(waysToDelete, true, true)), null)
                    } else {
                        Pair(listOf(), null)
                    }
                }
            )
        }
        return doubledItems
    }

    private fun processDouble(it: Building) {
        var primitiveToAssignTags: OsmPrimitive? = null

        if (it.osmPrimitive is Node) {
            //если это импортированная геометрия, то удаляем адресные тэги
            if (it.importedGeometry.isNotEmpty()) {
                primitiveToAssignTags = it.importedGeometry.first().second!!
            }
        } else { //запрос был по зданию
            primitiveToAssignTags = it.osmPrimitive
        }
        if (primitiveToAssignTags != null) {
            removePreparedAddressTags(it)
        }
    }

    private fun removePreparedAddressTags(it: Building) {
        setOf(
            "addr:street",
            "addr:place",
            "addr:housenumber",
            "source:addr"
        ).forEach { addrKey -> it.preparedTags.remove(addrKey) }
    }

    private fun <T> List<T>.partitionFirstOccurrences(
        comparator: Comparator<in T>
    ): Pair<List<T>, List<T>> {
        val firsts = ArrayList<T>()
        val copies = ArrayList<T>()
        outer@ for (e in this) {
            // compare(e, f) — в той же ориентации, что делает TreeSet (новый vs существующий)
            for (f in firsts) {
                if (comparator.compare(e, f) == 0) {
                    copies += e
                    continue@outer
                }
            }
            firsts += e
        }
        return firsts to copies
    }

    private val byImportedGeometry = Comparator<Building> { a, b ->
        val ag = a.importedGeometry
        val bg = b.importedGeometry
        return@Comparator ag.contentEqualsWith(bg, byPrimitive)
    }

    private fun <T> List<T>.contentEqualsWith(
        other: List<T>,
        comparator: Comparator<in T>
    ): Int {
        if (size != other.size) return 1
        for (i in indices) {
            if (comparator.compare(this[i], other[i]) != 0) return 1
        }
        return 0
    }

    private val byPrimitive = Comparator<Pair<List<Command>, OsmPrimitive?>> { a, b ->
        val ap = a.second
        val bp = b.second
        if (ap is Node) {
            if (bp !is Node)
                return@Comparator 1
            if (GeometryHelper.isNodesEquals(ap, bp)) {
                return@Comparator 0
            } else {
                return@Comparator 1
            }
        } else {
            if (ap is Way) {
                if (bp !is Way) return@Comparator 1
                return@Comparator waysComparator.compare(ap, bp)

            } else { //RELATION
                if (bp !is Relation) return@Comparator 1
                return@Comparator (ap as Relation).memberPrimitives.filterIsInstance<Way>().toList().contentEqualsWith(bp.memberPrimitives.filterIsInstance<Way>()
                    .toList(), waysComparator)
            }
        }
    }

    private val nodesComparator = Comparator<Node> { a, b ->
        if (GeometryHelper.isNodesEquals(a,b)) return@Comparator 0
        return@Comparator 1
    }

    private val waysComparator = Comparator<Way> { a, b ->
        return@Comparator a.nodes.contentEqualsWith(b.nodes, nodesComparator)
    }
}