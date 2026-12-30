package com.mockingbird.location.ui.map

import android.graphics.Canvas
import android.graphics.DashPathEffect
import com.mockingbird.location.routing.StreetRule.Kind
import android.graphics.Paint
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import android.graphics.RectF
import com.mockingbird.location.routing.StreetMap
import kotlinx.coroutines.*
import org.osmdroid.views.MapView
import kotlin.math.*
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay

/** Render an overscanned viewport on a worker. Panning and GPS ticks only move one cached bitmap. */
internal class StreetLayer(private val density: Float, private val mapView: MapView) : Overlay() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val assets = mapView.context.applicationContext.assets
    private val footprints by lazy {
        try { readFootprints() } catch (error: java.io.IOException) {
            android.util.Log.w("StreetLayer", "Building outlines unavailable", error)
            emptyList()
        }
    }

    private fun readFootprints(): List<IntArray> =
        java.io.DataInputStream(java.util.zip.GZIPInputStream(assets.open("sf-buildings.mbz")).buffered()).use { input ->
            List(input.readInt()) {
                IntArray(4 + input.readUnsignedShort() * 2).also { values ->
                    for (i in values.indices) values[i] = input.readInt()
                }
            }
        }

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private var pending: Window? = null
    private var job: Job? = null
    private var ready: Pair<Window, Bitmap>? = null
    var area: StreetMap? = null
        set(value) {
            if (value !== field) {
                field = value
                job?.cancel()
                pending = null
                ready = null
            }
        }
    fun dispose() {
        scope.cancel()
        ready = null
        area = null
    }
    private data class Window(val west: Double, val top: Double, val east: Double, val bottom: Double,
                              val zoom: Double, val width: Int, val height: Int) {
        fun covers(view: Window) = abs(zoom - view.zoom) < 0.05 && west <= view.west && east >= view.east &&
            top <= view.top && bottom >= view.bottom
        val dx = width / (east - west)
        val dy = height / (bottom - top)
        fun x(lon: Double) = ((lon - west) * dx).toFloat()
        fun y(mercator: Double) = ((mercator - top) * dy).toFloat()
        fun extended(): Window {
            val marginX = (east - west) * 0.18
            val marginY = (bottom - top) * 0.18
            return Window(west - marginX, top - marginY, east + marginX, bottom + marginY, zoom,
                (width * 1.36).roundToInt(), (height * 1.36).roundToInt())
        }
    }
    private fun project(lat: Double) = -ln(tan(PI / 4 + Math.toRadians(lat) / 2))
    private fun latitude(y: Double) = Math.toDegrees(2 * atan(exp(-y)) - PI / 2)

    override fun draw(canvas: Canvas, projection: Projection) {
        val map = area ?: return
        val zoom = projection.zoomLevel
        if (zoom < 11.9 || mapView.width <= 0 || mapView.height <= 0) return
        val b = projection.boundingBox
        if (b.lonEast <= b.lonWest || b.latNorth <= b.latSouth) return
        val view = Window(b.lonWest, project(b.latNorth), b.lonEast, project(b.latSouth), zoom,
            mapView.width, mapView.height)
        val shown = ready
        if (shown != null && abs(shown.first.zoom - zoom) < 0.8) {
            val layer = shown.first
            val dst = RectF(view.x(layer.west), view.y(layer.top), view.x(layer.east), view.y(layer.bottom))
            canvas.drawBitmap(shown.second, null, dst, smooth)
        }
        if (shown?.first?.covers(view) == true || pending?.covers(view) == true) return
        job?.cancel()
        val request = view.extended()
        pending = request
        job = scope.launch {
            delay(40)
            val bitmap = withContext(Dispatchers.Default) { Raster(density, request).render(map) }
            ensureActive()
            if (area === map && pending == request) {
                pending = null
                ready = request to bitmap
                mapView.postInvalidateOnAnimation()
            }
        }
    }

    private data class Label(val name: String, val x: Float, val y: Float, val angle: Float, val size: Float)
    private class Lines {
        var data = FloatArray(1024)
        var count = 0
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            if (count == data.size) data = data.copyOf(count * 2)
            data[count++] = x1
            data[count++] = y1
            data[count++] = x2
            data[count++] = y2
        }
    }

    private inner class Raster(private val density: Float, private val window: Window) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private val lanes = Array(5) { Lines() }
        private val pattern = DashPathEffect(floatArrayOf(3f * density, 2.5f * density), 0f)
        private val names = ArrayList<Label>()
        private val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 10.5f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val signals = ArrayList<Triple<Float, Float, Byte>>()

        private fun signal(x: Float, y: Float, type: Byte) {
            if (signals.size >= 150 || signals.any { kotlin.math.abs(it.first - x) < 16 * density &&
                    kotlin.math.abs(it.second - y) < 16 * density }) return
            signals.add(Triple(x, y, type))
        }

        suspend fun render(map: StreetMap): Bitmap {
            val zoom = window.zoom
            val ratio = min(1.0, sqrt(2400000.0 / window.width / window.height))
            val target = createBitmap(max(1, (window.width * ratio).roundToInt()),
                max(1, (window.height * ratio).roundToInt()))
            val canvas = Canvas(target)
            canvas.scale(ratio.toFloat(), ratio.toFloat())
            val context = currentCoroutineContext()
            var seen = 0
            val south = latitude(window.bottom) * 100000
            val north = latitude(window.top) * 100000
            val east = window.east * 100000
            val west = window.west * 100000
            if (zoom >= 16 && north >= 3770000 && south <= 3783500 && east >= -12252000 && west <= -12235000) {
                val building = android.graphics.Path()
                val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A5064.toInt() }
                for ((index, polygon) in footprints.withIndex()) {
                    if (index % 1024 == 0) context.ensureActive()
                    if (polygon[0] > north || polygon[1] < south || polygon[2] > east || polygon[3] < west) continue
                    building.rewind()
                    for (i in 4 until polygon.size step 2) {
                        val x = window.x(polygon[i + 1] * 0.00001)
                        val y = window.y(project(polygon[i] * 0.00001))
                        if (i == 4) building.moveTo(x, y) else building.lineTo(x, y)
                    }
                    building.close()
                    canvas.drawPath(building, fill)
                }
            }
            val xy = map.coords
            map.visible(south, west, north, east) { edge ->
                if (++seen and 2047 == 0) context.ensureActive()
                val kind = edge.rule.kind
                if (zoom < 13.0 && edge.speed < 40 || zoom < 14 && kind == Kind.SERVICE ||
                    zoom < 15 && edge.rule.trail && kind != Kind.CYCLE ||
                    zoom < 17.4 && kind == Kind.FOOT) return@visible
                val i = edge.from * 2
                val j = edge.to * 2
                if (maxOf(xy[i], xy[j]) < south || minOf(xy[i], xy[j]) > north) return@visible
                if (west < east && (maxOf(xy[i+1], xy[j+1]) < west || minOf(xy[i+1], xy[j+1]) > east)) return@visible
                val x = window.x(xy[i+1] * 0.00001)
                val y = window.y(project(xy[i] * 0.00001))
                val x2 = window.x(xy[j+1] * 0.00001)
                val y2 = window.y(project(xy[j] * 0.00001))
                val category = when {
                    kind == Kind.CYCLE -> 4
                    edge.rule.trail -> 3
                    edge.speed <= 30 -> 0
                    edge.speed < 60 -> 1
                    else -> 2
                }
                lanes[category].line(x, y, x2, y2)
                val name = edge.name
                if (zoom >= 14.8 && name != null && name.length <= 31 && names.size < 30 &&
                    (zoom >= 16.5 || category in 1..2) && names.none { it.name == name }) {
                    val cx = (x + x2) / 2
                    val cy = (y + y2) / 2
                    val size = letters.measureText(name) / 2
                    val room = size + 12f * density
                    if (cx in room..(window.width - room) && cy in (24f * density)..(window.height - 24f * density) &&
                        kotlin.math.hypot(x2 - x, y2 - y) > maxOf(11f * density, size * 0.58f) &&
                        names.none { kotlin.math.hypot(it.x - cx, it.y - cy) < it.size + room }) {
                        val angle = Math.toDegrees(kotlin.math.atan2((y2 - y).toDouble(), (x2 - x).toDouble())).toFloat()
                        names += Label(name, cx, cy, (angle + 270f) % 180f - 90f, size)
                    }
                }
                if (zoom >= 17.5) {
                    if (map.controls[edge.from] != StreetMap.NONE) signal(x, y, map.controls[edge.from])
                    if (map.controls[edge.to] != StreetMap.NONE) signal(x2, y2, map.controls[edge.to])
                }
            }
            lanes.forEachIndexed { i, layer ->
                context.ensureActive()
                val size = density * (when (i) {
                    3 -> 1.15f
                    4 -> 1.9f
                    else -> 0.6f + i * 0.75f + (zoom - 12).coerceIn(0.0, 7.0).toFloat() * 0.53f
                })
                paint.pathEffect = if (i == 3) pattern else null
                paint.color = 0xBF152D31.toInt()
                paint.strokeWidth = size + density
                canvas.drawLines(layer.data, 0, layer.count, paint)
                paint.color = when (i) {
                    0 -> 0xFF819D92.toInt()
                    1 -> 0xFFBAC7B7.toInt()
                    2 -> 0xFFDDB574.toInt()
                    3 -> 0xFFB0CBBF.toInt()
                    else -> 0xFF68D9BB.toInt()
                }
                paint.strokeWidth = size
                canvas.drawLines(layer.data, 0, layer.count, paint)
            }
            paint.pathEffect = null
            // Canvas also has an integer density in dpi. Keep all label metrics in dp.
            val baseline = 3f * density
            letters.strokeWidth = 2.6f * density
            for (label in names) {
                canvas.withTranslation(label.x, label.y) {
                    canvas.rotate(label.angle)
                    letters.color = 0xFF1E312E.toInt()
                    letters.style = Paint.Style.STROKE
                    canvas.drawText(label.name, 0f, baseline, letters)
                    letters.color = 0xFFFAF8EF.toInt()
                    letters.style = Paint.Style.FILL
                    canvas.drawText(label.name, 0f, baseline, letters)
                }
            }
            for ((x, y, type) in signals) {
                paint.color = 0xFF112723.toInt()
                canvas.drawCircle(x, y, 4f * density, paint)
                paint.color = if (type == StreetMap.STOP) 0xFFFF8581.toInt() else 0xFFFFD77D.toInt()
                canvas.drawCircle(x, y, 2.5f * density, paint)
            }
            return target
        }
    }
}
