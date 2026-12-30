package com.mockingbird.location

import android.location.LocationManager
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.location.LocationCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mockingbird.location.data.*
import com.mockingbird.location.service.SimulationService
import com.mockingbird.location.ui.AppViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorldControlsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as MockingbirdApp
    private fun model(): AppViewModel {
        lateinit var model: AppViewModel
        ui.activityRule.scenario.onActivity { model = ViewModelProvider(it)[AppViewModel::class.java] }
        return model
    }
    private fun click(label: String) = ui.onNodeWithText(label).performClick()
    private fun scroll(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()
    private fun preset(label: String) = ui.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog())).performScrollTo().performClick()
    private fun wheel(label: String, value: Int) {
        val unit = when (label) { "Hours" -> "hr"; "Minutes" -> "min"; else -> "sec" }
        ui.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.SetProgress) { it(value.toFloat()) }
        ui.waitForIdle()
        ui.onNodeWithContentDescription(label).assert(SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription, "$value $unit"))
    }

    // An optional host fixture takes screenshots of the normal activity and its dialog.
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("screenshots") != "true") return
        ui.waitForIdle()
        SystemClock.sleep(550)
        android.util.Log.i("MockingbirdUiQa", name)
        SystemClock.sleep(1800)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun wheelScrollPresetsBoundsCancelAndRestoreAcrossTabs() {
        click("Random")
        scroll("Scatter")
        ui.onNodeWithContentDescription("Whole world for Area radius").performScrollTo().performClick()
        ui.onNodeWithText("Randomize every").performScrollTo()
        capture("random")
        click("Randomize every")
        preset("1 s")
        wheel("Seconds", 0)
        ui.onNodeWithText("Apply").assertIsNotEnabled()
        wheel("Seconds", 1)
        ui.onNodeWithContentDescription("Seconds").performTouchInput { swipeUp() }
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Seconds").assert(!SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription, "1 sec"))
        wheel("Hours", 2)
        wheel("Minutes", 13)
        wheel("Seconds", 40)
        ui.onNodeWithContentDescription("Seconds").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.onNodeWithContentDescription("Seconds").performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNodeWithText("2 h 13 min 41 s").assertIsDisplayed()
        capture("interval")
        click("Apply")
        click("Fixed")
        click("Random")
        ui.onNodeWithText("2 h 13 min 41 s").performScrollTo().assertIsDisplayed()
        click("Randomize every")
        preset("24 h")
        ui.onNodeWithContentDescription("Minutes").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Seconds").assertIsNotEnabled()
        click("Cancel")
        ui.onNodeWithText("2 h 13 min 41 s").performScrollTo().assertIsDisplayed()
        click("Randomize every")
        preset("24 h")
        preset("1 s")
        ui.onNodeWithText("Apply").assertIsEnabled().performClick()
        ui.onNodeWithText("1 s").performScrollTo().assertIsDisplayed()
        click("Randomize every")
        preset("24 h")
        click("Apply")
        ui.onNodeWithText("24 h").performScrollTo().assertIsDisplayed()
        assertEquals(RunState.STOPPED, app.container.simulation.snapshot.value.runState)
    }

    @Test fun savedZoneKeepsSeparateWorldEntryAndDailyWanderSettings() {
        val vm = model()
        val prefs = app.container.preferences
        val prior = runBlocking { prefs.triggerZones.first() }
        try {
            click("Zones")
            ui.onNode(hasText("Create zone") or hasText("New zone")).performClick()
            ui.onNodeWithContentDescription("Whole world for Entry radius").performScrollTo().performClick()
            capture("entry")
            click("Next · Automation")
            click("Wander")
            scroll("Scatter")
            ui.onNodeWithContentDescription("Whole world for Wander radius").performScrollTo().performClick()
            scroll("Randomize every")
            preset("24 h")
            click("Apply")
            ui.onNodeWithText("24 h").performScrollTo().assertIsDisplayed()
            capture("wander")
            click("Save zone")
            ui.waitUntil(10_000) { vm.zones.value.size == prior.size + 1 }
            val zone = runBlocking { prefs.triggerZones.first().last() }
            assertEquals(WORLD_RADIUS_METERS, zone.radiusMeters, 0.0)
            assertEquals(WORLD_RADIUS_METERS, zone.action!!.wanderMeters, 0.0)
            assertEquals(86_400_000L, zone.action!!.intervalMs)
            assertEquals(0f, zone.action!!.walkSpeedKmh)
            ui.onNodeWithText("Edit zone").performScrollTo().performClick()
            click("Next · Automation")
            ui.onNodeWithText("Scatter").assertIsSelected()
            ui.onNodeWithText("24 h").performScrollTo().assertIsDisplayed()
            click("Back")
            click("Cancel")
        } finally {
            runBlocking { prefs.editZones { prior } }
            ui.waitUntil(10_000) { vm.snapshot.value.runState == RunState.STOPPED }
        }
    }

    @Test @android.annotation.SuppressLint("MissingPermission")
    fun androidReceivesHeldWorldSamplesAndPausesWithoutDrifting() {
        val vm = model()
        assumeTrue(app.container.mockEngine.isMockAppSelected())
        val prefs = app.container.preferences
        val saved = runBlocking { prefs.randomSettings.first() }
        val manager = app.getSystemService(LocationManager::class.java)
        fun read(): GeoPoint {
            val l = checkNotNull(manager.getLastKnownLocation(LocationManager.GPS_PROVIDER))
            assertTrue(LocationCompat.isMock(l))
            return GeoPoint(l.latitude, l.longitude)
        }
        try {
            val area = RandomSettings(GeoPoint(90.0, -179.0), WORLD_RADIUS_METERS, 4_000L)
            ui.runOnIdle { vm.updateRandom(area) }
            ui.waitUntil(10_000) { vm.snapshot.value.report.state == FixState.SIMULATED }
            val first = read()
            assertTrue(first.distanceMetersTo(area.origin) > 1.0)
            SystemClock.sleep(1250)
            assertEquals(first, read())
            ui.waitUntil(6_000) { read() != first }
            click("Pause")
            ui.waitUntil(4_000) { vm.snapshot.value.runState == RunState.PAUSED }
            val remaining = vm.snapshot.value.nextRandomSeconds
            assertTrue(remaining != null && remaining in 1..4)
            val held = read()
            SystemClock.sleep(4300)
            assertEquals(held, read())
            assertEquals(remaining, vm.snapshot.value.nextRandomSeconds)
            click("Resume")
            ui.waitUntil(6_000) { read() != held }
            click("Stop")
            ui.waitUntil(5_000) { vm.snapshot.value.runState == RunState.STOPPED }
        } finally {
            if (vm.snapshot.value.runState != RunState.STOPPED) SimulationService.stop(app)
            runBlocking { prefs.saveRandomSettings(saved) }
        }
    }

    /** Use an emulator geo fixture while the platform GPS test provider is released. */
    @Test fun worldwideZoneYieldsToEveryToolAndCanBeExplicitlyRearmed() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("worldGpsScenario") == "true")
        val context = app
        val vm = model()
        val prefs = context.container.preferences
        assumeTrue(context.container.mockEngine.isMockAppSelected() && context.container.deviceGps.isAvailable())
        assertTrue("Enable the test emulator overlay in Android settings", Settings.canDrawOverlays(context))
        val fixed = runBlocking { prefs.fixedSettings.first() }
        val saved = runBlocking { prefs.randomSettings.first() }
        val joystick = runBlocking { prefs.joystickSettings.first() }
        val route = runBlocking { prefs.routeSettings.first() }
        val zones = runBlocking { prefs.triggerZones.first() }
        val center = GeoPoint(37.7749, -122.4194)
        val pin = GeoPoint(51.5, -0.12)
        val zone = TriggerZone("qa-world", "World fallback", center, WORLD_RADIUS_METERS, center,
            action = ZoneAction(wanderMeters = WORLD_RADIUS_METERS, intervalMs = 86_400_000L))
        try {
            runBlocking {
                prefs.saveFixedSettings(FixedSettings(pin))
                prefs.saveRandomSettings(RandomSettings(pin, 40.0, 1_000))
                prefs.saveJoystickSettings(JoystickSettings(pin))
                prefs.saveRouteSettings(RouteSettings(listOf(pin, pin.destination(2000.0, 90f)), drawDirect = true))
                prefs.editZones { listOf(zone) }
            }
            android.util.Log.i("MockingbirdZoneQa", "inside")
            fun active() = ui.waitUntil(25_000) {
                vm.snapshot.value.let { it.activeZoneId == zone.id && it.report.state == FixState.SIMULATED &&
                    it.activeRandom?.intervalMs == 86_400_000L }
            }
            active()
            val first = vm.snapshot.value.current
            SystemClock.sleep(1300)
            assertEquals(first, vm.snapshot.value.current)
            for (tool in listOf(SimulationMode.RANDOM, SimulationMode.ROUTE, SimulationMode.JOYSTICK, SimulationMode.FIXED)) {
                click(tool.label())
                ui.onNodeWithText("Start").assertIsEnabled().performClick()
                ui.onNodeWithText("Override zone with ${tool.label()}?").assertIsDisplayed()
                click("Start ${tool.label()}")
                ui.waitUntil(15_000) { vm.snapshot.value.let { it.runningTool(tool) &&
                    it.report.state == FixState.SIMULATED && it.bypassedZoneIds == setOf(zone.id) } }
                if (tool == SimulationMode.RANDOM) {
                    assertEquals(40.0, vm.snapshot.value.activeRandom!!.radiusMeters, 0.0)
                    assertTrue(pin.distanceMetersTo(vm.snapshot.value.current!!) <= 40.0)
                }
                click("Stop")
                ui.waitUntil(10_000) { vm.snapshot.value.let { it.mode == SimulationMode.WATCH &&
                    it.report.state == FixState.REAL && it.bypassedZoneIds == setOf(zone.id) } }
                click("Zones")
                scroll("Resume zones")
                active()
            }
            click("Stop action")
            ui.waitUntil(10_000) { vm.snapshot.value.mode == SimulationMode.WATCH }
        } finally {
            runBlocking {
                prefs.editZones { zones }
                prefs.saveFixedSettings(fixed)
                prefs.saveRandomSettings(saved)
                prefs.saveJoystickSettings(joystick)
                prefs.saveRouteSettings(route)
            }
            if (vm.snapshot.value.manualToolActive) SimulationService.stop(context)
            ui.waitUntil(10_000) { vm.snapshot.value.runState == RunState.STOPPED }
        }
    }

    @Test fun manualToolSwitchesDoNotRequireStoppingTheLastTool() {
        val vm = model()
        assumeTrue(app.container.mockEngine.isMockAppSelected())
        val prefs = app.container.preferences
        val saved = runBlocking { prefs.randomSettings.first() }
        val pin = runBlocking { prefs.fixedSettings.first() }
        val origin = GeoPoint(42.0, -80.0)
        try {
            runBlocking { prefs.saveFixedSettings(FixedSettings(origin)) }
            ui.runOnIdle { vm.updateRandom(RandomSettings(origin, WORLD_RADIUS_METERS, 86_400_000L)) }
            ui.waitUntil(10_000) { vm.snapshot.value.report.state == FixState.SIMULATED }
            click("Fixed")
            click("Start")
            ui.waitUntil(10_000) { vm.snapshot.value.runningTool(SimulationMode.FIXED) &&
                vm.snapshot.value.report.state == FixState.SIMULATED }
            click("Joystick")
            if (!Settings.canDrawOverlays(app)) {
                ui.onNodeWithText("Start").assertIsNotEnabled()
                ui.onNodeWithText("Allow the joystick to appear over other apps").assertExists()
            } else {
                click("Start")
                ui.waitUntil(10_000) { vm.snapshot.value.runningTool(SimulationMode.JOYSTICK) }
            }
            click("Random")
            click("Start")
            ui.waitUntil(10_000) { vm.snapshot.value.runningTool(SimulationMode.RANDOM) &&
                vm.snapshot.value.report.state == FixState.SIMULATED }
            click("Stop")
            ui.waitUntil(5_000) { vm.snapshot.value.runState == RunState.STOPPED }
        } finally {
            if (vm.snapshot.value.runState != RunState.STOPPED) SimulationService.stop(app)
            runBlocking { prefs.saveFixedSettings(pin); prefs.saveRandomSettings(saved) }
        }
    }
}
