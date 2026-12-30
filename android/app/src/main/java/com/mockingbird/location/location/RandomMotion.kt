package com.mockingbird.location.location

import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.RandomSettings
import com.mockingbird.location.data.RouteSettings
import com.mockingbird.location.data.TravelMode
import com.mockingbird.location.routing.RouteMotion
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/** Shared by the Random tab and the Wander action of a real-entry zone. */
class RandomMotion(private val settings: RandomSettings, private val rng: Random = Random.Default) {
    val intervalMs = if (settings.walking) 250L else settings.intervalMs
    private val center = settings.origin.copy(speedMps = 0f, bearing = 0f)
    private var position = center
    private var leg: RouteMotion? = null
    private var elapsed = 0.0

    init {
        require(center.latitude in -90.0..90.0 && center.longitude in -180.0..180.0)
        require(settings.radiusMeters in MIN_RADIUS..MAX_RADIUS)
        require(settings.walkSpeedKmh == 0f || settings.walkSpeedKmh in 1f..12f)
        require(intervalMs in 200L..10000L)
    }

    // The square root keeps samples uniform by area, including the outer ring.
    private fun sample(): GeoPoint = center.destination(
        sqrt(rng.nextDouble()) * settings.radiusMeters, rng.nextFloat() * 360f
    ).copy(speedMps = 0f, bearing = 0f)

    private fun nextLeg(): RouteMotion {
        val minimum = min(settings.radiusMeters * 0.35, 20.0)
        val next = (1..8).asSequence().map { sample() }.firstOrNull {
            position.distanceMetersTo(it) >= minimum
        } ?: if (position.distanceMetersTo(center) >= minimum) center
            else center.destination(settings.radiusMeters * 0.9, 0f)
        // At these radii the shortest arc between any two interior points stays in the circle.
        return RouteMotion(RouteSettings(listOf(position, next), speedKmh = settings.walkSpeedKmh, travel = TravelMode.WALK))
    }

    fun advance(seconds: Double): GeoPoint {
        require(seconds.isFinite() && seconds >= 0.0)
        if (!settings.walking) return sample()
        // After device sleep, resume near the held position instead of replaying a backlog.
        var budget = seconds.coerceAtMost(2.0)
        while (budget > 1e-8) {
            val segment = leg ?: nextLeg().also { leg = it }
            val step = min(budget, segment.duration - elapsed)
            position = segment.advance(step)
            elapsed += step
            budget -= step
            if (segment.finished || segment.duration - elapsed < 1e-8) {
                leg = null
                elapsed = 0.0
            }
        }
        return position
    }

    companion object {
        const val MIN_RADIUS = 5.0
        const val MAX_RADIUS = 2000.0
    }
}
