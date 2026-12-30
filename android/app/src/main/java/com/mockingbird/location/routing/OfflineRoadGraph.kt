package com.mockingbird.location.routing

import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.TravelMode
import com.mockingbird.location.data.RouteCue
import com.mockingbird.location.data.RouteSettings
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.PriorityQueue
import java.util.zip.GZIPInputStream
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Bidirectional world overview or directional street-level graph for one travel mode.
 * Each arc stores its destination in 24 bits and its estimated speed in 8 bits.
 * The world dataset reserves 25 km/h for estimated connections. Imported speeds stay literal.
 */
class OfflineRoadGraph private constructor(
    private val coords: IntArray,
    private val components: IntArray,
    private val offsets: IntArray,
    private val arcs: IntArray,
    private val controls: ByteArray? = null,
    private val mode: TravelMode = TravelMode.DRIVE,
    private val roads: Array<StreetMap.Edge?>? = null
) {
    private data class Snap(val a: Int, val b: Int, val point: GeoPoint, val gap: Double, val speed: Int, val oneWay: Boolean, val edge: StreetMap.Edge?)
    private data class Visit(val node: Int, val cost: Double, val priority: Double)
    private data class LegPoint(val point: GeoPoint, val speed: Int, val vertex: Int? = null, val edge: StreetMap.Edge? = null)

    private fun point(node: Int) = GeoPoint(coords[2 * node] / SCALE, coords[2 * node + 1] / SCALE)

    // Project onto edges, not just vertices. Keep a candidate per connected component
    // so a nearby isolated fragment cannot hide the through road behind it.
    private suspend fun candidates(pin: GeoPoint, radius: Double): Map<Int, Snap> {
        val context = currentCoroutineContext()
        val result = HashMap<Int, Snap>()
        val lat = pin.latitude * SCALE
        val lon = pin.longitude * SCALE
        val aspect = max(0.01, cos(Math.toRadians(pin.latitude)))
        val units = radius / 1.11195
        val limit = units * units
        for (a in components.indices) {
            if (a and 8191 == 0) context.ensureActive()
            val ay = coords[2 * a] - lat
            val ax = (coords[2 * a + 1] - lon) * aspect
            for (slot in offsets[a] until offsets[a + 1]) {
                val arc = arcs[slot]
                val b = arc and MASK
                val speed = (arc ushr 24) and 127
                if ((arc >= 0 && b <= a) || (controls == null && speed == LINK)) continue
                val by = coords[2 * b] - lat
                if ((ay < -units && by < -units) || (ay > units && by > units)) continue
                val bx = (coords[2 * b + 1] - lon) * aspect
                if ((ax < -units && bx < -units) || (ax > units && bx > units) ||
                    abs(ax - bx) > 180 * SCALE * aspect) continue
                val dx = bx - ax
                val dy = by - ay
                if (dx == 0.0 && dy == 0.0) continue
                val t = (-(ax * dx + ay * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
                val x = ax + dx * t
                val y = ay + dy * t
                if (x * x + y * y > limit) continue
                val projected = GeoPoint((lat + y) / SCALE, (lon + x / aspect) / SCALE)
                val gap = projected.distanceMetersTo(pin)
                if (gap <= radius && gap < (result[components[a]]?.gap ?: Double.MAX_VALUE)) {
                    result[components[a]] = Snap(a, b, if (gap < 0.01) pin else projected, gap, speed, arc < 0, roads?.get(slot))
                }
            }
        }
        return result
    }

    private fun cost(meters: Double, speed: Int, edge: StreetMap.Edge?): Double = when {
        edge != null -> meters * edge.rule.weight(mode) / 100.0
        speed == LINK -> meters * 4.0
        else -> meters * max(1.0, 0.75 + 22.5 / speed)
    }

    /** A* with a great-circle lower bound and virtual endpoints on the selected arcs. */
    private suspend fun path(from: Snap, to: Snap): List<LegPoint> {
        if (from.a == to.a && from.b == to.b && (!from.oneWay ||
                from.point.distanceMetersTo(point(from.a)) <= to.point.distanceMetersTo(point(to.a)))) {
            return listOf(LegPoint(to.point, from.speed, edge = from.edge))
        }
        val context = currentCoroutineContext()
        val score = DoubleArray(components.size) { Double.POSITIVE_INFINITY }
        val parent = IntArray(components.size)
        val selected = if (roads != null) IntArray(components.size) else null
        val queue = PriorityQueue(compareBy(Visit::priority))
        for (node in intArrayOf(from.a, from.b)) {
            val vertex = point(node)
            if (from.oneWay && node == from.a && vertex.distanceMetersTo(from.point) > 0.05) continue
            val cost = cost(vertex.distanceMetersTo(from.point), from.speed, from.edge)
            score[node] = cost
            parent[node] = -1
            queue.add(Visit(node, cost, cost + vertex.distanceMetersTo(to.point)))
        }
        var best = Double.POSITIVE_INFINITY
        var target = -1
        var steps = 0
        while (queue.isNotEmpty()) {
            if (steps++ and 1023 == 0) context.ensureActive()
            val visit = queue.remove()
            if (visit.priority >= best) break
            val u = visit.node
            if (visit.cost > score[u]) continue
            val here = point(u)
            if (u == to.a || (u == to.b && (!to.oneWay || here.distanceMetersTo(to.point) <= 0.05))) {
                val total = visit.cost + cost(here.distanceMetersTo(to.point), to.speed, to.edge)
                if (total < best) {
                    target = u
                    best = total
                }
            }
            for (slot in offsets[u] until offsets[u + 1]) {
                val arc = arcs[slot]
                val v = arc and MASK
                val speed = (arc ushr 24) and 127
                if (score[v] <= visit.cost) continue
                val there = point(v)
                val next = visit.cost + cost(here.distanceMetersTo(there), speed, roads?.get(slot))
                if (next < score[v]) {
                    score[v] = next
                    parent[v] = (speed shl 24) or u
                    if (selected != null) selected[v] = slot
                    queue.add(Visit(v, next, next + there.distanceMetersTo(to.point)))
                }
            }
        }
        require(target != -1) { "No connected offline roads here. Import a GPX or add waypoints." }
        val reverse = arrayListOf(LegPoint(to.point, to.speed, edge = to.edge))
        while (target >= 0) {
            val arc = parent[target]
            val edge = if (arc == -1) from.edge else selected?.let { roads?.get(it[target]) }
            reverse.add(LegPoint(point(target), if (arc == -1) from.speed else arc ushr 24, target, edge))
            if (arc == -1) break
            target = arc and MASK
        }
        return reverse.asReversed()
    }

    suspend fun follow(plan: RouteSettings): RouteSettings {
        require(!plan.recorded && !plan.useOnlineRoadFollow && !plan.offlineRoads)
        require(plan.points.size in 2..16) { "Use up to 16 pins to find offline roads." }
        require(plan.travel == mode) { "Detailed streets are required for ${plan.travel.label}. Choose a covered city, draw a path or import GPX." }
        val local = controls != null
        // Route the trip home through the graph, including one-way and access rules.
        // Keep the original pins so disabling repeat can restore the outbound route.
        val pins = if (plan.loop && plan.points.first().distanceMetersTo(plan.points.last()) > 1.0)
            plan.points + plan.points.first() else plan.points
        // A via pin has exactly one virtual point shared by the arriving and departing legs.
        val snaps = if (local) {
            val options = pins.map { candidates(it, 120.0) }
            val group = options.first().keys.filter { id -> options.all { id in it } }
                .minByOrNull { id -> options.sumOf { it.getValue(id).gap } }
            require(group != null) {
                "No connected ${mode.label.lowercase()} network within 120 m of all pins. Move the pins or choose a different mode."
            }
            options.map { it.getValue(group) }
        } else emptyList()
        val points = arrayListOf(snaps.firstOrNull()?.point ?: pins.first())
        val cues = arrayListOf<RouteCue>()
        val stops = plan.cues.associateBy { it.index }
        var pending = stops[0]
        var estimated = 0.0
        var length = 0.0
        fun append(point: GeoPoint, speed: Int, link: Boolean = false, edge: StreetMap.Edge? = null) {
            val meters = points.last().distanceMetersTo(point)
            if (meters < 0.01) return
            val i = points.lastIndex
            points.add(point)
            cues.add((pending ?: RouteCue(i)).copy(index = i, segmentKmh = speed.toDouble(),
                estimated = link, path = edge?.rule?.trail == true, street = edge?.name))
            pending = null
            length += meters
            if (link) estimated += meters
        }
        for (i in 1..pins.lastIndex) {
            val start = pins[i - 1]
            val end = pins[i]
            val distance = start.distanceMetersTo(end)
            require(distance > 1.0) { "Choose distinct waypoints for offline roads." }
            val (from, to) = if (local) snaps[i - 1] to snaps[i] else {
                val radius = min(20000.0, distance * 0.25)
                val starts = candidates(start, radius)
                val ends = candidates(end, radius)
                val component = starts.keys.filter { it in ends }
                    .minByOrNull { starts.getValue(it).gap + ends.getValue(it).gap }
                require(component != null) {
                    "No connected major roads near pins $i and ${i + 1}. Try a longer trip, move the pins or import a GPX."
                }
                starts.getValue(component) to ends.getValue(component)
            }
            if (local) require(from.point.distanceMetersTo(to.point) > 0.5) {
                "Pins $i and ${i + 1} match the same street position. Move them farther apart."
            }
            val before = length
            if (!local) append(from.point, LINK, link = true)
            for (leg in path(from, to)) {
                append(leg.point, leg.speed, link = !local && leg.speed == LINK, edge = leg.edge)
                if (controls != null && leg.vertex != null && points.size > 1 && pending == null) {
                    val index = points.lastIndex
                    val onFoot = mode == TravelMode.WALK || mode == TravelMode.RUN
                    pending = when (controls[leg.vertex]) {
                        StreetMap.STOP -> if (onFoot) null else RouteCue(index, waitSeconds = 2.0)
                        StreetMap.LIGHT -> RouteCue(index, limitKmh = if (onFoot) 3.5 else 12.0)
                        StreetMap.YIELD -> if (onFoot) null else RouteCue(index, limitKmh = 10.0)
                        StreetMap.BUMP -> if (onFoot) null else RouteCue(index, limitKmh = 8.0)
                        else -> null
                    }
                }
            }
            if (!local) {
                append(end, LINK, link = true)
                points[points.lastIndex] = end
            }
            val limit = if (local) max(1200.0, distance * 5.0) else distance * 3.0
            require(length - before <= limit) { "Offline coverage would require a long detour. Try a GPX." }
            require(points.size <= 20000) { "Split this route into shorter trips." }
            pending = stops[i] ?: pending.takeIf { i < pins.lastIndex }
        }
        pending?.let { cues.add(it.copy(index = points.lastIndex)) }
        require(estimated < 0.35 * length) { "Too many missing roads here. Use a GPX track or add waypoints." }
        return plan.copy(points = points, cues = cues, offlineRoads = true, localStreets = local,
            anchors = plan.points, snapMeters = snaps.maxOfOrNull { ceil(it.gap).toInt() } ?: 0)
    }

    companion object {
        private const val MASK = 0xffffff
        private const val LINK = 25
        private const val SCALE = 100000.0

        /** The sign bit marks an arc with no reverse edge. Never create virtual reverse links. */
        internal fun local(coords: IntArray, controls: ByteArray, barriers: ByteArray,
                           edges: List<StreetMap.Edge>, mode: TravelMode): OfflineRoadGraph {
            val size = controls.size
            val parents = IntArray(size) { it }
            fun root(node: Int): Int {
                var index = node
                while (parents[index] != index) {
                    parents[index] = parents[parents[index]]
                    index = parents[index]
                }
                return index
            }
            val offsets = IntArray(size + 1)
            val bit = mode.access
            fun blocked(edge: StreetMap.Edge): Boolean =
                ((barriers[edge.from].toInt() or barriers[edge.to].toInt()) and bit) != 0
            for (edge in edges) {
                if (blocked(edge)) continue
                val f = edge.rule.forward and bit != 0
                val b = edge.rule.backward and bit != 0
                if (!f && !b) continue
                if (f) offsets[edge.from + 1]++
                if (b) offsets[edge.to + 1]++
                parents[root(edge.from)] = root(edge.to)
            }
            for (i in 1..size) offsets[i] += offsets[i - 1]
            val cursor = offsets.copyOf()
            val arcs = IntArray(offsets.last())
            val roads = arrayOfNulls<StreetMap.Edge>(arcs.size)
            fun emit(src: Int, dst: Int, edge: StreetMap.Edge, oneWay: Boolean) {
                val slot = cursor[src]++
                arcs[slot] = dst or (edge.rule.limit(mode) shl 24) or (if (oneWay) Int.MIN_VALUE else 0)
                roads[slot] = edge
            }
            for (edge in edges) {
                if (blocked(edge)) continue
                val f = edge.rule.forward and bit != 0
                val b = edge.rule.backward and bit != 0
                if (f) emit(edge.from, edge.to, edge, !b)
                if (b) emit(edge.to, edge.from, edge, !f)
            }
            return OfflineRoadGraph(coords, IntArray(size) { root(it) }, offsets, arcs, controls, mode, roads)
        }

        fun read(source: InputStream): OfflineRoadGraph =
            DataInputStream(GZIPInputStream(source, 65536)).use { input ->
                require(input.readInt() == 0x4d425232) { "Unsupported offline road data." }
                val count = input.readInt()
                val links = input.readInt()
                require(count in 1..1000000 && links in 1..3000000)
                val bytes = ByteArray(65536)
                val reader = ByteBuffer.wrap(bytes).asIntBuffer()
                fun array(size: Int): IntArray {
                    val data = IntArray(size)
                    var cursor = 0
                    while (cursor < size) {
                        val length = min(reader.capacity(), size - cursor)
                        input.readFully(bytes, 0, 4 * length)
                        reader.position(0)
                        reader.get(data, cursor, length)
                        cursor += length
                    }
                    return data
                }
                OfflineRoadGraph(array(count * 2), array(count), array(count + 1), array(links))
            }
    }
}
