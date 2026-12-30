package com.mockingbird.location.location

import com.mockingbird.location.data.FixState
import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.LocationReport

data class ObservedFix(val point: GeoPoint, val mock: Boolean, val elapsed: Long, val provider: String)

/** Only matching platform readbacks can confirm a simulation. A fresh real fix takes priority. */
class FixVerifier(private val start: Long, intervalMs: Long) {
    private val window = (intervalMs * 2 + 1500).coerceIn(3500L, 21500L)
    private val recent = ArrayDeque<Pair<Long, GeoPoint>>()

    fun submitted(elapsed: Long, point: GeoPoint) {
        recent.addLast(elapsed to point)
        while (recent.size > 64 || elapsed - recent.first().first > window) recent.removeFirst()
    }

    fun verify(now: Long, readings: List<ObservedFix>): LocationReport {
        val valid = readings.filter { it.elapsed >= start && it.elapsed <= now }
        val real = valid.filter { !it.mock && now - it.elapsed <= 15000L }.maxByOrNull { it.elapsed }
        if (real != null) return LocationReport(FixState.EXPOSED, real.point, real.provider, real.elapsed)
        val observed = valid.filter { it.mock && it.provider == "gps" && now - it.elapsed <= window }
            .maxByOrNull { it.elapsed }
        if (observed != null && recent.any { (time, point) ->
                kotlin.math.abs(time - observed.elapsed) <= 1200L && point.distanceMetersTo(observed.point) <= 2.0
            }) return LocationReport(FixState.SIMULATED, observed.point, observed.provider, observed.elapsed)
        return LocationReport()
    }
}
