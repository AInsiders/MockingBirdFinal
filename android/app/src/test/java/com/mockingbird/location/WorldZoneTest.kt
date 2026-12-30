package com.mockingbird.location

import com.mockingbird.location.data.*
import com.mockingbird.location.location.*
import com.google.gson.Gson
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class WorldZoneTest {
    private val center = GeoPoint(38.0, 179.99)
    private val zone = TriggerZone("local", "Local", center, 100.0, GeoPoint(30.0, 0.0))
    private val world = zone.copy(id = "world", radiusMeters = WORLD_RADIUS_METERS)
    private val antipode = GeoPoint(-38.0, -0.01)

    @Test fun globalVisitsIncludeAntipodeAndRequireManualResumeAfterOverride() {
        assertEquals(ceil(PI * EARTH_RADIUS_METERS), WORLD_RADIUS_METERS, 0.0)
        val entry = ZoneEntry(listOf(world))
        assertNull(entry.accept(antipode, true, 0))
        assertNull(entry.accept(center, false, -1))
        assertNull(entry.accept(center.copy(accuracy = 60f), false, 0))
        assertEquals(world, entry.accept(antipode, false, 0))
        entry.bypassVisit()
        assertNull(entry.accept(center, false, 0))
        assertNull(entry.accept(antipode, false, 0))
        val recreated = ZoneEntry(listOf(world), entry.bypassed)
        assertNull(recreated.accept(center, false, 0))
        recreated.resumeZones()
        assertNull(recreated.accept(antipode, true, 0))
        assertEquals(world, recreated.accept(antipode, false, 0))
    }

    @Test fun automaticPriorityCanInterruptFallbackButCannotIgnoreVisitOverride() {
        val entry = ZoneEntry(listOf(zone, world))
        assertEquals(world, entry.accept(antipode, false, 0))
        assertEquals(zone, entry.accept(center, false, 0))
        assertNull(entry.accept(center.destination(101.0, 15f), false, 0))
        assertEquals(zone, entry.triggered)
        assertEquals(world, entry.accept(antipode, false, 0))
        entry.bypassVisit()
        assertEquals(zone, entry.accept(center, false, 0))
        entry.bypassVisit()
        assertNull(entry.accept(center, false, 1))
        assertNull(entry.accept(antipode, false, 1))
        assertEquals(setOf(world.id), entry.bypassed)
        assertEquals(zone, entry.accept(center, false, 1))
        entry.updateZones(listOf(world.copy(enabled = false)))
        assertTrue(entry.bypassed.isEmpty())
        assertNull(entry.triggered)
    }

    @Test fun globalSamplesAreUniformOnTheSphereEvenAtThePoles() {
        for (lat in listOf(-90.0, 0.0, 38.0, 90.0)) {
            val model = RandomMotion(RandomSettings(GeoPoint(lat, 179.0), WORLD_RADIUS_METERS), Random(31))
            val cells = IntArray(8)
            repeat(16_000) {
                val point = model.advanceMillis(1_000)
                assertTrue(point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0)
                val east = ((point.longitude + 180) / 90).toInt().coerceIn(0, 3)
                cells[if (point.latitude >= 0.0) east + 4 else east]++
            }
            assertTrue(cells.contentToString(), cells.all { it in 1800..2200 })
        }
    }

    @Test fun samplingAndMercatorAreaAgreeForPolarAndLargeCaps() {
        for (lat in listOf(0.0, 65.0, 89.99, -90.0)) {
            val anchor = GeoPoint(lat, 179.99)
            for (radius in listOf(5.0, 500_000.0, 10_000_000.0, 18_000_000.0, WORLD_RADIUS_METERS)) {
                val cap = SphericalArea(lat, radius)
                val model = RandomMotion(RandomSettings(anchor, radius), Random(81))
                repeat(600) {
                    val p = model.advanceMillis(1_000)
                    assertTrue(anchor.distanceMetersTo(p) <= radius + .01)
                }
                for (y in -85..85 step 5) {
                    val width = cap.halfWidth(Math.toRadians(y.toDouble()))
                    for (x in -180..180 step 10) {
                        val point = GeoPoint(y.toDouble(), x.toDouble())
                        val delta = abs((x - anchor.longitude + 540) % 360 - 180)
                        val inDrawing = width != null && delta <= Math.toDegrees(width) + 1e-8
                        assertEquals(anchor.distanceMetersTo(point) <= radius, inDrawing)
                    }
                }
            }
        }
    }

    @Test fun scatterRetainsLocationAndClockAcrossHeartbeatsAtBothLimits() {
        for (duration in listOf(1_000L, 61_000L, 3_723_000L, 86_399_000L, 86_400_000L)) {
            val area = RandomSettings(center, WORLD_RADIUS_METERS, duration)
            assertEquals(area, Gson().fromJson(Gson().toJson(area), RandomSettings::class.java))
            val motion = RandomMotion(area, Random(11))
            val first = motion.advanceMillis(0)
            assertEquals(1_000L, motion.refreshMs)
            assertEquals(first, motion.advanceMillis(duration - 1))
            assertEquals(1L, motion.refreshMs)
            val second = motion.advanceMillis(1)
            assertNotEquals(first, second)
            assertEquals(second, motion.advanceMillis(0))
            assertEquals(second, motion.advanceMillis(duration - 1))
            assertNotEquals(second, motion.advanceMillis(1))
            val next = motion.advanceMillis(3 * duration + 250)
            assertEquals(next, motion.advanceMillis(duration - 251))
            assertNotEquals(next, motion.advanceMillis(1))
        }
        assertEquals(1_000L, RandomMotion(RandomSettings(center, 25.0, 200)).intervalMs)
        assertThrows(IllegalArgumentException::class.java) { RandomMotion(RandomSettings(center, 25.0, 86_400_001L)) }
        assertThrows(IllegalArgumentException::class.java) { RandomMotion(RandomSettings(center, WORLD_RADIUS_METERS + 1)) }
    }

    @Test fun dailyScatterHoldsThroughEveryOneSecondRefresh() {
        val area = RandomSettings(center, WORLD_RADIUS_METERS, 86_400_000L)
        val motion = RandomMotion(area, Random(15))
        val start = motion.advanceMillis(0)
        repeat(86_399) { assertEquals(start, motion.advanceMillis(1_000)) }
        assertNotEquals(start, motion.advanceMillis(1_000))
    }
}
