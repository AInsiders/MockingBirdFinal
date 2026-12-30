package com.mockingbird.location

import com.mockingbird.location.data.*
import com.mockingbird.location.routing.RouteMotion
import com.mockingbird.location.ui.ModeAssistant
import com.mockingbird.location.ui.components.parseCoord
import com.mockingbird.location.ui.components.coordinateText
import org.junit.Assert.*
import org.junit.Test

class SimulationTest {
    private val start = GeoPoint(37.7749, -122.4194)
    private val bend = start.destination(20.0, 90f)
    private val end = bend.destination(50.0, 0f)

    @Test fun fractionalStepsDoNotJumpAhead() {
        val route = RouteMotion(RouteSettings(listOf(start, bend)))
        assertEquals(0.0, start.distanceMetersTo(route.advance(0.0)), 0.0001)
        repeat(10) { route.advance(0.1) }
        assertEquals(0.9, start.distanceMetersTo(route.advance(0.0)), 0.0001)
        assertFalse(route.finished)
    }

    @Test fun repeatedVerticesPreserveCornerSlowdownsAndArrival() {
        val route = RouteMotion(RouteSettings(listOf(start, bend, bend, end)))
        val expected = RouteMotion(RouteSettings(listOf(start, bend, end)))
        assertEquals(1, route.turns)
        assertEquals(expected.duration, route.duration, 0.0001)
        val midway = route.advance(route.duration / 2)
        assertEquals(0.0, midway.distanceMetersTo(expected.advance(expected.duration / 2)), .001)
        assertEquals(50.0, bend.distanceMetersTo(midway) + end.distanceMetersTo(midway), .001)
        assertEquals(end, route.advance(100.0))
        assertTrue(route.finished)
        assertEquals(end, route.advance(0.0))
    }

    @Test fun stationaryAndAntipodalRoutesAreBounded() {
        assertThrows(IllegalArgumentException::class.java) { RouteMotion(RouteSettings(listOf(start, start))) }
        val antipode = GeoPoint(-start.latitude, start.longitude + 180)
        assertTrue(start.distanceMetersTo(antipode).isFinite())
        assertTrue(RouteMotion(RouteSettings(listOf(start, antipode))).advance(10.0).latitude.isFinite())
    }

    @Test fun progressIncludesStopsAndResetsAtTheEndOfEachRepeat() {
        val settings = RouteSettings(listOf(start, bend), cues = listOf(RouteCue(0, waitSeconds = 20.0)))
        val route = RouteMotion(settings)
        val total = route.remainingSeconds
        assertEquals(0f, route.fraction, 0f)
        route.advance(5.0)
        assertEquals(total - 5, route.remainingSeconds)
        assertEquals(0f, route.advance(0.0).speedMps, 0f)
        route.advance(route.duration)
        assertEquals(1f, route.fraction, 0f)
        assertEquals(0L, route.remainingSeconds)
        val looping = RouteMotion(settings.copy(loop = true))
        looping.advance(looping.duration * 2.25)
        assertEquals(0.25f, looping.fraction, .00001f)
        assertFalse(looping.finished)
    }

    @Test fun crossingDateLineWrapsLongitude() {
        val origin = GeoPoint(0.0, 179.99999)
        val destination = origin.destination(1000.0, 90f)
        assertTrue(destination.longitude in -180.0..-179.0)
        assertEquals(1000.0, origin.distanceMetersTo(destination), 0.001)
    }

    @Test fun editingPrecisionIsReadableAndRoundTripsToWithinTenCentimeters() {
        val original = GeoPoint(51.50735012345, -0.12775666666666)
        val lat = original.latitude.coordinateText()
        val lon = original.longitude.coordinateText()
        assertEquals("51.507350", lat)
        assertEquals("-0.127757", lon)
        val parsed = checkNotNull(parseCoord(lat, lon))
        assertTrue(original.distanceMetersTo(GeoPoint(parsed.first, parsed.second)) < 0.1)
    }

    @Test fun coordinatesAcceptLocaleAndRejectInvalidInput() {
        assertEquals(-90.0 to 180.0, parseCoord("-90", "180"))
        assertEquals(52.1 to -1.3, parseCoord("52,1", " -1,3 "))
        for (bad in listOf("NaN", "Infinity", "91", "", "1,2,3")) assertNull(parseCoord(bad, "0"))
        assertNull(parseCoord("0", "-181"))
    }

    @Test fun appRunsWithoutNetworkPermissions() {
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("android.permission.INTERNET"))
        assertFalse(manifest.contains("android.permission.ACCESS_NETWORK_STATE"))
    }

    @Test fun localAssistantUnderstandsEachDestinationAndAbstains() {
        val intents = mapOf("stay still" to "fixed", "drive a route" to "route", "wander nearby" to "random",
            "steer manually" to "joystick", "jump inside a zone" to "zones", "saved pins" to "presets",
            "import offline maps" to "maps")
        intents.forEach { (query, expected) -> assertEquals(query, expected, ModeAssistant.suggest(query).first()) }
        assertTrue(ModeAssistant.suggest("hello").isEmpty())
    }
}
