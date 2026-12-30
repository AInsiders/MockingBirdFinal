package com.mockingbird.location.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.mockingbird.location.MainActivity
import com.mockingbird.location.MockingbirdApp
import com.mockingbird.location.R
import com.mockingbird.location.data.FixState
import com.mockingbird.location.data.RunState
import com.mockingbird.location.data.SimulationMode
import com.mockingbird.location.data.SimulationSnapshot
import com.mockingbird.location.data.label
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class SimulationService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val simulation get() = (application as MockingbirdApp).container.simulation
    private var statusJob: Job? = null
    private var foreground = false
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                val mode = simulation.snapshot.value.mode
                if (mode != SimulationMode.WATCH && mode != SimulationMode.IDLE) simulation.finish()
                return continueIfRunning()
            }
            ACTION_STOP_WATCHING -> {
                val current = simulation.snapshot.value
                if (current.mode == SimulationMode.WATCH || current.activatedZone != null) simulation.stop()
                return continueIfRunning()
            }
            ACTION_PAUSE -> {
                simulation.pause()
                return continueIfRunning()
            }
            ACTION_RESUME -> {
                simulation.resume()
                return continueIfRunning()
            }
        }

        val watching = intent == null || intent.action == ACTION_WATCH
        val mode = if (watching) SimulationMode.WATCH else
            SimulationMode.entries.firstOrNull { it.name == intent?.getStringExtra(EXTRA_MODE) }
        if (mode == null || mode == SimulationMode.IDLE) return continueIfRunning()

        try {
            if (!foreground) {
                startAsForeground(mode)
                foreground = true
            }
        } catch (_: SecurityException) {
            simulation.stop("Allow location access in app settings and turn on location.")
            JoystickOverlayService.stop(this)
            return continueIfRunning()
        } catch (_: IllegalStateException) {
            simulation.stop("Open Mockingbird to resume zone monitoring.")
            JoystickOverlayService.stop(this)
            return continueIfRunning()
        }

        if (watching) {
            // Sticky service restarts restore the zone watcher, never a previous manual session.
            serviceScope.launch {
                simulation.watchZonesIfIdle()
                if (simulation.snapshot.value.runState != RunState.STOPPED) observeSession()
                else if (startId == latestStartId) closeService()
            }
        } else {
            if (!simulation.startManual(mode, intent?.getStringExtra(EXTRA_OVERRIDE_ZONES))) {
                if (mode == SimulationMode.JOYSTICK) JoystickOverlayService.stop(this)
                Toast.makeText(this, "Check mock location setup and confirm any zone override.", Toast.LENGTH_SHORT).show()
            }
            if (simulation.snapshot.value.runState != RunState.STOPPED) observeSession()
            else return continueIfRunning()
        }
        return START_STICKY
    }

    private fun continueIfRunning(): Int {
        if (simulation.snapshot.value.runState != RunState.STOPPED) return START_STICKY
        closeService()
        return START_NOT_STICKY
    }

    private fun closeService() {
        foreground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(latestStartId)
    }

    private fun observeSession() {
        if (statusJob != null) return
        statusJob = serviceScope.launch {
            var previous = simulation.snapshot.value.ownsJoystick
            simulation.snapshot
                .map { SessionStatus(it.mode, it.runState, it.report.state, it.activatedZone,
                    it.hasEnabledZones, it.ownsJoystick, it.checkingGps, it.bypassedZoneIds.isNotEmpty(), it.waitingForZoneGps) }
                .distinctUntilChanged()
                .collect { status ->
                    if (previous && !status.ownsJoystick) {
                        JoystickOverlayService.stop(this@SimulationService)
                    }
                    previous = status.ownsJoystick
                    if (status.run == RunState.STOPPED) {
                        closeService()
                    } else {
                        val manager = getSystemService(NotificationManager::class.java)
                        if (manager.areNotificationsEnabled()) {
                            try { manager.notify(NOTIFICATION_ID, notification(status)) }
                            catch (_: SecurityException) { /* Notification access was revoked. */ }
                        }
                    }
                }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        if (simulation.snapshot.value.runState != RunState.STOPPED) simulation.stop()
        JoystickOverlayService.stop(this)
        super.onDestroy()
    }

    private val SimulationSnapshot.ownsJoystick get() =
        mode == SimulationMode.JOYSTICK || interruptedTool == SimulationMode.JOYSTICK

    private data class SessionStatus(
        val mode: SimulationMode, val run: RunState, val fix: FixState, val zone: String?, val hasZones: Boolean,
        val ownsJoystick: Boolean = false, val checking: Boolean = false, val bypass: Boolean = false,
        val waitingForDevice: Boolean = false
    )

    private fun notification(status: SessionStatus): Notification {
        val (mode, run, fix, zone, hasZones) = status
        val watching = mode == SimulationMode.WATCH
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, if (watching) 11 else 1,
            Intent(this, SimulationService::class.java).setAction(if (watching) ACTION_STOP_WATCHING else ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = when {
            watching -> "Watching zones"
            zone != null -> "Zone · $zone"
            else -> mode.label()
        }
        val detail = when {
            fix == FixState.EXPOSED -> "Real location visible during simulation"
            status.checking -> "Checking zones · Real GPS may be visible"
            status.waitingForDevice -> fix.label + " · Waiting for real zone fix"
            status.bypass && zone == null -> fix.label + " · Current visit skipped"
            watching -> if (fix == FixState.CONNECTING) "Waiting for device GPS" else "Watching device GPS for entry"
            run == RunState.PAUSED -> "Paused · " + fix.label
            hasZones && zone == null -> fix.label + " · Watching zones"
            else -> fix.label
        }
        return NotificationCompat.Builder(this, MockingbirdApp.CHANNEL_SIMULATION)
            .setContentTitle("Mockingbird · $title")
            .setContentText(detail)
            .setColor(fix.color)
            .setOnlyAlertOnce(true)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentIntent(open)
            .addAction(0, if (watching) "Stop watching" else "Stop", stop)
            .setOngoing(true)
            .build()
    }

    private fun startAsForeground(mode: SimulationMode) {
        val initial = notification(SessionStatus(mode, RunState.RUNNING, FixState.CONNECTING, null, false))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIFICATION_ID, initial)
        }
    }

    companion object {
        private const val ACTION_START = "com.mockingbird.location.action.START"
        private const val ACTION_WATCH = "com.mockingbird.location.action.WATCH"
        private const val ACTION_STOP = "com.mockingbird.location.action.STOP"
        private const val ACTION_STOP_WATCHING = "com.mockingbird.location.action.STOP_WATCHING"
        private const val ACTION_PAUSE = "com.mockingbird.location.action.PAUSE"
        private const val ACTION_RESUME = "com.mockingbird.location.action.RESUME"
        private const val EXTRA_MODE = "mode"
        internal const val EXTRA_OVERRIDE_ZONES = "overrideZones"
        private const val NOTIFICATION_ID = 42

        fun watchZones(context: Context) {
            context.startForegroundService(Intent(context, SimulationService::class.java).setAction(ACTION_WATCH))
        }

        fun start(context: Context, mode: SimulationMode, overrideZoneId: String?) {
            context.startForegroundService(
                Intent(context, SimulationService::class.java).setAction(ACTION_START)
                    .putExtra(EXTRA_MODE, mode.name)
                    .putExtra(EXTRA_OVERRIDE_ZONES, overrideZoneId)
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SimulationService::class.java).setAction(ACTION_STOP))
        }

        fun pause(context: Context) {
            context.startService(Intent(context, SimulationService::class.java).setAction(ACTION_PAUSE))
        }

        fun resume(context: Context) {
            context.startService(Intent(context, SimulationService::class.java).setAction(ACTION_RESUME))
        }
    }
}

