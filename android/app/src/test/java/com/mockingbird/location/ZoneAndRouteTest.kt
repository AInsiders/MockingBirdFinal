package com.mockingbird.location

import com.mockingbird.location.data.*
import com.mockingbird.location.location.ZoneEntry
import com.mockingbird.location.routing.*
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class ZoneAndRouteTest {
    private val origin = GeoPoint(37.7749, -122.4194)
    private val middle = origin.destination(150.0, 90f)
    private val end = origin.destination(300.0, 90f)
    private val zone = TriggerZone("1", "Home", origin, 100.0, end)
    private val route = RouteSettings(points = listOf(origin, middle, end), speedKmh = 54f)

    @Test fun firstPreciseInsideFixStartsAndOnlyActualReentryRepeats() {
        val monitor = ZoneEntry(listOf(zone))
        assertEquals(zone, monitor.accept(origin, false, 0))
        assertNull(monitor.accept(origin, false, 0))
        assertNull(monitor.accept(end, false, 0))
        assertNull(monitor.triggered)
        assertEquals(zone, monitor.accept(origin, false, 0))
    }

    @Test fun uncertainAndSimulatedPositionsCannotActivate() {
        val monitor = ZoneEntry(listOf(zone))
        assertNull(monitor.accept(end, true, 0))
        assertNull(monitor.accept(origin, true, 0))
        assertNull(monitor.accept(end, false, 0))
        assertNull(monitor.accept(origin, false, 10001))
        assertNull(monitor.accept(origin.copy(accuracy = 100f), false, 0))
        assertNull(monitor.accept(origin, true, 0))
        assertNull(monitor.accept(origin.destination(99.0, 0f), false, 0))
        assertEquals(zone, monitor.accept(origin.destination(95.0, 0f), false, 0))
    }

    @Test fun outsideHistoryAndAccuracyAreTrackedPerZone() {
        val second = zone.copy(id = "2", center = end)
        val monitor = ZoneEntry(listOf(zone, second))
        val nearEdge = origin.destination(101.0, 90f)
        assertNull(monitor.accept(nearEdge, false, 10))
        assertEquals(ZonePosition.BOUNDARY, monitor.readings.getValue("1").position)
        assertFalse(monitor.readings.getValue("1").outsideConfirmed)
        assertTrue(monitor.readings.getValue("2").outsideConfirmed)
        assertEquals(1.0, monitor.readings.getValue("1").edgeMeters, .001)
        assertEquals(zone, monitor.accept(origin, false, 0))
        assertNull(monitor.accept(end.copy(accuracy = 120f), false, 0))
        assertEquals(zone, monitor.triggered)
        assertEquals(ZonePosition.LOW_ACCURACY, monitor.readings.getValue("2").position)
        assertNull(monitor.accept(end, true, 0))
        assertTrue(monitor.readings.isEmpty())
        assertEquals(second, monitor.accept(end, false, 10))
    }

    @Test fun manualOverrideStaysUntilPreciseExitAndAnotherRealEntry() {
        val watch = ZoneEntry(listOf(zone))
        assertNull(watch.accept(end, false, 0))
        assertNull(watch.accept(origin, true, 0))
        assertEquals(zone, watch.accept(origin, false, 0))
        watch.bypassVisit()
        assertNull(watch.triggered)
        assertEquals(setOf(zone.id), watch.bypassed)
        for (point in listOf(origin, end.copy(accuracy = 75f), origin.destination(101.0, 0f))) {
            assertNull(watch.accept(point, false, 0))
        }
        assertNull(watch.accept(end, true, 0))
        assertNull(watch.accept(end, false, 10_001))
        assertNull(watch.accept(origin, false, 0))
        assertEquals(setOf(zone.id), watch.bypassed)
        assertNull(watch.accept(end, false, 0))
        assertTrue(watch.bypassed.isEmpty())
        assertEquals(zone, watch.accept(origin, false, 0))
    }

    @Test fun completedEntryDoesNotReplayOrFallThroughToAnOverlappingZone() {
        val overlapping = zone.copy(id = "2", name = "Second")
        val watch = ZoneEntry(listOf(zone, overlapping))
        assertNull(watch.accept(end, false, 0))
        assertEquals(zone, watch.accept(origin, false, 0))

        watch.bypassVisit()
        assertNull(watch.accept(origin, false, 0))
        assertNull(watch.accept(end, false, 0))
        watch.updateZones(listOf(overlapping, zone))
        assertEquals(overlapping, watch.accept(origin, false, 0))
    }

    @Test fun reconfiguringAnEntryCircleDiscardsItsEarlierOutsideFix() {
        val watch = ZoneEntry(listOf(zone))
        assertNull(watch.accept(end, false, 0))
        val expanded = zone.copy(radiusMeters = 350.0)
        watch.updateZones(listOf(expanded))
        assertTrue(watch.readings.isEmpty())
        assertEquals(expanded, watch.accept(origin, false, 0))
        assertNull(watch.accept(origin.destination(450.0, 90f), false, 0))
        assertEquals(expanded, watch.accept(origin, false, 0))
    }

    @Test fun tinyZonesWaitForPreciseOutsideAndInsideReadings() {
        val small = zone.copy(radiusMeters = 10.0)
        val watch = ZoneEntry(listOf(small))
        assertNull(watch.accept(end.copy(accuracy = 5.1f), false, 0))
        assertNull(watch.accept(origin.copy(accuracy = 5.1f), false, 0))
        assertNull(watch.accept(GeoPoint(Double.NaN, 10.0), false, 0))
        assertNull(watch.accept(end, false, 0))
        assertNull(watch.accept(origin.destination(9.0, 90f), false, 0))
        assertEquals(small, watch.accept(origin, false, 0))
    }

    @Test fun legacyFixedPinsRemainSelectableAndNewInstallsNeedAChoice() {
        val saved = Gson().fromJson("""{"point":{"latitude":5.0,"longitude":12.0},"updateIntervalMs":1000}""", FixedSettings::class.java)
        assertTrue(saved.selected)
        assertFalse(FixedSettings(selected = false).selected)
    }

    @Test fun disabledAndOverlappingZonesHaveStablePriority() {
        val second = zone.copy(id = "2")
        val monitor = ZoneEntry(listOf(zone.copy(enabled = false), second, zone.copy(id = "3")))
        monitor.accept(end, false, 0)
        assertEquals(second, monitor.accept(origin, false, 0))
    }

    @Test fun accelerationAndBrakeAreBoundedAndArrivalIsExact() {
        val trip = RouteMotion(route)
        assertEquals(0f, trip.advance(0.0).speedMps, 0f)
        var previous = 0f
        var peak = 0f
        var braking = false
        repeat(400) {
            val point = trip.advance(0.1)
            assertTrue(point.speedMps in 0f..15.001f)
            assertTrue(point.speedMps - previous in -0.261f..0.181f)
            if (point.speedMps < previous) braking = true
            previous = point.speedMps
            peak = maxOf(peak, previous)
        }
        assertTrue(braking)
        assertEquals(15f, peak, 0.001f)
        assertTrue(trip.finished)
        assertEquals(end, trip.advance(0.0))
    }

    @Test fun bendAndTimedStopAffectPlaybackBeforeThePoint() {
        val turn = route.copy(points = listOf(origin, middle, middle.destination(150.0, 0f)))
        val curved = RouteMotion(turn)
        assertEquals(1, curved.turns)
        assertTrue(curved.duration > RouteMotion(route).duration)
        val trip = RouteMotion(turn.copy(cues = listOf(RouteCue(1, 5.0))))
        val arrival = RouteMotion(route.copy(points = listOf(origin, middle))).duration
        val before = trip.advance(arrival - 1.0)
        assertEquals(2.6f, before.speedMps, 0.01f)
        val wait = trip.advance(1.01)
        assertEquals(0f, wait.speedMps, 0f)
        assertEquals(0.0, wait.distanceMetersTo(middle), 0.001)
        assertEquals(wait, trip.advance(4.9))
        assertTrue(trip.advance(0.5).speedMps > 0)
    }

    @Test fun slowCueSnapsWithoutMovingGeometryAndKeepsStopIndices() {
        val marked = route.mark(middle, waitSeconds = 6.0)
        val side = origin.destination(75.0, 90f).destination(12.0, 0f)
        val updated = marked.mark(side, limitKmh = 9.0)
        assertEquals(4, updated.points.size)
        assertEquals(300.0, RouteMotion(updated).distance, 0.01)
        assertEquals(2, updated.cues.last().index)
        assertEquals(6.0, updated.cues.last().waitSeconds, 0.0)
        val trip = RouteMotion(updated)
        var slowest = Double.MAX_VALUE
        repeat(2000) {
            val point = trip.advance(0.02)
            if (point.distanceMetersTo(updated.points[1]) < 0.1) slowest = minOf(slowest, point.speedMps.toDouble())
        }
        assertEquals(2.5, slowest, 0.08)
        assertEquals(1, updated.clearCue(1).cues.size)
    }

    @Test fun duplicateLegsLoopAndLongTicksAreSafe() {
        val trip = RouteMotion(route.copy(points = listOf(origin, origin, middle, end, end), loop = true))
        val fix = trip.advance(2 * trip.duration + 1.0)
        assertFalse(trip.finished)
        assertEquals(0.9, origin.distanceMetersTo(fix), 0.001)
        assertThrows(IllegalArgumentException::class.java) { RouteMotion(route.copy(points = listOf(origin, origin))) }
    }

    @Test fun gpxRetainsRecordedSpeedCapsStopsAndPresets() {
        val xml = """<gpx xmlns="http://www.topografix.com/GPX/1/1"><trk><trkseg>
            <trkpt lat="0" lon="0"><time>2026-01-01T00:00:00Z</time></trkpt>
            <trkpt lat="0" lon="0.001"><time>2026-01-01T00:00:20Z</time></trkpt>
            <trkpt lat="0" lon="0.001"><time>2026-01-01T00:00:28Z</time></trkpt>
            <trkpt lat="0" lon="0.002"><time>2026-01-01T00:00:38Z</time></trkpt>
        </trkseg></trk></gpx>"""
        val track = GpxReader.read(xml.byteInputStream())
        assertEquals(3, track.points.size)
        assertEquals(20.015, track.cues.first().segmentKmh!!, 0.01)
        assertEquals(8.0, track.cues.last().waitSeconds, 0.0)
        val preset = RoutePreset("trip", "GPX", track.points, false, Playback(40f, false, track.cues, true))
        assertEquals(track, Gson().fromJson(Gson().toJson(preset), RoutePreset::class.java).settings())
        assertTrue(RouteMotion(track).duration > 38.0)
    }

    @Test fun malformedTracksAndUnconnectedSegmentsAreRejected() {
        for (xml in listOf("<gpx/>", "<gpx><rte><rtept lat='91' lon='0'/></rte></gpx>",
            "<gpx><trk><trkseg/><trkseg/></trk></gpx>", "<!DOCTYPE gpx><gpx/>")) {
            assertThrows(IllegalArgumentException::class.java) { GpxReader.read(xml.byteInputStream()) }
        }
    }

    @Test fun oldZonesAndPresetsKeepTheirDefaults() {
        val gson = Gson()
        val legacyZone = gson.fromJson(gson.toJson(zone), TriggerZone::class.java)
        assertEquals(zone, legacyZone)
        val oldRoute = RoutePreset("trip", "Old", route.points, true)
        assertEquals(route.points, oldRoute.settings().points)
        assertTrue(oldRoute.settings().useOnlineRoadFollow)
        assertTrue(gson.fromJson("""{"speedKmh":25}""", RouteSettings::class.java).cues.isEmpty())
    }
}
