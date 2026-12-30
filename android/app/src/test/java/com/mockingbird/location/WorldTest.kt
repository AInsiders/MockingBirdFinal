package com.mockingbird.location

import com.mockingbird.location.data.*
import com.mockingbird.location.map.PlaceIndex
import com.mockingbird.location.routing.OfflineRoadGraph
import com.mockingbird.location.routing.RouteMotion
import com.mockingbird.location.routing.mark
import com.mockingbird.location.routing.clearCue
import java.io.DataInputStream
import java.io.File
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WorldTest {
    companion object {
        private val assets = File("src/main/assets")
        private val graph by lazy { OfflineRoadGraph.read(File(assets, "roads.mbz").inputStream()) }
        private val places by lazy { PlaceIndex.read(File(assets, "places.mbz").inputStream()) }
        private val sf = GeoPoint(37.7749, -122.4194)
        private val oakland = GeoPoint(37.8044, -122.2711)
        private val sacramento = GeoPoint(38.5816, -121.4944)
    }

    @Test fun everyAtlasBlockIsSeekableAndComplete() {
        checkAtlas("world.atlas", setOf(0, 3, 5, 8), minimumTiles = 10000)
        checkAtlas("regional-roads.atlas", setOf(10), minimumTiles = 100)
    }

    private fun checkAtlas(name: String, zooms: Set<Int>, minimumTiles: Int) {
        val file = File(assets, name)
        DataInputStream(file.inputStream().buffered()).use { input ->
            assertEquals(0x4d424131, input.readInt())
            val count = input.readInt()
            assertTrue(count >= minimumTiles)
            val sizes = IntArray(count)
            var offset = 8 + count * 12
            var last = -1
            val levels = mutableSetOf<Int>()
            repeat(count) {
                val key = input.readInt()
                assertTrue(key > last)
                last = key
                levels += key ushr 20
                assertEquals(offset, input.readInt())
                sizes[it] = input.readInt()
                offset += sizes[it]
            }
            assertEquals(zooms, levels)
            assertEquals(file.length(), offset.toLong())
            for (size in sizes) {
                val bytes = ByteArray(size)
                input.readFully(bytes)
                DataInputStream(InflaterInputStream(bytes.inputStream()).buffered()).use { tile ->
                    while (true) {
                        val layer = tile.read()
                        if (layer == -1) break
                        assertTrue(layer in 0..7)
                        repeat(tile.readUnsignedShort()) {
                            val length = tile.readInt() * 8
                            assertTrue(length > 0)
                            assertEquals(length, tile.skipBytes(length))
                        }
                    }
                }
            }
        }
    }

    @Test fun offlineIndexSupportsCityCountryAndDiacritics() {
        assertEquals("JP", places.search("Tokyo").first().code)
        assertNull(places.search("Tokyo").first().regionType)
        assertEquals("São Paulo", places.search("sao paulo, BR").first().name)
        assertEquals("Brazil", places.search("sao paulo, BR").first().country)
        assertEquals("France", places.search("paris, FR").first().country)
        assertEquals("Australia", places.search("sydney, AU").first().country)
        assertTrue(places.search("Australia").first().countryLabel)
        assertTrue(places.search("  ").isEmpty())
        assertTrue(places.search("london, GB").first().point.latitude in 51.0..52.0)
        assertTrue(places.search("Toronto").first().point.longitude < 0)
        assertTrue(places.visible(-90.0, 90.0, 11.0).count() > 30000)
    }

    @Test fun offlineRegionsAndTheirTownsAreSearchableAndLabelled() {
        val state = places.search("Tennessee").first()
        assertEquals("Tennessee", state.name)
        assertEquals("State", state.regionType)
        assertEquals("TN", state.subdivisionCode)
        assertTrue(places.visible(34.0, 37.0, 6.0).any { it == state })
        assertEquals(state, places.search("Tennessee, US").first())
        val nashville = places.search("Nashville, Tennessee, USA").first()
        assertEquals(nashville, places.search("Nashville, TN").first())
        assertEquals("Tennessee", nashville.subdivision)
        assertNotEquals(nashville, places.search("Nashville, Indiana").first())
        assertEquals("Gatlinburg", places.search("Gatlinburg, TN").first().name)
        assertEquals("Gordonsville", places.search("Gordonsville, Tennessee").first().name)
        assertNotNull(places.search("New South Wales, AU").first().regionType)
    }

    @Test fun followsConnectedRoadsOnThreeContinents() = runBlocking {
        listOf(
            sf to sacramento,
            GeoPoint(35.6895, 139.6917) to GeoPoint(34.6937, 135.5023),
            GeoPoint(-33.8688, 151.2093) to GeoPoint(-37.8136, 144.9631)
        ).forEach { (a, b) ->
            val route = graph.follow(RouteSettings(points = listOf(a, b), speedKmh = 110f))
            assertTrue(route.offlineRoads)
            assertEquals(a, route.points.first())
            assertEquals(b, route.points.last())
            assertTrue(route.points.size > 20)
            assertEquals(route.points.lastIndex, route.cues.size)
            assertTrue(route.cues.any { it.estimated })
            assertTrue(route.cues.any { !it.estimated && it.segmentKmh != null })
            val motion = RouteMotion(route)
            assertTrue(motion.distance >= a.distanceMetersTo(b))
            assertEquals(b, motion.advance(motion.duration))
        }
    }

    @Test fun keepsViaStopsAndSpeedCapsThroughOfflineRoadEdits() = runBlocking {
        val original = RouteSettings(points = listOf(sf, oakland, sacramento), cues = listOf(RouteCue(1, 5.0)))
        val route = graph.follow(original)
        val stop = route.cues.single { it.waitSeconds > 0 }
        assertEquals(oakland, route.points[stop.index])
        assertEquals(5.0, stop.waitSeconds, 0.001)
        val cleared = route.clearCue(stop.index)
        assertEquals(stop.segmentKmh, cleared.cues[stop.index].segmentKmh)
        val first = route.points[0]
        val second = route.points[1]
        val divided = route.mark(first.destination(first.distanceMetersTo(second) / 2.0, first.bearingTo(second)), 7.0)
        assertTrue(divided.cues[1].estimated)
        assertEquals(7.0, divided.cues[1].waitSeconds, 0.001)
        val restored = RoutePreset("id", "name", route.points, playback =
            Playback(cues = route.cues, offlineRoads = true)).settings()
        assertEquals(route.copy(anchors = emptyList()), restored) // Legacy presets have no editable anchors.
        val saved = RoutePreset("id", "trip", route.points, playback = route.playback())
        assertEquals(route, saved.settings())
    }

    @Test fun refusesOceanCrossingsAndStreetScaleGuesses() {
        for (end in listOf(GeoPoint(35.6895, 139.6917), sf.destination(50.0, 0f))) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { graph.follow(RouteSettings(points = listOf(sf, end))) }
            }
        }
    }
}
