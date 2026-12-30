package com.mockingbird.location.routing

import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.map.PlaceIndex
import com.mockingbird.location.data.TravelMode
import java.io.DataInputStream
import java.io.EOFException
import java.util.zip.GZIPInputStream
import java.io.File
import java.io.InputStream
import java.io.Reader
import javax.xml.parsers.SAXParserFactory
import kotlin.math.roundToInt
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** A local OSM XML extract adds road geometry and tagged slowdowns at street scale. */
class StreetMap private constructor(
    val coords: IntArray,
    val controls: ByteArray,
    val barriers: ByteArray,
    val edges: List<Edge>,
    private val south: Double,
    private val west: Double,
    private val north: Double,
    private val east: Double
) {
    data class Edge(val from: Int, val to: Int, val rule: StreetRule, val name: String?) {
        val speed get() = rule.speed
    }

    // Build on the routing dispatcher only. The renderer does not allocate graph indices.
    val graph get() = graphFor(TravelMode.DRIVE)
    private var cached: Pair<TravelMode, OfflineRoadGraph>? = null
    @Synchronized
    fun graphFor(mode: TravelMode): OfflineRoadGraph {
        cached?.takeIf { it.first == mode }?.let { return it.second }
        cached = null
        return OfflineRoadGraph.local(coords, controls, barriers, edges, mode).also { cached = mode to it }
    }

    // Centre indexing with one cell of padding catches short segments crossing cell edges.
    // Long segments use a single overflow bin, so even unusual imports have linear memory use.
    private val bins = IntArray(64 * 64 + 2)
    private val order = IntArray(edges.size)
    private val stepX = ((east - west) * 100000 / 64).coerceAtLeast(1.0)
    private val stepY = ((north - south) * 100000 / 64).coerceAtLeast(1.0)
    private fun col(lon: Double) = ((lon - west * 100000) / stepX).toInt().coerceIn(0, 63)
    private fun row(lat: Double) = ((lat - south * 100000) / stepY).toInt().coerceIn(0, 63)
    private fun cell(edge: Edge): Int {
        val i = edge.from * 2
        val j = edge.to * 2
        if (kotlin.math.abs(coords[i] - coords[j]) > 2 * stepY ||
            kotlin.math.abs(coords[i+1] - coords[j+1]) > 2 * stepX) return 4096
        return 64 * row((coords[i] + coords[j]) * 0.5) + col((coords[i+1] + coords[j+1]) * 0.5)
    }

    init {
        for (edge in edges) bins[cell(edge) + 1]++
        for (i in 1..bins.lastIndex) bins[i] += bins[i - 1]
        val next = bins.copyOf()
        edges.forEachIndexed { i, edge -> order[next[cell(edge)]++] = i }
    }

    fun visible(bottom: Double, left: Double, top: Double, right: Double, visit: (Edge) -> Unit) {
        fun range(start: Int, end: Int) {
            for (i in bins[start] until bins[end]) visit(edges[order[i]])
        }
        val first = if (left > right) 0 else (col(left) - 1).coerceAtLeast(0)
        val last = if (left > right) 64 else (col(right) + 2).coerceAtMost(64)
        for (y in (row(bottom) - 1).coerceAtLeast(0)..(row(top) + 1).coerceAtMost(63)) {
            range(y * 64 + first, y * 64 + last)
        }
        range(4096, 4097)
    }

    private val streetNames by lazy {
        edges.mapNotNullTo(linkedSetOf()) { it.name }.associateWith(PlaceIndex::normalize)
    }

    /** Choose a mapped node on each street near the position being edited. No address interpolation. */
    fun searchNames(query: String, near: GeoPoint, count: Int = 6): List<Pair<String, GeoPoint>> {
        val key = PlaceIndex.normalize(query)
        if (key.length < 2) return emptyList()
        val matches = streetNames.asSequence().filter { it.value.contains(key) }
            .sortedWith(compareBy<Map.Entry<String, String>>({ it.value.indexOf(key) }, { it.value.length }, { it.value }))
            .take(count).map { it.key }.toCollection(linkedSetOf())
        if (matches.isEmpty()) return emptyList()
        val positions = hashMapOf<String, GeoPoint>()
        val costs = hashMapOf<String, Double>()
        for (edge in edges) {
            val name = edge.name ?: continue
            if (name !in matches) continue
            for (id in 0..1) {
                val node = if (id == 0) edge.from else edge.to
                val point = GeoPoint(coords[node*2] / 100000.0, coords[node*2+1] / 100000.0)
                val distance = point.distanceMetersTo(near)
                if (distance < (costs[name] ?: Double.MAX_VALUE)) {
                    positions[name] = point
                    costs[name] = distance
                }
            }
        }
        return matches.mapNotNull { name -> positions[name]?.let { name to it } }
    }

    val center = GeoPoint((south + north) / 2, (west + east) / 2)
    val controlCount = controls.count { it != NONE }
    val span = GeoPoint(south, west).distanceMetersTo(GeoPoint(north, east))

    fun covers(point: GeoPoint) = point.latitude in (south - 0.001)..(north + 0.001) &&
        point.longitude in (west - 0.001)..(east + 0.001)

    companion object {
        const val MAX_BYTES = 16_000_000
        const val NONE: Byte = 0
        const val STOP: Byte = 1
        const val LIGHT: Byte = 2
        const val YIELD: Byte = 3
        const val BUMP: Byte = 4
        private const val MAX_NODES = 100000
        /** Gzip-compressed, delta-coded OSM ways. Shared node ids preserve grade separation. */
        fun readPacked(source: InputStream): StreetMap = DataInputStream(
            GZIPInputStream(source.buffered(65536), 65536).buffered(65536)
        ).use { data ->
            require(data.readInt() == 0x4d425333) { "Invalid street pack" }
            val nodeCount = data.readInt().also { require(it in 2..600000) }
            val wayCount = data.readInt().also { require(it in 1..350000) }
            val propertyCount = data.readInt().also { require(it in 1..wayCount) }
            val labelCount = data.readInt().also { require(it in 1..wayCount + 1) }
            fun unsigned(): Int {
                var n = 0
                for (shift in 0..28 step 7) {
                    val b = data.read()
                    if (b == -1) throw EOFException()
                    if (shift == 28) require(b in 0..7)
                    n = n or ((b and 127) shl shift)
                    if (b < 128) return n
                }
                throw IllegalArgumentException("Invalid street value")
            }
            fun delta(): Int {
                val n = unsigned()
                return (n ushr 1) xor -(n and 1)
            }
            fun label(): String {
                val bytes = ByteArray(unsigned().also { require(it <= 1024) })
                data.readFully(bytes)
                return String(bytes, Charsets.UTF_8)
            }
            val rules = Array(propertyCount) {
                val tags = HashMap<String, String>()
                repeat(unsigned().also { require(it <= 100) }) { tags[label()] = label() }
                StreetRule.from(tags)
            }
            val names = Array(labelCount) { label().ifBlank { null } }
            val xy = IntArray(2 * nodeCount)
            val controls = ByteArray(nodeCount)
            val blocks = ByteArray(nodeCount)
            var y = 0
            var x = 0
            for (i in 0 until nodeCount) {
                y += delta()
                x += delta()
                require(y in -8505113..8505113 && x in -18000000..18000000)
                xy[2*i] = y
                xy[2*i+1] = x
                val flags = data.readUnsignedByte()
                controls[i] = (flags and 7).toByte()
                blocks[i] = (flags ushr 3).toByte()
            }
            val edges = ArrayList<Edge>(nodeCount)
            repeat(wayCount) {
                val rule = rules[unsigned()]
                val name = names[unsigned()]
                var a = 0
                repeat(unsigned().also { require(it in 2..100000) }) { index ->
                    val b = a + delta()
                    require(b in 0 until nodeCount)
                    if (rule != null && index > 0 && a != b) {
                        require(edges.size < 400000)
                        edges.add(Edge(a, b, rule, name))
                    }
                    a = b
                }
            }
            require(data.read() == -1)
            create(xy, controls, blocks, edges)
        }

        fun read(file: File): StreetMap {
            require(file.length() in 1..MAX_BYTES.toLong()) { "Choose a local .osm XML extract under 16 MB." }
            return file.inputStream().use { read(it) }
        }

        private fun read(input: InputStream): StreetMap {
            val ids = HashMap<Long, Int>()
            val coords = IntArray(2 * MAX_NODES)
            val controls = ByteArray(MAX_NODES)
            val blocks = ByteArray(MAX_NODES)
            val nodeTags = HashMap<String, String>()
            val edges = ArrayList<Edge>()
            val refs = ArrayList<Int>()
            val tags = HashMap<String, String>()
            var current = -1
            var inWay = false
            var rootSeen = false
            var depth = 0
            val handler = object : DefaultHandler() {
                override fun startElement(uri: String, local: String, q: String, attrs: Attributes) {
                    require(++depth <= 12) { "Invalid OSM nesting." }
                    if (!rootSeen) {
                        require(local == "osm") { "Choose an OSM XML file." }
                        rootSeen = true
                    }
                    when (local) {
                        "node" -> {
                            val id = attrs.getValue("id")?.toLongOrNull()
                            val lat = attrs.getValue("lat")?.toDoubleOrNull()
                            val lon = attrs.getValue("lon")?.toDoubleOrNull()
                            require(id != null && lat != null && lat in -85.051128..85.051128 &&
                                lon != null && lon in -180.0..180.0 && id !in ids) { "Invalid OSM node." }
                            require(ids.size < MAX_NODES) { "Choose an area with fewer than 100,000 nodes." }
                            nodeTags.clear()
                            current = ids.size
                            ids[id] = current
                            coords[2 * current] = (lat * 100000).roundToInt()
                            coords[2 * current + 1] = (lon * 100000).roundToInt()
                        }
                        "way" -> {
                            refs.clear()
                            tags.clear()
                            inWay = true
                        }
                        "nd" -> if (inWay) {
                            require(refs.size < MAX_NODES)
                            refs.add(attrs.getValue("ref")?.toLongOrNull()?.let { ids[it] } ?: -1)
                        }
                        "tag" -> {
                            val key = attrs.getValue("k") ?: return
                            val value = attrs.getValue("v") ?: return
                            if (current >= 0 && nodeTags.size < 150) nodeTags[key] = value
                            if (current >= 0 && key == "highway") {
                                controls[current] = when (value) {
                                    "traffic_signals" -> LIGHT
                                    "stop" -> STOP
                                    "give_way" -> YIELD
                                    else -> NONE
                                }
                            } else if (current >= 0 && key == "traffic_calming" && value != "no") {
                                controls[current] = BUMP
                            } else if (inWay && tags.size < 150) tags[key] = value
                        }
                    }
                }

                override fun endElement(uri: String, local: String, q: String) {
                    depth--
                    if (local == "node" && current >= 0) {
                        if (nodeTags.isNotEmpty()) blocks[current] = StreetRule.blockedAt(nodeTags).toByte()
                        current = -1
                    }
                    if (local != "way") return
                    inWay = false
                    val rule = StreetRule.from(tags) ?: return
                    val name = (tags["name"] ?: tags["ref"])?.take(110)
                    for (i in 1 until refs.size) {
                        val a = refs[i - 1]
                        val b = refs[i]
                        if (a < 0 || b < 0 || a == b) continue
                        require(edges.size < 200000) { "Choose a smaller street area." }
                        edges += Edge(a, b, rule, name)
                    }
                }
            }
            val xml = input.bufferedReader(Charsets.UTF_8)
            if (xml.markSupported()) {
                xml.mark(1)
                if (xml.read() != 0xFEFF) xml.reset()
            }
            SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
                .parse(InputSource(RestrictedXml(xml)), handler)
            return create(coords.copyOf(2 * ids.size), controls.copyOf(ids.size), blocks.copyOf(ids.size), edges)
        }

        private fun create(coords: IntArray, controls: ByteArray, blocks: ByteArray, edges: List<Edge>): StreetMap {
            require(edges.isNotEmpty()) { "No usable streets or paths found. Choose an OSM file with nodes first." }
            var south = 9000000
            var north = -9000000
            var west = 18000000
            var east = -18000000
            for (edge in edges) for (i in 0..1) {
                val node = if (i == 0) edge.from else edge.to
                south = minOf(south, coords[node * 2])
                north = maxOf(north, coords[node * 2])
                west = minOf(west, coords[node * 2 + 1])
                east = maxOf(east, coords[node * 2 + 1])
            }
            require(east - west < 1500000 && north - south < 1500000) { "Choose a local street area." }
            return StreetMap(coords, controls, blocks, edges,
                south / 100000.0, west / 100000.0, north / 100000.0, east / 100000.0)
        }
    }
}

/** Reject DTD/entity declarations before they reach the SAX reader, including split reads. */
private class RestrictedXml(private val source: Reader) : Reader() {
    private var tail = ""
    override fun read(buffer: CharArray, offset: Int, length: Int): Int {
        val count = source.read(buffer, offset, minOf(length, 8192))
        if (count > 0) {
            val part = tail + String(buffer, offset, count)
            require("<!DOCTYPE" !in part && "<!ENTITY" !in part && '\u0000' !in part) { "Unsupported OSM declaration." }
            tail = part.takeLast(10)
        }
        return count
    }
    override fun close() = source.close()
}
