package com.mockingbird.location

import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.RouteSettings
import com.mockingbird.location.routing.RouteMotion
import com.mockingbird.location.routing.StreetMap
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StreetMapTest {
    private val sample = File("../tools/examples/Signal-loop.osm")
    private val start = GeoPoint(37.77490, -122.41940)
    private val end = GeoPoint(37.77590, -122.41840)

    @Test fun routingUsesStreetLimitsSignalsAndStops() = runBlocking {
        val map = StreetMap.read(sample)
        assertEquals(6, map.edges.size)
        assertEquals(2, map.controlCount)
        assertTrue(map.covers(start) && map.covers(end))
        val plan = map.graph.follow(RouteSettings(points = listOf(start, end), speedKmh = 80f))
        assertTrue(plan.localStreets)
        assertEquals(5, plan.points.size)
        assertEquals(32.0, plan.cues[0].segmentKmh!!, 0.001)
        assertEquals(12.0, plan.cues[1].limitKmh!!, 0.001)
        assertEquals(25.0, plan.cues[2].segmentKmh!!, 0.001)
        assertEquals(2.0, plan.cues[3].waitSeconds, 0.001)
        assertFalse(plan.cues.any { it.estimated })
        val trip = RouteMotion(plan)
        assertTrue(trip.duration > 25.0)
        assertEquals(end, trip.advance(trip.duration))
    }

    @Test fun oneWayStreetCannotBeFollowedBackwards() = runBlocking {
        val map = StreetMap.read(sample)
        val plan = map.graph.follow(RouteSettings(points = listOf(end, start)))
        assertEquals(3, plan.points.size)
        assertEquals(GeoPoint(37.77590, -122.41940), plan.points[1])
        assertEquals(10.0, plan.cues.first().segmentKmh!!, 0.001)
    }

    @Test fun refusesUnsafeOrNonRoadXml() {
        val temp = File.createTempFile("streets", ".osm")
        try {
            for (data in listOf("<!DOCTYPE osm><osm/>", "<osm/>", "<map/>", "<osm><node lat='101' lon='2' id='12'/></osm>",
                sample.readText().replace("k=\"highway\"", "k=\"ignored\""))) {
                temp.writeText(data)
                assertThrows(IllegalArgumentException::class.java) { StreetMap.read(temp) }
            }
        } finally { temp.delete() }
    }
}
