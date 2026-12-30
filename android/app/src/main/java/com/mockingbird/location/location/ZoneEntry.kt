package com.mockingbird.location.location

import com.mockingbird.location.data.*
import kotlin.math.abs

/** Signed distance to the circle's edge. A fix must clear the whole accuracy band. */
fun TriggerZone.readingAt(point: GeoPoint): ZoneReading {
    val offset = center.distanceMetersTo(point) - radiusMeters
    val margin = point.accuracy.toDouble()
    val position = when {
        !offset.isFinite() || !margin.isFinite() || margin <= 0 || margin > minOf(50.0, radiusMeters / 2) ->
            ZonePosition.LOW_ACCURACY
        offset >= margin -> ZonePosition.OUTSIDE
        offset <= -margin -> ZonePosition.INSIDE
        else -> ZonePosition.BOUNDARY
    }
    return ZoneReading(position, abs(offset), point.accuracy)
}

/** An armed zone needs an outside fix first. An uncertain boundary never changes that history. */
class ZoneEntry(zones: List<TriggerZone>) {
    private val enabled = zones.filter { it.enabled }
    private val outside = mutableSetOf<String>()
    var message = "Waiting for precise GPS"
        private set
    var triggered: TriggerZone? = null
        private set
    var readings = emptyMap<String, ZoneReading>()
        private set

    fun accept(point: GeoPoint, mocked: Boolean, ageMs: Long): TriggerZone? {
        if (triggered != null) return null
        if (mocked || ageMs !in 0L..10000L || point.latitude !in -90.0..90.0 ||
            point.longitude !in -180.0..180.0 || !point.accuracy.isFinite() || point.accuracy <= 0f) {
            message = "Waiting for fresh device GPS"
            readings = emptyMap()
            return null
        }
        readings = enabled.associate { zone ->
            val reading = zone.readingAt(point)
            if (reading.position == ZonePosition.OUTSIDE) outside.add(zone.id)
            zone.id to reading.copy(outsideConfirmed = zone.id in outside)
        }
        triggered = enabled.firstOrNull { zone ->
            zone.id in outside && readings[zone.id]?.position == ZonePosition.INSIDE
        }
        val ready = readings.values.count { it.outsideConfirmed }
        message = when {
            triggered != null -> "Entry confirmed"
            readings.values.all { it.position == ZonePosition.LOW_ACCURACY } -> "Waiting for more accurate GPS"
            ready == 0 && readings.values.any { it.position == ZonePosition.INSIDE } -> "Already inside · leave and re-enter"
            ready == 0 -> "Move clearly outside the circle"
            readings.size == 1 && readings.values.first().position == ZonePosition.BOUNDARY -> "At the edge · waiting for clear entry"
            readings.size == 1 -> "Armed · waiting for entry"
            else -> "$ready of ${enabled.size} ready for entry"
        }
        return triggered
    }
}

/** Priority is the persisted list order, independent of which circle is being previewed. */
fun List<TriggerZone>.prioritize(id: String): List<TriggerZone> {
    val chosen = firstOrNull { it.id == id } ?: return this
    return listOf(chosen) + filterNot { it.id == id }
}

fun TriggerZone.overlaps(other: TriggerZone): Boolean = id != other.id &&
    center.distanceMetersTo(other.center) <= radiusMeters + other.radiusMeters
