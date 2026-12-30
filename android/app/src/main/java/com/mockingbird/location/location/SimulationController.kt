package com.mockingbird.location.location

import android.os.SystemClock
import com.mockingbird.location.data.*
import com.mockingbird.location.routing.RouteMotion
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** All commands and ticks are serialized on the main dispatcher. Each run owns its settings. */
class SimulationController(
    private val deviceGps: DeviceGps,
    private val mockEngine: MockLocationEngine,
    private val preferences: PreferencesRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val state = MutableStateFlow(SimulationSnapshot())
    val snapshot = state.asStateFlow()
    private var loop: Job? = null
    // The last real point is held only in memory. Never re-label a simulated point as real.
    private var lastReal = LocationReport()
    private var foreground = false
    private var locating: Job? = null

    fun visible(visible: Boolean) {
        foreground = visible
        locating?.cancel()
        if (!visible || state.value.runState != RunState.STOPPED) return
        locating = scope.launch {
            val cached = withContext(Dispatchers.IO) { deviceGps.lastKnown() }
                .filterNot { it.mock }.maxByOrNull { it.elapsed }
            if (cached != null) rememberReal(cached)
            // A bounded one-shot refresh only while the activity is visible and idle.
            try {
                withTimeoutOrNull(15000L) {
                    val fix = deviceGps.fixes().first { !it.mock && it.ageMs in 0..10000 }
                    rememberReal(ObservedFix(fix.point, false, fix.elapsed, "gps"))
                }
            } catch (_: SecurityException) {
                // The setup card already explains any missing permission.
            } catch (_: IllegalStateException) {
                // Location may be switched off. Retain the last non-mock fix.
            }
        }
    }

    private fun rememberReal(fix: ObservedFix) {
        if (fix.mock || fix.elapsed < lastReal.elapsedMs) return
        lastReal = LocationReport(FixState.REAL, fix.point, fix.provider, fix.elapsed)
        if (state.value.runState == RunState.STOPPED || state.value.mode == SimulationMode.WATCH) {
            state.value = state.value.copy(report = lastReal)
        }
    }

    private var heading = 0f
    private var throttle = 0f
    private var lastTick = 0L
    private companion object {
        const val CLEANUP = "Re-select Mockingbird and return here to release the previous GPS provider."
    }

    fun refreshMockStatus() {
        val ready = mockEngine.isMockAppSelected()
        if (state.value.runState == RunState.STOPPED && mockEngine.cleanupPending) {
            mockEngine.teardown()
            state.value = state.value.copy(message = if (mockEngine.cleanupPending) CLEANUP else "Stopped")
        }
        state.value = state.value.copy(mockProviderReady = ready)
    }

    fun setJoystickInput(headingDegrees: Float, throttle: Float) {
        heading = headingDegrees
        this.throttle = throttle.coerceIn(0f, 1f)
    }

    fun pause() {
        if (state.value.runState == RunState.RUNNING) {
            state.value = state.value.copy(runState = RunState.PAUSED, message = "Paused", motion = null)
        }
    }

    fun resume() {
        if (state.value.runState == RunState.PAUSED && state.value.message != "Route finished") {
            lastTick = SystemClock.elapsedRealtime()
            state.value = state.value.copy(runState = RunState.RUNNING, message = "Running")
        }
    }

    fun stop(message: String = "Stopped", refresh: Boolean = true) {
        loop?.cancel()
        loop = null
        throttle = 0f
        mockEngine.teardown()
        state.value = SimulationSnapshot(
            report = if (mockEngine.cleanupPending) LocationReport() else lastReal,
            message = if (mockEngine.cleanupPending) CLEANUP else message,
            mockProviderReady = mockEngine.isMockAppSelected(),
        )
        if (refresh && !mockEngine.cleanupPending) visible(foreground)
    }

    fun start(mode: SimulationMode, onFailure: () -> Unit) {
        locating?.cancel()
        stop(refresh = false)
        if (!state.value.mockProviderReady || mode == SimulationMode.IDLE) {
            onFailure()
            return
        }
        state.value = state.value.copy(mode = mode, runState = RunState.RUNNING, message = "Running",
            report = if (mode == SimulationMode.WATCH) lastReal.copy(state = FixState.CONNECTING) else LocationReport())
        loop = scope.launch {
            try {
                when (mode) {
                    SimulationMode.WATCH -> watch()
                    SimulationMode.FIXED -> {
                        val settings = preferences.fixedSettings.first()
                        check(settings.selected) { "Choose a fixed location first." }
                        runTicks(settings.updateIntervalMs) { settings.point.copy(speedMps = 0f) }
                    }
                    SimulationMode.RANDOM -> wander(preferences.randomSettings.first())
                    SimulationMode.JOYSTICK -> {
                        val settings = preferences.joystickSettings.first()
                        check(settings.selected) { "Choose a joystick start first." }
                        var current = settings.start
                        runTicks(settings.updateIntervalMs) { seconds ->
                            val speed = settings.speedKmh / 3.6f * throttle
                            current = current.destination(speed * seconds, heading).copy(speedMps = speed)
                            current
                        }
                    }
                    SimulationMode.ROUTE -> play(preferences.routeSettings.first())
                    SimulationMode.IDLE -> Unit
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                stop("Location access changed. Check permissions.")
                onFailure()
            } catch (error: IllegalStateException) {
                stop(error.message ?: "Check device location and try again.")
                onFailure()
            } catch (error: Exception) {
                android.util.Log.e("Simulation", "Location update failed", error)
                stop("Could not update GPS. Check location access and mock app selection.")
                onFailure()
            }
        }
    }

    private suspend fun runTicks(interval: Long, tick: (Double) -> GeoPoint) = coroutineScope {
        val first = SystemClock.elapsedRealtime()
        lastTick = first
        val verifier = FixVerifier(first, interval)
        launch {
            while (isActive) {
                delay(550L)
                val readings = withContext(Dispatchers.IO) { deviceGps.lastKnown() }
                val report = verifier.verify(SystemClock.elapsedRealtime(), readings)
                state.value = state.value.copy(report = report)
            }
        }
        var previous = 0L
        while (isActive) {
            if (!mockEngine.isMockAppSelected()) throw SecurityException("Mock location access revoked")
            val now = SystemClock.elapsedRealtime()
            val running = state.value.runState == RunState.RUNNING
            val point = if (running) tick((now - lastTick) / 1000.0) else state.value.current?.copy(speedMps = 0f)
            lastTick = now
            if (point != null && (running || now - previous >= 1000)) {
                mockEngine.push(point)
                verifier.submitted(now, point)
                previous = now
                state.value = state.value.copy(current = point)
            }
            delay(interval.coerceAtLeast(50L))
        }
    }

    private suspend fun wander(settings: RandomSettings) {
        check(settings.selected) { "Choose a center for the random area first." }
        val motion = RandomMotion(settings)
        state.value = state.value.copy(activeRandom = settings)
        runTicks(motion.intervalMs, motion::advance)
    }

    private suspend fun play(request: RouteSettings) {
        val settings = if (request.loop && !request.canRepeat()) request.copy(loop = false) else request
        state.value = state.value.copy(activeRoute = settings)
        val motion = withContext(Dispatchers.Default) { RouteMotion(settings) }
        runTicks(settings.updateIntervalMs.coerceAtMost(250L)) { seconds ->
            val fix = motion.advance(seconds)
            val progress = TripProgress(motion.fraction, motion.remainingSeconds)
            state.value = if (motion.finished) {
                state.value.copy(runState = RunState.PAUSED, message = "Route finished", motion = null,
                    progress = progress, current = fix)
            } else state.value.copy(motion = motion.status, progress = progress, current = fix)
            fix
        }
    }

    private suspend fun watch() {
        val enabled = preferences.triggerZones.first().filter { it.enabled }
        check(enabled.isNotEmpty()) { "Enable a zone before arming." }
        val routes = preferences.routePresets.first().associateBy { it.id }
        check(enabled.all { zone -> zone.action?.routeId?.let { it in routes } ?: true }) {
            "A zone needs a saved route. Edit that zone or disable it."
        }
        val monitor = ZoneEntry(enabled)
        state.value = state.value.copy(current = null, message = monitor.message)
        // Stop observing device GPS before installing the test provider, including on cancellation.
        coroutineScope {
            val started = SystemClock.elapsedRealtime()
            var lastObserved = started - 1
            val watchdog = launch {
                while (isActive) {
                    delay(1000)
                    if (!mockEngine.isMockAppSelected()) throw SecurityException()
                    if (SystemClock.elapsedRealtime() - lastObserved > 10000) {
                        state.value = state.value.copy(message = "Reconnecting to device GPS",
                            zoneReadings = emptyMap(), report = lastReal.copy(state = FixState.CONNECTING))
                    }
                }
            }
            try {
                deviceGps.fixes().first { fix ->
                    if (!mockEngine.isMockAppSelected()) throw SecurityException()
                    val age = fix.ageMs
                    if (fix.elapsed <= lastObserved || age !in 0L..10000 || fix.mock) return@first false
                    val hit = monitor.accept(fix.point, false, age)
                    if (monitor.readings.isEmpty()) return@first false
                    lastObserved = fix.elapsed
                    rememberReal(ObservedFix(fix.point, false, fix.elapsed, "gps"))
                    state.value = state.value.copy(message = monitor.message, zoneReadings = monitor.readings)
                    hit != null
                }
            } finally {
                watchdog.cancel()
            }
        }
        val zone = checkNotNull(monitor.triggered)
        val action = zone.action ?: ZoneAction()
        val route = action.routeId?.let { routes.getValue(it).settings() }
        val mode = when {
            route != null -> SimulationMode.ROUTE
            action.wanderMeters > 0 -> SimulationMode.RANDOM
            else -> SimulationMode.FIXED
        }
        state.value = state.value.copy(mode = mode, activatedZone = zone.name, zoneReadings = emptyMap(),
            message = "Running", report = LocationReport())
        if (route != null) {
            play(route.copy(speedKmh = action.speedKmh, loop = action.repeat))
        } else if (action.wanderMeters > 0) {
            wander(RandomSettings(zone.target, action.wanderMeters, action.intervalMs, walkSpeedKmh = action.walkSpeedKmh))
        } else {
            runTicks(action.intervalMs) { zone.target.copy(speedMps = 0f) }
        }
    }
}
