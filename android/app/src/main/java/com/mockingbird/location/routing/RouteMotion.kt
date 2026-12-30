package com.mockingbird.location.routing

import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.RouteSettings
import com.mockingbird.location.data.TravelMode
import kotlin.math.*

/**
 * Piecewise constant acceleration along a polyline. A backwards braking pass
 * makes the vehicle slow before a corner or stop, even on short adjacent legs.
 */
class RouteMotion(private val settings: RouteSettings) {
    private val points = settings.points
    private val phases = ArrayList<Phase>()
    private var time = 0.0
    var duration = 0.0
        private set
    var distance = 0.0
        private set
    var turns = 0
        private set
    val fraction get() = (time / duration).coerceIn(0.0, 1.0).toFloat()
    val remainingSeconds get() = ceil((duration - time).coerceAtLeast(0.0)).toLong()
    val finished get() = !settings.loop && time >= duration
    var status = "Starting"
        private set

    private data class Phase(
        val start: Double, val end: Double, val origin: GeoPoint, val heading: Float,
        val offset: Double, val speed: Double, val acceleration: Double, val label: String
    )

    init {
        require(points.size >= 2 && settings.speedKmh in 1f..120f)
        val cues = settings.cues.associateBy { it.index }
        val cruise = settings.speedKmh.coerceAtMost(settings.travel.limit) / 3.6
        val lengths = DoubleArray(points.lastIndex) { points[it].distanceMetersTo(points[it + 1]) }
        distance = lengths.sum()
        require(distance.isFinite() && distance > 0.01) { "Choose at least two distinct route points." }
        val headings = FloatArray(lengths.size) { points[it].bearingTo(points[it + 1]) }
        val limits = DoubleArray(lengths.size) { i ->
            min(cruise, (cues[i]?.segmentKmh ?: 120.0).coerceIn(0.1, 120.0) / 3.6)
        }
        val speeds = DoubleArray(points.size)
        var incoming = -1
        for (i in 1 until points.lastIndex) {
            val cue = cues[i]
            var cap = min(limits[i - 1], limits[i])
            // Repeated stationary samples must not hide a corner.
            if (lengths[i - 1] > 0.1) incoming = i - 1
            if (lengths[i] > 0.1 && incoming >= 0) {
                val delta = abs(headings[i] - headings[incoming]).toDouble()
                val angle = min(delta, 360 - delta)
                if (angle >= 20) {
                    val driveSpeed = when {
                        angle >= 135 -> 2.2
                        angle >= 75 -> 4.5
                        angle >= 45 -> 7.0
                        else -> 10.0
                    }
                    val turnSpeed = when (settings.travel) {
                        TravelMode.WALK -> if (angle >= 75) 1.0 else 1.45
                        TravelMode.RUN -> if (angle >= 75) 1.8 else 3.1
                        TravelMode.BIKE -> if (angle >= 75) 2.2 else 4.8
                        TravelMode.DRIVE -> driveSpeed
                    }
                    if (turnSpeed < cap) turns++
                    cap = min(cap, turnSpeed)
                }
            }
            if (cue != null) {
                cap = min(cap, (cue.limitKmh ?: 120.0).coerceIn(1.0, 120.0) / 3.6)
                if (cue.waitSeconds > 0) cap = 0.0
            }
            speeds[i] = cap
        }
        val (acceleration, braking) = when (settings.travel) {
            TravelMode.WALK -> 1.05 to 1.25
            TravelMode.RUN -> 1.5 to 1.9
            TravelMode.BIKE -> 1.5 to 2.2
            TravelMode.DRIVE -> 1.8 to 2.6
        }
        for (i in lengths.indices) {
            speeds[i + 1] = min(speeds[i + 1], sqrt(speeds[i].pow(2) + 2 * acceleration * lengths[i]))
        }
        for (i in lengths.indices.reversed()) {
            speeds[i] = min(speeds[i], sqrt(speeds[i + 1].pow(2) + 2 * braking * lengths[i]))
        }
        for (i in points.indices) {
            val heading = headings[min(i, headings.lastIndex)]
            var offset = 0.0
            fun add(seconds: Double, speed: Double, rate: Double, label: String) {
                if (seconds <= 1e-8) return
                val name = cues[i]?.street?.take(44)
                val description = if (name.isNullOrBlank()) label else "$label · $name"
                phases += Phase(duration, duration + seconds, points[i], heading, offset, speed, rate, description)
                duration += seconds
                offset += seconds * (speed + rate * seconds / 2)
            }
            add(cues[i]?.waitSeconds?.coerceIn(0.0, 3600.0) ?: 0.0, 0.0, 0.0, "Stopped")
            if (i == points.lastIndex || lengths[i] <= 0.0) continue
            val from = speeds[i]
            val to = speeds[i + 1]
            val peak = min(limits[i], sqrt((2 * acceleration * braking * lengths[i] +
                braking * from * from + acceleration * to * to) / (acceleration + braking)))
            add((peak - from) / acceleration, from, acceleration, "Accelerating")
            val brakeDistance = (peak * peak - to * to) / (2 * braking)
            add((lengths[i] - offset - brakeDistance) / peak, peak, 0.0, "Cruising")
            add((peak - to) / braking, peak, -braking, "Slowing")
        }
    }

    fun advance(seconds: Double): GeoPoint {
        require(seconds.isFinite() && seconds >= 0)
        time += seconds
        if (settings.loop) time %= duration
        if (finished) {
            status = "Arrived"
            return points.last().copy(speedMps = 0f)
        }
        var low = 0
        var high = phases.lastIndex
        while (low < high) {
            val mid = (low + high) ushr 1
            if (phases[mid].end <= time) low = mid + 1 else high = mid
        }
        val phase = phases[low]
        val elapsed = time - phase.start
        status = if (phase.label.startsWith("Stopped")) "${phase.label} · ${ceil(phase.end - time).toInt()} s" else phase.label
        val speed = phase.speed + phase.acceleration * elapsed
        val meters = phase.offset + elapsed * (phase.speed + speed) / 2
        val fix = if (meters == 0.0) phase.origin else phase.origin.destination(meters, phase.heading)
        return fix.copy(speedMps = speed.coerceAtLeast(0.0).toFloat(), bearing = phase.heading)
    }
}
