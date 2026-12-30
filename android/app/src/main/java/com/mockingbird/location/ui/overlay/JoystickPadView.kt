package com.mockingbird.location.ui.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import com.mockingbird.location.data.FixState

/** The draggable strip and pad remain readable above other apps. */
class JoystickPadView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        strokeCap = Paint.Cap.ROUND
        textSize = 11.5f * density
        isFakeBoldText = true
    }
    private var state = FixState.CONNECTING
    private var paused = false
    private var knobX = 0f
    private var knobY = 0f

    fun setStatus(value: FixState, isPaused: Boolean) {
        state = value
        paused = isPaused
        invalidate()
    }

    fun setKnob(nx: Float, ny: Float) {
        val length = kotlin.math.hypot(nx, ny).coerceAtLeast(1f)
        knobX = nx / length
        knobY = ny / length
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height * CENTER
        val radius = width * RADIUS
        val corner = density * 32f
        paint.style = Paint.Style.FILL
        paint.color = 0xF514211C.toInt()
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), corner, corner, paint)
        paint.color = 0xFF819890.toInt()
        canvas.drawRoundRect(width * 0.38f, height * 0.035f, width * 0.62f, height * 0.052f, density * 2, density * 2, paint)
        paint.color = state.color
        canvas.drawText(if (paused && state == FixState.SIMULATED) "Paused" else state.label, cx, height * 0.153f, paint)
        paint.color = 0xFF253A32.toInt()
        canvas.drawCircle(cx, cy, radius, paint)
        paint.strokeWidth = density
        paint.color = 0xFF527165.toInt()
        canvas.drawLine(cx - radius * .85f, cy, cx + radius * .85f, cy, paint)
        canvas.drawLine(cx, cy - radius * .85f, cx, cy + radius * .85f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density * 2
        paint.color = state.color
        canvas.drawCircle(cx, cy, radius, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(cx + knobX * radius * .65f, cy + knobY * radius * .65f, radius * .30f, paint)
    }

    companion object {
        const val CENTER = 0.57f
        const val RADIUS = 0.365f
    }
}
