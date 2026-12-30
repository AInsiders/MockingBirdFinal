package com.mockingbird.location

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.SystemClock
import android.provider.ContactsContract
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.location.LocationCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mockingbird.location.data.*
import com.mockingbird.location.service.SimulationService
import com.mockingbird.location.ui.AppViewModel
import com.mockingbird.location.ui.screens.TestContact
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.cos

@RunWith(AndroidJUnit4::class)
class OfflineWorkflowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as MockingbirdApp
    private fun model(): AppViewModel {
        lateinit var model: AppViewModel
        ui.activityRule.scenario.onActivity { model = ViewModelProvider(it)[AppViewModel::class.java] }
        return model
    }
    private fun click(text: String) = ui.onNodeWithText(text).performClick()
    private fun waitFor(text: String) = ui.waitUntil(20000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun overlappingZonesPreviewThenReorderAndPersistWithoutStarting() {
        val model = model()
        val prefs = app.container.preferences
        val key = "qa-" + SystemClock.elapsedRealtime()
        val point = GeoPoint(48.8566, 2.3522)
        val a = TriggerZone(key + "1", "First-$key", point, 150.0, point)
        val b = TriggerZone(key + "2", "Second-$key", point, 140.0, GeoPoint(40.0, 4.0))
        try {
            runBlocking { prefs.editZones { listOf(a, b) + it } }
            click("Zones")
            waitFor("Overlaps " + a.name)
            ui.onAllNodesWithText("Preview")[1].performScrollTo().performClick()
            ui.onNodeWithText("Show entry").performScrollTo().assertIsDisplayed()
            ui.onAllNodesWithText("Move first")[0].performScrollTo().performClick()
            ui.waitUntil(10000) { model.zones.value.firstOrNull()?.id == b.id }
            assertEquals(listOf(b, a), runBlocking { prefs.triggerZones.first().take(2) })
            assertEquals(RunState.STOPPED, model.snapshot.value.runState)
        } finally {
            runBlocking { prefs.editZones { zones -> zones.filterNot { it.id == a.id || it.id == b.id } } }
        }
    }

    @Test @android.annotation.SuppressLint("MissingPermission")
    fun fixedProviderReportsAccuracyAltitudeAndBearing() {
        val model = model()
        val context = app
        assumeTrue(context.container.mockEngine.isMockAppSelected())
        val prefs = context.container.preferences
        val saved = runBlocking { prefs.fixedSettings.first() }
        val location = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val point = GeoPoint(37.775, -122.415, altitude = 253.0, accuracy = 11f, bearing = 131f)
        try {
            ui.runOnIdle { model.updateFixed(FixedSettings(point, 250), run = true) }
            ui.waitUntil(10000) { model.snapshot.value.report.state == FixState.SIMULATED }
            val l = checkNotNull(location.getLastKnownLocation(LocationManager.GPS_PROVIDER))
            assertTrue(LocationCompat.isMock(l))
            assertEquals(point.latitude, l.latitude, 0.000001)
            assertEquals(point.longitude, l.longitude, 0.000001)
            assertEquals(point.altitude, l.altitude, 0.01)
            assertEquals(point.accuracy, l.accuracy, 0.01f)
            assertEquals(point.bearing, l.bearing, 0.01f)
            assertEquals(0f, l.speed, 0.01f)
        } finally {
            SimulationService.stop(context)
            ui.waitUntil(5000) { model.snapshot.value.runState == RunState.STOPPED }
            runBlocking { prefs.saveFixedSettings(saved) }
        }
    }

    @Test fun savedAreaLoadsIntoWanderWithoutArmingOrChangingEntry() {
        val name = "Sample area " + SystemClock.elapsedRealtime()
        val preferences = app.container.preferences
        try {
            click("Random")
            // A fresh device GPS reading may be unavailable after another provider test.
            // Choose the center through the UI so this test is independent of test order.
            ui.onNodeWithText("Choose area").performScrollTo().performClick()
            waitFor("Choose center")
            ui.onNodeWithText("Latitude").performTextReplacement("37.7781")
            ui.onNodeWithText("Longitude").performTextReplacement("-122.4200")
            ui.onNodeWithText("Apply").assertIsEnabled().performClick()
            ui.onNodeWithText("Walk").performScrollTo().performClick()
            ui.onNodeWithContentDescription("Edit Area radius").performScrollTo().performClick()
            ui.onNode(hasSetTextAction()).performTextReplacement("234")
            click("Apply")
            ui.onNodeWithText("Save area").assertIsEnabled().performClick()
            waitFor("Area name")
            ui.onNodeWithText("Area name").performTextInput(name)
            click("Save")
            ui.waitUntil(10000) { ui.onAllNodesWithText("Area name").fetchSemanticsNodes().isEmpty() }
            click("Zones")
            ui.onNode(hasText("New zone") or hasText("Create zone")).performClick()
            click("Next · Automation")
            click("Wander")
            click("Choose area")
            waitFor(name)
            ui.onNodeWithText(name).performScrollTo().performClick()
            ui.onNodeWithText("Walk").assertIsSelected()
            ui.onNodeWithText("234 m").performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription("Arm enabled zones after saving").assertIsOff().performClick()
            ui.onNodeWithText("Save & arm").assertIsDisplayed()
            click("Back")
            ui.onNodeWithText("150 m").performScrollTo().assertIsDisplayed()
            click("Cancel")
            assertEquals(RunState.STOPPED, app.container.simulation.snapshot.value.runState)
        } finally {
            runBlocking { preferences.editLocations { list -> list.filterNot { it.name == name } } }
        }
    }

    @Test fun includedAreaPickerSearchesOfflineAndStartsAnEditableDraft() {
        click("Route")
        ui.onNodeWithText("Included areas").performScrollTo().performClick()
        ui.onNodeWithText("City or country").performTextInput("San Francisco")
        ui.onNode(hasText("San Francisco") and !hasSetTextAction()).performClick()
        ui.onNodeWithText("Plan · San Francisco").assertIsDisplayed()
        ui.onNodeWithText("To").assertIsSelected()
        ui.onNodeWithText("Find route").assertIsNotEnabled()
    }

    @Test fun sampleTripUsesSelectedProfileAndDoesNotStartAutomatically() {
        click("Route")
        click("Bike")
        ui.onNodeWithText("Included areas").performScrollTo().performClick()
        click("Try a trip")
        ui.onNodeWithText("City or country").performTextInput("Toronto")
        ui.onNode(hasText("Toronto") and !hasSetTextAction()).performClick()
        waitFor("Bike · Toronto")
        ui.onNodeWithText("Start").assertIsDisplayed()
        assertEquals(RunState.STOPPED, app.container.simulation.snapshot.value.runState)
    }

    @Test fun offlineStreetSearchReturnsANamedStreetWithoutMovingTheActiveSource() {
        click("World")
        ui.onNodeWithText("Search cities or countries").performTextInput("Market Street, San Francisco")
        waitFor("Market Street")
        click("Market Street")
        ui.onNodeWithText("Use point").assertIsEnabled().performClick()
        assertEquals(RunState.STOPPED, app.container.simulation.snapshot.value.runState)
    }

    @Test fun deviceTestsPostLocallyAndPrepareOnlyAContactDraft() {
        val manager = app.getSystemService(NotificationManager::class.java)
        assumeTrue(manager.areNotificationsEnabled())
        ui.onNodeWithContentDescription("Tools and saved items").performClick()
        ui.onNodeWithText("Device tests").performScrollTo().performClick()
        click("Post test notification")
        fun posted() = manager.activeNotifications.any {
            it.notification.extras.getString(Notification.EXTRA_TITLE)?.startsWith("Test · ") == true
        }
        ui.waitUntil(5000) { posted() }
        click("Clear test notification")
        ui.waitUntil(5000) { !posted() }
        click("Contact")
        ui.onNodeWithText("New sample").performScrollTo().performClick()
        ui.onNodeWithText("@example.com", substring = true).assertExists()
        val draft = TestContact.sample(17)
        val intent = draft.insertIntent()
        assertEquals(Intent.ACTION_INSERT, intent.action)
        assertEquals(ContactsContract.RawContacts.CONTENT_TYPE, intent.type)
        assertEquals(draft.email, intent.getStringExtra(ContactsContract.Intents.Insert.EMAIL))
    }

    @Test fun changingTravelModeReroutesAndAndroidReceivesTheStreetPath() {
        val model = model()
        val context = app
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val pins = listOf(GeoPoint(37.7749, -122.4194), GeoPoint(37.7775, -122.413))
        ui.runOnIdle { model.routeDraft.value = RouteSettings(points = pins) }
        click("Route")
        click("Find route")
        val paths = mutableMapOf<TravelMode, RouteSettings>()
        for (travel in listOf(TravelMode.DRIVE, TravelMode.WALK, TravelMode.RUN, TravelMode.BIKE)) {
            if (travel != TravelMode.DRIVE) click(travel.label)
            waitFor("${travel.label} · San Francisco")
            ui.waitUntil(15000) { model.routeDraft.value?.let { it.localStreets && it.travel == travel } == true }
            val route = model.routeDraft.value!!
            paths[travel] = route
            assertEquals(pins, route.anchors)
            assertFalse(route.cues.any { it.estimated })
            ui.onNodeWithText(travel.label).assertIsSelected()
        }
        assertNotEquals(paths.getValue(TravelMode.WALK).points, paths.getValue(TravelMode.DRIVE).points)
        assertNotEquals(paths.getValue(TravelMode.BIKE).points, paths.getValue(TravelMode.DRIVE).points)
        assumeTrue(context.container.mockEngine.isMockAppSelected())
        try {
            click("Start")
            ui.waitUntil(10000) { model.snapshot.value.report.state == FixState.SIMULATED }
            val path = paths.getValue(TravelMode.BIKE).points
            @android.annotation.SuppressLint("MissingPermission")
            fun read(): GeoPoint {
                val l = checkNotNull(manager.getLastKnownLocation(LocationManager.GPS_PROVIDER))
                assertTrue(LocationCompat.isMock(l))
                return GeoPoint(l.latitude, l.longitude)
            }
            val first = read()
            var last = first
            repeat(12) {
                SystemClock.sleep(280)
                last = read()
                val gap = path.zipWithNext().minOf { (a, b) ->
                    val angle = Math.toRadians((a.bearingTo(last) - a.bearingTo(b)).toDouble())
                    val d = (a.distanceMetersTo(last) * cos(angle)).coerceIn(0.0, a.distanceMetersTo(b))
                    a.destination(d, a.bearingTo(b)).distanceMetersTo(last)
                }
                assertTrue("Android GPS left the planned path by $gap metres", gap < 0.25)
            }
            assertTrue(first.distanceMetersTo(last) > 1)
            click("Pause")
            ui.waitUntil(5000) { model.snapshot.value.runState == RunState.PAUSED }
            val held = read()
            SystemClock.sleep(1200)
            assertTrue(held.distanceMetersTo(read()) < 0.01)
            click("Resume")
            ui.waitUntil(6000) { read().distanceMetersTo(held) > 0.5 }
            click("Stop")
            ui.waitUntil(5000) { model.snapshot.value.runState == RunState.STOPPED }
        } finally {
            if (model.snapshot.value.runState != RunState.STOPPED) SimulationService.stop(context)
        }
    }
}
