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
        radiusMeters >= WORLD_RADIUS_METERS -> ZonePosition.INSIDE
        offset >= margin -> ZonePosition.OUTSIDE
        offset <= -margin -> ZonePosition.INSIDE
        else -> ZonePosition.BOUNDARY
    }
    return ZoneReading(position, abs(offset), point.accuracy)
}

/**
 * Real fixes latch membership. Boundaries and low-accuracy readings cannot end a
 * visit, undo an override, or hand control to a lower-priority overlapping zone.
 */
class ZoneEntry(zones: List<TriggerZone>, skipped: Set<String> = emptySet()) {
    private var enabled = zones.filter { it.enabled }
    private val inside = mutableSetOf<String>()
    private val outside = mutableSetOf<String>()
    private val skippedIds = skipped.intersect(enabled.map { it.id }.toSet()).toMutableSet()
    val bypassed: Set<String> get() = skippedIds.toSet()
    var message = "Waiting for precise GPS"
        private set
    var triggered: TriggerZone? = null
        private set
    var readings = emptyMap<String, ZoneReading>()
        private set

    fun restoreVisits(zones: List<TriggerZone>, savedIds: Set<String>) {
        updateZones(zones)
        skippedIds.addAll(enabled.map { it.id }.filter { it in savedIds })
    }

    fun updateZones(zones: List<TriggerZone>) {
        val previous = enabled.associateBy { it.id }
        enabled = zones.filter { it.enabled }
        val unchanged = enabled.filter { zone ->
            previous[zone.id]?.let { it.center == zone.center && it.radiusMeters == zone.radiusMeters } == true
        }.mapTo(mutableSetOf()) { it.id }
        inside.retainAll(unchanged)
        outside.retainAll(unchanged)
        skippedIds.retainAll(unchanged)
        readings = readings.filterKeys { it in unchanged }
        triggered = enabled.firstOrNull { it.id == triggered?.id && it.id in unchanged }
    }

    /** A manual choice covers all circles already occupied, never a future entry. */
    fun bypassVisit() {
        skippedIds.addAll(inside)
        triggered = null
        message = "Manual override · watching for new entries"
    }

    fun resumeZones() {
        skippedIds.clear()
        inside.clear()
        readings = emptyMap()
        triggered = null
        message = "Waiting for precise GPS"
    }

    fun accept(point: GeoPoint, mocked: Boolean, ageMs: Long): TriggerZone? {
        if (mocked || ageMs !in 0L..10000L || point.latitude !in -90.0..90.0 ||
            point.longitude !in -180.0..180.0 || !point.accuracy.isFinite() || point.accuracy <= 0f) {
            message = "Waiting for fresh device GPS"
            readings = emptyMap()
            return null
        }
        readings = enabled.associate { zone ->
            val reading = zone.readingAt(point)
            when (reading.position) {
                ZonePosition.INSIDE -> {
                    inside.add(zone.id)
                    outside.remove(zone.id)
                }
                ZonePosition.OUTSIDE -> {
                    inside.remove(zone.id)
                    skippedIds.remove(zone.id)
                    outside.add(zone.id)
                }
                else -> Unit
            }
            zone.id to reading.copy(outsideConfirmed = zone.id in outside)
        }
        val previous = triggered
        // A cold start may be the first observation of a visit. A worldwide zone
        // has no outside, so it too starts on the first precise device reading.
        triggered = enabled.firstOrNull {
            it.id in inside && it.id !in skippedIds &&
                (it.id == previous?.id || readings[it.id]?.position == ZonePosition.INSIDE)
        }
        message = when {
            triggered != null -> "Entry confirmed"
            readings.values.all { it.position == ZonePosition.LOW_ACCURACY } -> "Waiting for more accurate GPS"
            skippedIds.isNotEmpty() -> "Manual override · watching for new entries"
            readings.size == 1 && readings.values.first().position == ZonePosition.BOUNDARY -> "At the edge · waiting for clear entry"
            else -> "Watching for entry"
        }
        return triggered?.takeUnless { it.id == previous?.id }
    }
}

/** Priority is the persisted list order, independent of which circle is being previewed. */
fun List<TriggerZone>.prioritize(id: String): List<TriggerZone> {
    val chosen = firstOrNull { it.id == id } ?: return this
    return listOf(chosen) + filterNot { it.id == id }
}

fun TriggerZone.overlaps(other: TriggerZone): Boolean = id != other.id &&
    center.distanceMetersTo(other.center) <= radiusMeters + other.radiusMeters
