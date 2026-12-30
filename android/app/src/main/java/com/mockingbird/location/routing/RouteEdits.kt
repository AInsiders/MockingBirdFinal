package com.mockingbird.location.routing

import com.mockingbird.location.data.*
import kotlin.math.*

/** Place a cue on the nearest leg without bending a saved road or GPX track toward the tap. */
fun RouteSettings.mark(tap: GeoPoint, waitSeconds: Double = 0.0, limitKmh: Double? = null): RouteSettings {
    require(points.size >= 2)
    var best = Double.MAX_VALUE
    var leg = 0
    var fraction = 0.0
    for (i in 0 until points.lastIndex) {
        val a = points[i]
        val b = points[i + 1]
        val distance = a.distanceMetersTo(b)
        if (distance <= 0) continue
        val offset = a.distanceMetersTo(tap)
        val angle = Math.toRadians((a.bearingTo(tap) - a.bearingTo(b)).toDouble())
        val along = (cos(angle) * offset).coerceIn(0.0, distance)
        val error = hypot(offset * sin(angle), offset * cos(angle) - along)
        if (error < best) {
            best = error
            fraction = along / distance
            leg = i
        }
    }
    val a = points[leg]
    val b = points[leg + 1]
    val length = a.distanceMetersTo(b)
    require(length > 0.0)
    val insert = fraction * length > 0.5 && (1 - fraction) * length > 0.5
    val index = if (!insert && fraction < 0.5) leg else leg + 1
    val path = if (insert) points.toMutableList().apply {
        add(index, a.destination(length * fraction, a.bearingTo(b)))
    } else points
    val adjusted = cues.map { if (insert && it.index >= index) it.copy(index = it.index + 1) else it }
    val segment = adjusted.firstOrNull { it.index == if (insert) leg else index }
    val cue = (segment ?: RouteCue(index)).copy(index = index, waitSeconds = waitSeconds, limitKmh = limitKmh, userPlaced = true)
    return copy(points = path, cues = (adjusted.filterNot { it.index == index } + cue).sortedBy { it.index })
}

fun RouteSettings.addWaypoint(point: GeoPoint): RouteSettings {
    require(!useOnlineRoadFollow && !recorded && !offlineRoads && points.size >= 2)
    val index = points.lastIndex
    return copy(points = points.toMutableList().apply { add(index, point) },
        cues = cues.map { if (it.index >= index) it.copy(index = it.index + 1) else it })
}

fun RouteSettings.clearCue(index: Int): RouteSettings = copy(cues = cues.mapNotNull {
    when {
        it.index != index -> it
        it.segmentKmh != null -> it.copy(waitSeconds = 0.0, limitKmh = null, userPlaced = false)
        else -> null
    }
})

/** Rebuild from the original taps. Never reinterpret a route's hundreds of vertices as via pins. */
fun RouteSettings.returnToPins() = RouteSettings(
    points = anchors.takeIf { it.size >= 2 } ?: listOf(points.first(), points.last()),
    speedKmh = speedKmh, loop = loop, travel = travel
)

/** Keep hand-placed stops when a new profile still passes the chosen spot. */
fun RouteSettings.recoverMarks(previous: RouteSettings): RouteSettings {
    var result = this
    for (cue in previous.cues.filter { it.userPlaced }) {
        val tap = previous.points.getOrNull(cue.index) ?: continue
        val marked = result.mark(tap, cue.waitSeconds, cue.limitKmh)
        if (marked.points.any { it.distanceMetersTo(tap) < 12.0 }) result = marked
    }
    return result
}
