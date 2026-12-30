package com.mockingbird.location.location

import android.os.SystemClock
import com.mockingbird.location.data.*
import com.mockingbird.location.routing.RouteMotion
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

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

    private data class ZonePlan(val zone: TriggerZone, val trip: RoutePreset?)
    private val zonePlans = combine(preferences.triggerZones, preferences.routePresets) { zones, routes ->
        val trips = routes.filter { it.points.size >= 2 }.associateBy { it.id }
        zones.filter { it.enabled }.mapNotNull { zone ->
            val tripId = zone.action?.routeId
            val trip = trips[tripId]
            if (tripId == null || trip != null) ZonePlan(zone, trip) else null
        }
    }.stateIn(scope, SharingStarted.Eagerly, null)
    val zonesAvailable = zonePlans.map { !it.isNullOrEmpty() }.distinctUntilChanged()
    private val zoneEntry = ZoneEntry(emptyList())
    private var loadedVisits = false
    private var monitor: Job? = null
    private var lastObserved = 0L
    private var lastPrecise = 0L
    private var lastAttempt = 0L
    private var checkingSince: Long? = null

    // A suspended run retains its exact route progress, scatter clock, walk leg and
    // pause state. Draft edits in the other tabs cannot change these captured values.
    private class Session(val mode: SimulationMode, val zone: ZonePlan? = null) {
        var playback: PlaybackLoop? = null
        var held: SimulationSnapshot? = null
    }
    private class PlaybackLoop(
        val refresh: () -> Long,
        val done: () -> Boolean = { false },
        val advance: (Long) -> GeoPoint
    )
    private var active: Session? = null
    private var interrupted: Session? = null

    init {
        scope.launch {
            zonePlans.filterNotNull().collect { plans ->
                val zones = plans.map { it.zone }
                if (!loadedVisits) {
                    zoneEntry.restoreVisits(zones, preferences.skippedVisits)
                    loadedVisits = true
                } else zoneEntry.updateZones(zones)
                publishVisits()
                val current = active?.zone
                if (plans.isEmpty()) {
                    stopMonitoring()
                    if (current != null) restoreTool() else if (state.value.mode == SimulationMode.WATCH) stop()
                } else {
                    if (current != null && current !in plans) {
                        val replacement = plans.firstOrNull { it.zone == zoneEntry.triggered }
                        if (replacement != null) activate(replacement) else restoreTool()
                    }
                    ensureMonitoring()
                }
            }
        }
        scope.launch {
            preferences.zoneGpsChecks.collect { if (!it) endGpsCheck() }
        }
    }

    private fun publishVisits() {
        val skipped = zoneEntry.bypassed
        preferences.skippedVisits = skipped
        state.value = state.value.copy(
            hasEnabledZones = !zonePlans.value.isNullOrEmpty(),
            zoneReadings = if (active != null) zoneEntry.readings else emptyMap(),
            bypassedZoneIds = skipped
        )
    }

    val activeZoneId get() = active?.zone?.zone?.id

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
        const val GPS_CHECK_PERIOD = 30_000L
        const val GPS_CHECK_TIMEOUT = 6_000L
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
        if (state.value.runState == RunState.RUNNING && state.value.mode != SimulationMode.WATCH) {
            state.value = state.value.copy(runState = RunState.PAUSED, message = "Paused", motion = null)
        }
    }

    fun resume() {
        if (state.value.runState == RunState.PAUSED && state.value.message != "Route finished") {
            lastTick = SystemClock.elapsedRealtime()
            state.value = state.value.copy(runState = RunState.RUNNING, message = "Running")
            refreshSignal.value++
        }
    }

    fun stop(message: String = "Stopped", refresh: Boolean = true) {
        loop?.cancel()
        loop = null
        stopMonitoring()
        active = null
        interrupted = null
        throttle = 0f
        mockEngine.teardown()
        state.value = SimulationSnapshot(
            report = if (mockEngine.cleanupPending) LocationReport() else lastReal,
            message = if (mockEngine.cleanupPending) CLEANUP else message,
            mockProviderReady = mockEngine.isMockAppSelected(),
            hasEnabledZones = !zonePlans.value.isNullOrEmpty(),
            bypassedZoneIds = zoneEntry.bypassed
        )
        if (refresh && !mockEngine.cleanupPending) visible(foreground)
    }

    suspend fun watchZonesIfIdle() {
        val plans = zonePlans.filterNotNull().first()
        if (state.value.mode == SimulationMode.IDLE && plans.isNotEmpty() && deviceGps.hasPreciseAccess() &&
            mockEngine.isMockAppSelected()
        ) startSession(Session(SimulationMode.WATCH))
        else ensureMonitoring()
    }

    fun resumeZones() {
        if (zonePlans.value.isNullOrEmpty() || !mockEngine.isMockAppSelected() || !deviceGps.hasPreciseAccess()) return
        zoneEntry.resumeZones()
        interrupted = null
        publishVisits()
        if (active != null) startSession(Session(SimulationMode.WATCH))
    }

    fun startManual(mode: SimulationMode, overrideZoneId: String?): Boolean {
        if (mode == SimulationMode.IDLE || mode == SimulationMode.WATCH || !mockEngine.isMockAppSelected()) return false
        // Consent for one visit never applies to a different zone that entered while the
        // dialog or joystick permission screen was open.
        if (activeZoneId != null && activeZoneId != overrideZoneId) return false
        if (activeZoneId != null) {
            zoneEntry.bypassVisit()
            publishVisits()
        }
        interrupted = null
        startSession(Session(mode))
        return true
    }

    fun joystickClosed() {
        setJoystickInput(0f, 0f)
        if (interrupted?.mode == SimulationMode.JOYSTICK) {
            interrupted = null
            state.value = state.value.copy(interruptedTool = null)
        } else if (active?.mode == SimulationMode.JOYSTICK) finish()
    }

    /** Stop is explicit. Never restart a manual tool after the user pressed Stop. */
    fun finish() {
        if (activeZoneId != null) {
            zoneEntry.bypassVisit()
            publishVisits()
        }
        interrupted = null
        restoreTool()
    }

    private fun restoreTool() {
        val saved = interrupted
        interrupted = null
        when {
            saved != null && mockEngine.isMockAppSelected() -> startSession(saved)
            !zonePlans.value.isNullOrEmpty() && mockEngine.isMockAppSelected() && deviceGps.hasPreciseAccess() ->
                startSession(Session(SimulationMode.WATCH))
            else -> stop()
        }
    }

    private fun activate(plan: ZonePlan) {
        if (active?.zone == plan) return
        if (state.value.manualToolActive) {
            interrupted = active?.also { it.held = state.value }
        }
        val mode = when {
            plan.trip != null -> SimulationMode.ROUTE
            (plan.zone.action?.wanderMeters ?: 0.0) > 0 -> SimulationMode.RANDOM
            else -> SimulationMode.FIXED
        }
        startSession(Session(mode, plan))
    }

    private fun startSession(session: Session) {
        val previous = loop
        previous?.cancel()
        loop = null
        locating?.cancel()
        val watching = session.mode == SimulationMode.WATCH
        // Direct simulation-to-simulation handoffs keep the same test provider installed.
        if (watching) {
            mockEngine.teardown()
            if (mockEngine.cleanupPending) {
                stop(CLEANUP)
                return
            }
        }
        throttle = 0f
        active = session
        val now = SystemClock.elapsedRealtime()
        checkingSince = null
        lastAttempt = now
        val held = session.held
        session.held = null
        state.value = (held ?: SimulationSnapshot(
            mode = session.mode,
            runState = RunState.RUNNING,
            message = if (watching) zoneEntry.message else "Running",
            activatedZone = session.zone?.zone?.name,
            activeZoneId = session.zone?.zone?.id
        )).copy(
            mockProviderReady = true,
            hasEnabledZones = !zonePlans.value.isNullOrEmpty(),
            bypassedZoneIds = zoneEntry.bypassed,
            interruptedTool = interrupted?.mode,
            zoneReadings = zoneEntry.readings,
            checkingGps = false,
            waitingForZoneGps = false,
            report = if (watching) lastReal.copy(state = FixState.CONNECTING) else LocationReport()
        )
        ensureMonitoring()
        if (watching) return
        loop = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            try {
                val playback = session.playback ?: prepare(session).also { session.playback = it }
                ensureActive()
                runTicks(playback)
                ensureActive()
                if (session.zone != null) {
                    zoneEntry.bypassVisit()
                    publishVisits()
                }
                restoreTool()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                stop("Location access changed. Check permissions.")
            } catch (error: Exception) {
                android.util.Log.w("Simulation", "Location session ended", error)
                if (session.zone != null) {
                    zoneEntry.bypassVisit()
                    publishVisits()
                    restoreTool()
                } else if (!zonePlans.value.isNullOrEmpty()) finish()
                else stop(error.message ?: "Could not update GPS. Check location access and mock app selection.")
            }
        }
        loop?.start()
    }

    private suspend fun prepare(session: Session): PlaybackLoop {
        val zone = session.zone?.zone
        val action = zone?.action ?: ZoneAction()
        return when (session.mode) {
            SimulationMode.FIXED -> {
                val settings = if (zone == null) preferences.fixedSettings.first()
                    else FixedSettings(zone.target, action.intervalMs)
                check(settings.selected) { "Choose a fixed location first." }
                PlaybackLoop({ settings.updateIntervalMs.coerceIn(200, 10_000) }) {
                    settings.point.copy(speedMps = 0f)
                }
            }
            SimulationMode.JOYSTICK -> {
                val settings = preferences.joystickSettings.first()
                check(settings.selected) { "Choose a joystick start first." }
                var current = settings.start
                PlaybackLoop({ settings.updateIntervalMs }) { ms ->
                    val speed = settings.speedKmh / 3.6f * throttle
                    current = current.destination(speed * ms / 1000.0, heading).copy(speedMps = speed)
                    current
                }
            }
            SimulationMode.RANDOM -> {
                val settings = if (zone == null) preferences.randomSettings.first()
                    else RandomSettings(zone.target, action.wanderMeters, action.intervalMs, walkSpeedKmh = action.walkSpeedKmh)
                check(settings.selected) { "Choose a center for the random area first." }
                val motion = RandomMotion(settings)
                state.value = state.value.copy(activeRandom = settings)
                PlaybackLoop({ motion.refreshMs }) { delta ->
                    val point = motion.advanceMillis(delta)
                    if (!settings.walking) state.value = state.value.copy(nextRandomSeconds = motion.remainingSeconds)
                    point
                }
            }
            SimulationMode.ROUTE -> {
                val request = session.zone?.trip?.settings()?.copy(speedKmh = action.speedKmh, loop = action.repeat)
                    ?: preferences.routeSettings.first()
                val settings = if (request.loop && !request.canRepeat()) request.copy(loop = false) else request
                val motion = withContext(Dispatchers.Default) { RouteMotion(settings) }
                state.value = state.value.copy(activeRoute = settings)
                PlaybackLoop({ settings.updateIntervalMs.coerceAtMost(250L) },
                    done = { motion.finished && (zone != null || !zonePlans.value.isNullOrEmpty()) }
                ) { ms ->
                    val fix = motion.advance(ms / 1000.0)
                    val progress = TripProgress(motion.fraction, motion.remainingSeconds)
                    state.value = if (motion.finished) {
                        state.value.copy(runState = RunState.PAUSED, message = "Route finished", motion = null,
                            progress = progress, current = fix)
                    } else state.value.copy(motion = motion.status, progress = progress, current = fix)
                    fix
                }
            }
            SimulationMode.IDLE, SimulationMode.WATCH -> error("No simulation to prepare")
        }
    }

    private val refreshSignal = MutableStateFlow(0L)

    private suspend fun runTicks(playback: PlaybackLoop) = coroutineScope {
        val first = SystemClock.elapsedRealtime()
        lastTick = first
        val verifier = FixVerifier(first, playback.refresh().coerceAtLeast(1_000L))
        val verification = launch {
            while (isActive) {
                delay(550L)
                val readings = withContext(Dispatchers.IO) { deviceGps.lastKnown() }
                val report = verifier.verify(SystemClock.elapsedRealtime(), readings)
                if (checkingSince == null || report.state == FixState.EXPOSED) {
                    state.value = state.value.copy(report = report)
                }
            }
        }
        try {
            var previous = 0L
            while (isActive) {
                if (!mockEngine.isMockAppSelected()) throw SecurityException("Mock location access revoked")
                val now = SystemClock.elapsedRealtime()
                val running = state.value.runState == RunState.RUNNING
                val point = if (running) playback.advance((now - lastTick).coerceAtLeast(0))
                    else state.value.current?.copy(speedMps = 0f)
                lastTick = now
                if (point != null && checkingSince == null && (running || now - previous >= 1_000 || !mockEngine.cleanupPending)) {
                    mockEngine.push(point)
                    verifier.submitted(now, point)
                    previous = now
                    state.value = state.value.copy(current = point)
                }
                val signal = refreshSignal.value
                val delayMs = if (running) playback.refresh().coerceIn(1, 10_000) else 1_000L
                withTimeoutOrNull(delayMs) { refreshSignal.first { it != signal } }
                if (playback.done()) break
            }
        } finally {
            verification.cancel()
        }
    }

    private fun stopMonitoring() {
        monitor?.cancel()
        monitor = null
        endGpsCheck()
        state.value = state.value.copy(zoneReadings = emptyMap(), waitingForZoneGps = false)
    }

    /** The watcher belongs to the foreground service, independent of the selected tool. */
    private fun ensureMonitoring() {
        if (active == null || monitor != null || zonePlans.value.isNullOrEmpty() || !deviceGps.hasPreciseAccess()) return
        lastObserved = SystemClock.elapsedRealtime() - 1
        lastPrecise = lastObserved
        monitor = scope.launch(start = CoroutineStart.LAZY) {
            try {
                coroutineScope {
                    launch {
                        while (isActive) {
                            delay(1_000)
                            if (!mockEngine.isMockAppSelected() || !deviceGps.hasPreciseAccess()) throw SecurityException()
                            checkSignal(SystemClock.elapsedRealtime())
                        }
                    }
                    deviceGps.fixes(waitForProvider = true, includePassive = true).collect(::observeDevice)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                stop("Location access changed. Check permissions.")
            } catch (error: Exception) {
                android.util.Log.w("Simulation", "Zone monitoring ended", error)
                stop("Could not monitor zones. Check device location.")
            }
        }
        monitor?.start()
    }

    private fun observeDevice(fix: DeviceGps.Fix) {
        val age = fix.ageMs
        if (fix.mock || fix.elapsed <= lastObserved || age !in 0L..10_000 ||
            fix.point.latitude !in -90.0..90.0 || fix.point.longitude !in -180.0..180.0 ||
            !fix.point.accuracy.isFinite() || fix.point.accuracy <= 0f) return
        if (!mockEngine.isMockAppSelected()) throw SecurityException()
        lastObserved = fix.elapsed
        rememberReal(ObservedFix(fix.point, false, fix.elapsed, fix.source))
        zoneEntry.accept(fix.point, false, age)
        val precise = zoneEntry.readings.values.none { it.position == ZonePosition.LOW_ACCURACY }
        if (precise) lastPrecise = fix.elapsed
        val watching = state.value.mode == SimulationMode.WATCH
        if (watching) {
            state.value = state.value.copy(message = zoneEntry.message)
        } else {
            state.value = state.value.copy(report = lastReal.copy(state = FixState.EXPOSED), waitingForZoneGps = !precise)
        }
        if (precise && fix.elapsed >= (checkingSince ?: Long.MAX_VALUE)) endGpsCheck()
        publishVisits()
        val target = zoneEntry.triggered
        val plan = zonePlans.value.orEmpty().firstOrNull { it.zone == target }
        if (plan != null) activate(plan) else if (active?.zone != null) restoreTool()
    }

    private fun checkSignal(now: Long) {
        if (state.value.mode == SimulationMode.WATCH) {
            if (now - lastObserved > 10_000) {
                state.value = state.value.copy(message = "Reconnecting to device GPS",
                    zoneReadings = emptyMap(), report = lastReal.copy(state = FixState.CONNECTING))
            }
            return
        }
        val since = checkingSince
        if (since != null) {
            if (now - since >= GPS_CHECK_TIMEOUT) endGpsCheck()
            return
        }
        val needsRealFix = zonePlans.value.orEmpty().any {
            it.zone.radiusMeters < WORLD_RADIUS_METERS ||
                (it.zone.id !in zoneEntry.bypassed && zoneEntry.readings[it.zone.id]?.position != ZonePosition.INSIDE)
        }
        val waiting = needsRealFix && now - lastPrecise > 10_000L
        if (state.value.waitingForZoneGps != waiting) state.value = state.value.copy(
            waitingForZoneGps = waiting,
            zoneReadings = if (waiting) emptyMap() else state.value.zoneReadings
        )
        if (!waiting || !preferences.zoneGpsChecks.value || now - lastAttempt < GPS_CHECK_PERIOD ||
            !mockEngine.cleanupPending || !deviceGps.isAvailable()) return
        // Android cannot supply hardware GPS through a replaced GPS provider. Only an
        // explicit device-local opt-in permits short releases when passive fixes run out.
        lastAttempt = now
        checkingSince = now
        state.value = state.value.copy(checkingGps = true, report = LocationReport())
        mockEngine.teardown()
        if (mockEngine.cleanupPending) stop(CLEANUP)
    }

    private fun endGpsCheck() {
        if (checkingSince == null) return
        checkingSince = null
        state.value = state.value.copy(checkingGps = false)
        refreshSignal.value++
    }
}
