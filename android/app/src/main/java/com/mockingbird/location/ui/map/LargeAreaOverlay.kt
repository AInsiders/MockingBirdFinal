package com.mockingbird.location.ui.map

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import androidx.core.graphics.withTranslation
import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.WORLD_RADIUS_METERS
import com.mockingbird.location.location.SphericalArea
import org.osmdroid.util.GeoPoint as OsmPoint
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import kotlin.math.*

/** A wrapped polygon is ambiguous at a pole and reverses above a hemisphere.
 * Draw the included longitude range on each Mercator scan line instead. */
internal class LargeAreaOverlay(point: GeoPoint, radius: Double, color: Int) : Overlay() {
    private val shape = SphericalArea(point.latitude, radius)
    private val world = radius >= WORLD_RADIUS_METERS
    private val equator = OsmPoint(0.0, point.longitude)
    private val pixel = Point()
    private val fill = Paint().apply { this.color = color; strokeWidth = 2f }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color or 0xFF000000.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private var strips = FloatArray(0)
    private val west = Path()
    private val east = Path()

    override fun draw(canvas: Canvas, projection: Projection) {
        val size = projection.worldMapSize
        projection.toPixels(equator, pixel)
        val top = max(0, ceil(pixel.y - size / 2).toInt())
        val bottom = min(projection.height, floor(pixel.y + size / 2).toInt())
        if (bottom <= top) return
        val width = projection.width
        if (world) {
            canvas.drawRect(0f, top.toFloat(), width.toFloat(), bottom.toFloat(), fill)
            return
        }
        if (strips.size < (bottom - top + 1) * 2) strips = FloatArray((bottom - top + 1) * 2)
        var count = 0
        west.rewind()
        east.rewind()
        var tracing = false
        for (y in top until bottom step 2) {
            val middle = y + 1f
            val lat = atan(sinh((pixel.y - middle.toDouble()) * 2 * PI / size))
            val angle = shape.halfWidth(lat)
            if (angle == null) {
                tracing = false
                continue
            }
            val dx = (angle * size / (2 * PI)).toFloat()
            val left = pixel.x - dx
            val right = pixel.x + dx
            strips[count++] = left
            strips[count++] = middle
            strips[count++] = right
            strips[count++] = middle
            if (angle < PI) {
                if (tracing) {
                    west.lineTo(left, middle)
                    east.lineTo(right, middle)
                } else {
                    west.moveTo(left, middle)
                    east.moveTo(right, middle)
                }
            }
            tracing = angle < PI
        }
        val first = ceil((-pixel.x - size / 2) / size).toInt()
        val last = floor((width - pixel.x + size / 2) / size).toInt()
        for (copy in first..last) {
            canvas.withTranslation(x = (copy * size).toFloat()) {
                drawLines(strips, 0, count, this@LargeAreaOverlay.fill)
                drawPath(west, edge)
                drawPath(east, edge)
            }
        }
    }
}
