package com.mockingbird.location

import com.google.gson.Gson
import com.mockingbird.location.data.*
import com.mockingbird.location.routing.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TravelModeTest {
    private val start = GeoPoint(51.0, 0.0)
    private val end = GeoPoint(51.0, 0.004)
    private val park = File("../tools/examples/Mode-park.osm")

    @Test fun allProfilesChooseTheExpectedPathWithIdenticalEndpointsAndSpeed() = runBlocking {
        val map = StreetMap.read(park)
        val routes = TravelMode.entries.associateWith { mode ->
            map.graphFor(mode).follow(RouteSettings(points = listOf(start, end), speedKmh = 5f, travel = mode))
        }
        for ((mode, path) in routes) {
            assertEquals(listOf(start, end), path.anchors)
            assertTrue(path.localStreets)
            assertFalse(path.cues.any { it.estimated })
            val street = when (mode) {
                TravelMode.WALK, TravelMode.RUN -> "Footbridge"
                TravelMode.BIKE -> "Cycle trail"
                TravelMode.DRIVE -> "Park Road"
            }
            assertEquals(setOf(street), path.cues.map { it.street }.toSet())
            assertEquals(mode != TravelMode.DRIVE, path.cues.all { it.path })
            val motion = RouteMotion(path)
            var previous = start
            while (!motion.finished) {
                val current = motion.advance(0.25)
                assertTrue(current.distanceMetersTo(previous) <= 5.0 / 3.6 * 0.25 + 0.002)
                assertTrue("simulation left $street", distanceToLine(current, path.points) < 0.03)
                previous = current
            }
            assertEquals(end, previous)
        }
        assertTrue(routes.getValue(TravelMode.DRIVE).cues.any { it.waitSeconds > 1 })
    }

    @Test fun repeatedStreetTripsFollowTheReturnLegWithoutJumping() = runBlocking {
        val map = StreetMap.read(park)
        for (mode in TravelMode.entries) {
            val graph = map.graphFor(mode)
            val pins = listOf(start, end)
            val trip = graph.follow(RouteSettings(points = pins, loop = true, travel = mode, speedKmh = mode.cruise))
            assertEquals(pins, trip.anchors)
            assertEquals(start, trip.points.last())
            assertTrue(trip.canRepeat())
            assertTrue(end in trip.points)
            if (mode == TravelMode.DRIVE) assertFalse(trip.cues.any { it.path })
            val motion = RouteMotion(trip)
            val before = motion.advance(motion.duration - 0.15)
            val after = motion.advance(0.30)
            assertTrue(before.distanceMetersTo(after) < 0.3)
            val outbound = graph.follow(trip.returnToPins().copy(loop = false))
            assertEquals(end, outbound.points.last())
            assertFalse(outbound.canRepeat())
            assertTrue(trip.points.size > outbound.points.size)
            val withReturn = graph.follow(RouteSettings(points = pins + start, loop = true, travel = mode))
            assertEquals(trip.points, withReturn.points)
        }
    }

    private fun distanceToLine(p: GeoPoint, vertices: List<GeoPoint>): Double =
        vertices.zipWithNext().minOf { (a, b) ->
            val d = a.distanceMetersTo(p)
            val angle = Math.toRadians((a.bearingTo(p) - a.bearingTo(b)).toDouble())
            val projection = (kotlin.math.cos(angle) * d).coerceIn(0.0, a.distanceMetersTo(b))
            p.distanceMetersTo(a.destination(projection, a.bearingTo(b)))
        }

    @Test fun localEndpointsAreSnappedAndViaPinsRemainContinuous() = runBlocking {
        val map = StreetMap.read(park)
        val pins = listOf(start.destination(9.0, 270f), GeoPoint(51.00106, 0.002), end.destination(8.0, 90f))
        val path = map.graph.follow(RouteSettings(points = pins))
        assertEquals(pins, path.anchors)
        assertTrue(path.snapMeters in 8..10)
        assertTrue(path.points.first().distanceMetersTo(start) < 0.05)
        assertTrue(path.points.last().distanceMetersTo(end) < 0.05)
        assertEquals(1, path.points.count { it.distanceMetersTo(GeoPoint(51.001, 0.002)) < 0.05 })
        assertFalse(path.cues.any { it.estimated })
    }

    @Test fun oneWayAndPrivateExceptionsAreSpecificToEachMode() {
        val lane = StreetRule.from(mapOf("highway" to "residential", "oneway" to "yes", "oneway:bicycle" to "no"))!!
        assertEquals(7, lane.forward)
        assertEquals(3, lane.backward)
        val access = StreetRule.from(mapOf("highway" to "service", "access" to "no", "foot" to "yes"))!!
        assertEquals(1, access.forward)
        assertEquals(1, access.backward)
        assertEquals(1, StreetRule.from(mapOf("highway" to "steps", "bicycle" to "yes"))!!.forward)
        assertEquals(4, StreetRule.from(mapOf("highway" to "motorway"))!!.forward)
        assertEquals(3, StreetRule.from(mapOf("highway" to "path"))!!.forward)
        assertEquals(2, StreetRule.from(mapOf("highway" to "cycleway"))!!.forward)
        assertEquals(0, StreetRule.from(mapOf("highway" to "track"))!!.forward and 4)
        assertNull(StreetRule.from(mapOf("highway" to "track", "access" to "private")))
    }

    @Test fun savedRouteAndLegacyRouteRestoreTravelSettings() {
        val gson = Gson()
        val route = RoutePreset("id", "Test", listOf(start, end), false,
            Playback(speedKmh = 17f, travel = TravelMode.BIKE, anchors = listOf(start, end), snapMeters = 8))
        val read = gson.fromJson(gson.toJson(route), RoutePreset::class.java).settings()
        assertEquals(TravelMode.BIKE, read.travel)
        assertEquals(17f, read.speedKmh)
        assertEquals(8, read.snapMeters)
        assertEquals(route.points, read.anchors)
        val old = gson.fromJson("""{"speedKmh":30}""", Playback::class.java)
        assertEquals(TravelMode.DRIVE, old.travel)
        assertTrue(old.anchors.isEmpty())
    }

    @Test fun packedCityProducesRealStreetsWithNamesAndNoInventedConnectors() = runBlocking {
        val sf = File("src/main/assets/streets/SanFrancisco.mbz").inputStream().use(StreetMap::readPacked)
        assertTrue(sf.edges.size > 100000)
        assertTrue(sf.controlCount > 1000)
        assertTrue(sf.edges.any { it.rule.kind == StreetRule.Kind.CYCLE })
        val pins = listOf(GeoPoint(37.7749, -122.4194), GeoPoint(37.7775, -122.413))
        for (mode in TravelMode.entries) {
            val route = sf.graphFor(mode).follow(RouteSettings(points = pins, travel = mode))
            assertTrue(route.points.size > 4)
            val names = route.cues.mapNotNull { it.street }.distinct()
            println("$mode ${route.points.size} vertices, ${route.cues.count { it.path }} path sections, streets $names")
            // Parallel sidewalks often have no street name in OSM.
            assertTrue(route.cues.any { it.path || !it.street.isNullOrBlank() })
            assertFalse(route.cues.any { it.estimated })
            if (mode == TravelMode.DRIVE) assertFalse(route.cues.any { it.path })
            val run = RouteMotion(route)
            assertEquals(route.points.last(), run.advance(run.duration))
        }
    }
}
