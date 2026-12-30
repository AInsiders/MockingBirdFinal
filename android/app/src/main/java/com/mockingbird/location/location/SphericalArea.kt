package com.mockingbird.location.location

import com.mockingbird.location.data.EARTH_RADIUS_METERS
import com.mockingbird.location.data.WORLD_RADIUS_METERS
import kotlin.math.*

/** Angular half-width of a geodesic circle at a latitude, in radians. */
internal class SphericalArea(latitude: Double, radius: Double) {
    private val center = Math.toRadians(latitude)
    private val cosCenter = cos(center)
    private val area = sin(min(PI, radius / EARTH_RADIUS_METERS) / 2).let { it * it }
    private val world = radius >= WORLD_RADIUS_METERS

    fun halfWidth(latitudeRadians: Double): Double? {
        if (world) return PI
        val halfDelta = sin((latitudeRadians - center) / 2)
        val remaining = area - halfDelta * halfDelta
        if (remaining < 0) return null
        val scale = cosCenter * cos(latitudeRadians)
        if (remaining >= scale || scale < 1e-15) return PI
        return 2 * asin(sqrt(remaining / scale))
    }
}
