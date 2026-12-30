package com.mockingbird.location.service

import android.app.Notification
import android.app.PendingIntent
import android.app.NotificationManager
import com.mockingbird.location.data.RunState
import com.mockingbird.location.data.FixState
import com.mockingbird.location.data.label
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.mockingbird.location.MainActivity
import com.mockingbird.location.MockingbirdApp
import com.mockingbird.location.R
import com.mockingbird.location.data.SimulationMode

class SimulationService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var statusJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as MockingbirdApp
        when (intent?.action) {
            ACTION_STOP -> {
                JoystickOverlayService.stop(this)
                app.container.simulation.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> app.container.simulation.pause()
            ACTION_RESUME -> app.container.simulation.resume()
            ACTION_START -> {
                val mode = SimulationMode.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_MODE) }
                if (mode == null || mode == SimulationMode.IDLE) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                try {
                    startAsForeground(mode)
                    statusJob?.cancel()
                    app.container.simulation.start(mode) {
                        JoystickOverlayService.stop(this)
                        stopSelf()
                    }
                    statusJob = serviceScope.launch {
                        app.container.simulation.snapshot.map { Triple(it.mode, it.runState, it.report.state) }
                            .distinctUntilChanged().collect { (active, run, fix) ->
                                if (run != RunState.STOPPED) {
                                    val manager = getSystemService(NotificationManager::class.java)
                                    if (manager.areNotificationsEnabled()) {
                                        try { manager.notify(NOTIFICATION_ID, notification(active, fix, run)) }
                                        catch (_: SecurityException) { /* Notification access was revoked. */ }
                                    }
                                }
                            }
                    }
                } catch (error: SecurityException) {
                    app.container.simulation.stop("Allow location access in app settings and turn on location.")
                    JoystickOverlayService.stop(this)
                    stopSelf(startId)
                }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        val simulation = (application as MockingbirdApp).container.simulation
        if (simulation.snapshot.value.mode != SimulationMode.IDLE) simulation.stop()
        JoystickOverlayService.stop(this)
        super.onDestroy()
    }

    private fun notification(mode: SimulationMode, fix: FixState, run: RunState): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, SimulationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (mode == SimulationMode.WATCH) "Zones armed" else mode.label()
        val detail = when {
            fix == FixState.EXPOSED -> "Real location visible during simulation"
            mode == SimulationMode.WATCH -> "Watching device GPS for entry"
            run == RunState.PAUSED -> "Paused · ${fix.label}"
            else -> fix.label
        }
        return NotificationCompat.Builder(this, MockingbirdApp.CHANNEL_SIMULATION)
            .setContentTitle("Mockingbird · $title")
            .setContentText(detail)
            .setColor(fix.color)
            .setOnlyAlertOnce(true)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .build()
    }

    private fun startAsForeground(mode: SimulationMode) {
        val notification = notification(mode, FixState.CONNECTING, RunState.RUNNING)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_START = "com.mockingbird.location.action.START"
        const val ACTION_STOP = "com.mockingbird.location.action.STOP"
        const val ACTION_PAUSE = "com.mockingbird.location.action.PAUSE"
        const val ACTION_RESUME = "com.mockingbird.location.action.RESUME"
        const val EXTRA_MODE = "mode"
        private const val NOTIFICATION_ID = 42

        fun start(context: Context, mode: SimulationMode) {
            val intent = Intent(context, SimulationService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_MODE, mode.name)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, SimulationService::class.java).setAction(ACTION_STOP)
            )
        }

        fun pause(context: Context) {
            context.startService(
                Intent(context, SimulationService::class.java).setAction(ACTION_PAUSE)
            )
        }

        fun resume(context: Context) {
            context.startService(
                Intent(context, SimulationService::class.java).setAction(ACTION_RESUME)
            )
        }
    }
}
