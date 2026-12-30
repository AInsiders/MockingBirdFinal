package com.mockingbird.location.location

import com.mockingbird.location.data.*
import com.mockingbird.location.routing.RouteMotion
import kotlin.math.*
import kotlin.random.Random

/** Random and Zone > Wander share the same surface-area sampler and clock. */
class RandomMotion(private val settings: RandomSettings, private val rng: Random = Random.Default) {
    val intervalMs = if (settings.walking) 250L else settings.intervalSeconds * 1_000L
    private val center = settings.origin.copy(speedMps = 0f, bearing = 0f)
    private var position = center
    private var leg: RouteMotion? = null
    private var elapsed = 0.0
    private var untilNextMs = 0L
    val remainingSeconds get() = if (settings.walking) null else ((untilNextMs + 999) / 1_000).toInt()

    // Keep the test provider fresh between samples, even for a 24-hour interval.
    val refreshMs get() = if (settings.walking) intervalMs else untilNextMs.coerceIn(1L, 1_000L)

    init {
        require(center.latitude in -90.0..90.0 && center.longitude in -180.0..180.0)
        require(settings.radiusMeters in MIN_RADIUS..MAX_RADIUS)
        require(settings.walkSpeedKmh == 0f || settings.walkSpeedKmh in 1f..12f)
        require(settings.walking || settings.intervalMs in 200L..86_400_000L)
    }

    // A spherical cap's area is proportional to sin²(theta/2). The half-angle form
    // stays precise for tiny circles and samples both hemispheres at world scale.
    private fun sample(origin: GeoPoint, radius: Double): GeoPoint {
        val limit = (radius / EARTH_RADIUS_METERS).coerceAtMost(PI)
        val angle = 2.0 * asin(sqrt(rng.nextDouble()) * sin(limit / 2.0))
        return origin.destination(angle * EARTH_RADIUS_METERS, rng.nextFloat() * 360f)
            .copy(speedMps = 0f, bearing = 0f)
    }

    private fun nextLeg(): RouteMotion {
        val radius = settings.radiusMeters
        val minimum = min(radius * 0.35, 20.0)
        // Keep the next turn reachable on foot even when the permitted area is a continent.
        val next = (1..12).asSequence().map {
            if (radius > 2_000.0) sample(position, 500.0) else sample(center, radius)
        }.firstOrNull {
            position.distanceMetersTo(it) >= minimum && center.distanceMetersTo(it) <= radius
        } ?: if (position.distanceMetersTo(center) >= minimum) center else center.destination(minimum, 0f)
        // A cap larger than a hemisphere is not geodesically convex. Near its excluded
        // antipodal region, turn back toward the center instead of cutting across it.
        val goal = if (radius > PI * EARTH_RADIUS_METERS / 2 && radius < MAX_RADIUS &&
            position.distanceMetersTo(center) + position.distanceMetersTo(next) > radius
        ) center else next
        return RouteMotion(RouteSettings(listOf(position, goal), speedKmh = settings.walkSpeedKmh, travel = TravelMode.WALK))
    }

    fun advance(seconds: Double): GeoPoint {
        require(seconds.isFinite() && seconds >= 0.0)
        return advanceMillis((seconds * 1_000).roundToLong())
    }

    fun advanceMillis(deltaMs: Long): GeoPoint {
        require(deltaMs >= 0)
        if (!settings.walking) {
            if (untilNextMs == 0L || deltaMs >= untilNextMs) {
                position = sample(center, settings.radiusMeters)
                // Skip missed samples after sleep, preserving the phase without a burst.
                untilNextMs = if (untilNextMs == 0L) intervalMs else
                    intervalMs - (deltaMs - untilNextMs) % intervalMs
            } else untilNextMs -= deltaMs
            return position
        }
        var budget = deltaMs.coerceAtMost(2_000L) / 1_000.0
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
        const val MAX_RADIUS = WORLD_RADIUS_METERS
    }
}
