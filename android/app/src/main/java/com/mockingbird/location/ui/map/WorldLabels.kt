package com.mockingbird.location.ui.map

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.mockingbird.location.map.PlaceIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay

private object Places {
    private var shared: PlaceIndex? = null

    @Synchronized
    fun load(context: Context) = shared ?: context.assets.open("places.mbz").use { input ->
        PlaceIndex.read(input).also { shared = it }
    }
}

@Composable
internal fun rememberPlaces(): PlaceIndex? {
    val app = LocalContext.current.applicationContext
    return produceState<PlaceIndex?>(null) {
        value = withContext(Dispatchers.IO) {
            try { Places.load(app) } catch (error: java.io.IOException) {
                android.util.Log.e("WorldLabels", "Could not load offline places", error)
                PlaceIndex.empty()
            }
        }
    }.value
}

/** Labels are positioned in screen space so neither tile edges nor panning split words. */
internal class WorldLabels(private val density: Float) : Overlay() {
    var index: PlaceIndex? = null
    var pins = emptyList<com.mockingbird.location.data.GeoPoint>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        strokeJoin = Paint.Join.ROUND
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val pixel = Point()
    private val geo = GeoPoint(0.0, 0.0)

    override fun draw(canvas: Canvas, projection: Projection) {
        val places = index ?: return
        val zoom = projection.zoomLevel
        val bounds = projection.boundingBox
        val boxes = mutableListOf<RectF>()
        val fullWidth = projection.width >= 256.0 * Math.pow(2.0, zoom)
        for (place in places.visible(bounds.latSouth, bounds.latNorth, zoom)) {
            val lon = place.point.longitude
            if (!fullWidth && (if (bounds.lonEast >= bounds.lonWest) lon !in bounds.lonWest..bounds.lonEast
                    else lon > bounds.lonEast && lon < bounds.lonWest)) continue
            geo.setCoords(place.point.latitude, lon)
            projection.toPixels(geo, pixel)
            val isRegion = place.regionType != null
            val isBoundaryLabel = place.countryLabel || isRegion
            val text = if (isBoundaryLabel) place.name.uppercase() else place.name
            paint.textSize = density * (if (isRegion) 10f else if (place.countryLabel) 11f else 12f)
            val x = pixel.x.toFloat()
            val nearPin = pins.any {
                kotlin.math.abs(it.latitude - place.point.latitude) < 0.02 &&
                    kotlin.math.abs(it.longitude - place.point.longitude) < 0.02
            }
            val y = pixel.y + when {
                nearPin -> 18f * density
                isBoundaryLabel -> 0f
                else -> -5f * density
            }
            val half = paint.measureText(text) / 2f + 4f * density
            val rect = RectF(x - half, y - 14 * density, x + half, y + 6 * density)
            if (rect.left < 0 || rect.right > projection.width || rect.top < 0 || rect.bottom > projection.height ||
                boxes.any { RectF.intersects(it, rect) }) continue
            boxes.add(rect)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * density
            paint.color = 0xF2102325.toInt()
            canvas.drawText(text, x, y, paint)
            paint.style = Paint.Style.FILL
            paint.color = when {
                isRegion -> 0xFFD0E2EE
                place.countryLabel -> 0xFFB6DBC9
                else -> 0xFFF4EBD2
            }.toInt()
            canvas.drawText(text, x, y, paint)
            if (!isBoundaryLabel) canvas.drawCircle(x, pixel.y.toFloat(), 1.75f * density, paint)
            if (boxes.size >= 65) break
        }
    }
}
