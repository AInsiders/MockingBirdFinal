package com.mockingbird.location

import com.google.gson.Gson
import com.mockingbird.location.data.*
import com.mockingbird.location.location.RandomMotion
import com.mockingbird.location.location.ZoneEntry
import com.mockingbird.location.location.overlaps
import com.mockingbird.location.location.prioritize
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class RandomMotionTest {
    private val origin = GeoPoint(40.72, -74.01)
    private val area = RandomSettings(origin, 50.0, 1000L, walkSpeedKmh = 5f)

    @Test fun continuousMovementStaysInsideTheCircleAcrossTurnsAndDateLine() {
        for ((center, radius) in listOf(origin to 5.0, GeoPoint(80.0, 179.99999) to 2000.0,
                GeoPoint(-12.0, -179.99999) to 55.0)) {
            val model = RandomMotion(area.copy(origin = center, radiusMeters = radius, walkSpeedKmh = 12f), Random(7))
            assertEquals(250L, model.intervalMs)
            var last = model.advance(0.0)
            assertEquals(center, last)
            var distance = 0.0
            repeat(6000) {
                val point = model.advance(0.25)
                val step = last.distanceMetersTo(point)
                assertTrue(step <= 12.0 / 3.6 * 0.25 + 0.002)
                assertTrue(center.distanceMetersTo(point) <= radius + 0.002)
                assertTrue(point.longitude in -180.0..180.0)
                assertTrue(point.speedMps in 0f..3.334f)
                assertTrue(point.speedMps - last.speedMps <= 1.8 * 0.25 + 0.001)
                assertTrue(last.speedMps - point.speedMps <= 2.6 * 0.25 + 0.001)
                distance += step
                last = point
            }
            assertTrue(distance > 1000)
        }
    }

    @Test fun scatterIsUniformByAreaAndStationaryAtEachSample() {
        val model = RandomMotion(area.copy(walkSpeedKmh = 0f, intervalMs = 1_000), Random(12))
        assertEquals(1_000L, model.intervalMs)
        val squared = (1..8000).map {
            val p = model.advance(1.0)
            val distance = p.distanceMetersTo(origin) / area.radiusMeters
            assertTrue(distance <= 1.0)
            assertEquals(0f, p.speedMps)
            distance * distance
        }
        assertEquals(0.5, squared.average(), 0.02)
    }

    @Test fun resumeLimitsBacklogAndRejectsImpossibleInput() {
        val model = RandomMotion(area, Random(13))
        val last = model.advance(1.5)
        assertTrue(last.distanceMetersTo(model.advance(7200.0)) < 2.8)
        assertThrows(IllegalArgumentException::class.java) { model.advance(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { RandomMotion(area.copy(radiusMeters = 0.0)) }
        assertThrows(IllegalArgumentException::class.java) { RandomMotion(area.copy(walkSpeedKmh = 55f)) }
        assertThrows(IllegalArgumentException::class.java) { RandomMotion(area.copy(walkSpeedKmh = 0f, intervalMs = 10)) }
    }

    @Test fun oldAreasScatterAndNewSettingsRoundTrip() {
        val gson = Gson()
        val legacy = gson.toJsonTree(area).asJsonObject.apply { remove("walkSpeedKmh") }
        assertFalse(gson.fromJson(legacy, RandomSettings::class.java).walking)
        val old = gson.fromJson("""{"wanderMeters":100,"intervalMs":2000}""", ZoneAction::class.java)
        assertEquals(0f, old.walkSpeedKmh)
        val preset = LocationPreset("id", "Morning", origin, area)
        assertEquals(preset, gson.fromJson(gson.toJson(preset), LocationPreset::class.java))
        val action = ZoneAction(55.0, walkSpeedKmh = 8f)
        assertEquals(action, gson.fromJson(gson.toJson(action), ZoneAction::class.java))
    }

    @Test fun priorityOnlyAffectsEnabledZonesWithConfirmedEntry() {
        val a = TriggerZone("a", "First", origin, 40.0, origin)
        val b = a.copy(id = "b", center = origin.destination(20.0, 180f))
        val c = a.copy(id = "c", enabled = false)
        val list = listOf(a, b, c)
        assertTrue(a.overlaps(b))
        assertFalse(a.overlaps(b.copy(center = origin.destination(81.0, 180f))))
        assertSame(list, list.prioritize("unknown"))
        val order = list.prioritize("b")
        assertEquals(listOf(b, a, c), order)
        val monitor = ZoneEntry(order.prioritize("c"))
        assertNull(monitor.accept(origin, true, 1))
        assertNull(monitor.accept(origin.destination(300.0, 0f), false, 1))
        assertNull(monitor.accept(origin, true, 1))
        assertEquals(b, monitor.accept(origin, false, 1))
    }
}
