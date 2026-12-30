package com.mockingbird.location.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.mockingbird.location.MainActivity
import com.mockingbird.location.MockingbirdApp
import com.mockingbird.location.R
import com.mockingbird.location.data.SimulationMode
import com.mockingbird.location.ui.overlay.JoystickPadView
import com.mockingbird.location.data.RunState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

class JoystickOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var overlayRoot: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                removeOverlay()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> {
                try {
                    startAsForeground()
                    check(android.provider.Settings.canDrawOverlays(this))
                    showOverlay()
                    SimulationService.start(this, SimulationMode.JOYSTICK,
                        intent?.getStringExtra(SimulationService.EXTRA_OVERRIDE_ZONES))
                } catch (_: RuntimeException) {
                    android.widget.Toast.makeText(this, "Allow the joystick overlay in Settings.",
                        android.widget.Toast.LENGTH_SHORT).show()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 2,
            Intent(this, JoystickOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, MockingbirdApp.CHANNEL_OVERLAY)
            .setContentTitle(getString(R.string.notification_overlay))
            .setContentText("Drag the pad to steer mock location")
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentIntent(open)
            .addAction(0, "Close", stop)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun showOverlay() {
        if (overlayRoot != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val size = (160 * density).toInt()

        val pad = JoystickPadView(this).apply {
            layoutParams = FrameLayout.LayoutParams(size, size)
        }
        val root = object : FrameLayout(this) {
            private var lastX = 0f
            private var lastY = 0f
            private var draggingWindow = false

            override fun onTouchEvent(event: MotionEvent): Boolean {
                return when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        lastX = event.rawX
                        lastY = event.rawY
                        // If near top edge, move window; else joystick
                        draggingWindow = event.y < size * 0.18f
                        if (!draggingWindow) handleJoystick(event, size.toFloat())
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (draggingWindow) {
                            val lp = layoutParams as WindowManager.LayoutParams
                            lp.x += (event.rawX - lastX).toInt()
                            lp.y += (event.rawY - lastY).toInt()
                            lastX = event.rawX
                            lastY = event.rawY
                            val screen = resources.displayMetrics
                            lp.x = lp.x.coerceIn(0, (screen.widthPixels - size).coerceAtLeast(0))
                            val range = ((screen.heightPixels - size) / 2).coerceAtLeast(0)
                            lp.y = lp.y.coerceIn(-range, range)
                            if (isAttachedToWindow) windowManager?.updateViewLayout(this, lp)
                        } else {
                            handleJoystick(event, size.toFloat())
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (!draggingWindow) {
                            handleJoystick(event, size.toFloat())
                        }
                        if (!draggingWindow && event.actionMasked == MotionEvent.ACTION_UP) performClick()
                        draggingWindow = false
                        true
                    }
                    else -> false
                }
            }


            override fun performClick(): Boolean {
                super.performClick()
                (application as MockingbirdApp).container.simulation.setJoystickInput(0f, 0f)
                pad.setKnob(0f, 0f)
                return true
            }
        }.apply {
            contentDescription = "Steering pad. Tap to stop moving."
            isClickable = true
            addView(pad)
        }
        overlayRoot = root

        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val params = WindowManager.LayoutParams(
            size,
            size,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            x = (24 * density).toInt()
            y = 0
        }
        windowManager?.addView(root, params)
        serviceScope.launch {
            (application as MockingbirdApp).container.simulation.snapshot
                .map { Triple(it.mode, it.report.state, it.runState) }.distinctUntilChanged().collect { (mode, fix, run) ->
                    root.visibility = if (mode == SimulationMode.JOYSTICK) View.VISIBLE else View.GONE
                    if (mode == SimulationMode.JOYSTICK) {
                        pad.setStatus(fix, run == RunState.PAUSED)
                        root.contentDescription = "Joystick. ${fix.label}. Release to stop moving."
                    }
                }
        }

    }

    private fun handleJoystick(event: MotionEvent, size: Float) {
        val cx = size / 2f
        val cy = size * JoystickPadView.CENTER
        val dx = event.x - cx
        val dy = event.y - cy
        val maxR = size * JoystickPadView.RADIUS
        val dist = min(hypot(dx, dy), maxR)
        val throttle = if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            0f
        } else {
            (dist / maxR).coerceIn(0f, 1f)
        }
        // Screen y grows downward; invert for heading math
        val heading = Math.toDegrees(atan2(dx.toDouble(), (-dy).toDouble())).toFloat()
            .let { if (it < 0) it + 360f else it }
        val app = application as MockingbirdApp
        app.container.simulation.setJoystickInput(heading, throttle)
        (overlayRoot as? FrameLayout)?.let { root ->
            (root.getChildAt(0) as? JoystickPadView)?.setKnob(
                if (throttle == 0f) 0f else dx / maxR,
                if (throttle == 0f) 0f else dy / maxR
            )
        }
    }

    private fun removeOverlay() {
        overlayRoot?.takeIf { it.isAttachedToWindow }?.let { windowManager?.removeView(it) }
        overlayRoot = null
    }

    override fun onDestroy() {
        serviceScope.cancel()
        val simulation = (application as MockingbirdApp).container.simulation
        simulation.joystickClosed()
        removeOverlay()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.mockingbird.location.action.OVERLAY_STOP"
        private const val NOTIFICATION_ID = 43

        fun start(context: Context, overrideZoneId: String?) {
            context.startForegroundService(Intent(context, JoystickOverlayService::class.java)
                .putExtra(SimulationService.EXTRA_OVERRIDE_ZONES, overrideZoneId))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, JoystickOverlayService::class.java))
        }
    }
}
