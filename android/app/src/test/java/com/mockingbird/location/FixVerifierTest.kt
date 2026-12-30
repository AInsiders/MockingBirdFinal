package com.mockingbird.location

import com.mockingbird.location.data.FixState
import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.location.FixVerifier
import com.mockingbird.location.location.ObservedFix
import org.junit.Assert.*
import org.junit.Test

class FixVerifierTest {
    private val point = GeoPoint(37.77, -122.42)
    private val simulated = ObservedFix(point, true, 1010L, "gps")
    private val real = ObservedFix(point.destination(200.0, 90f), false, 1140L, "network")
    private val verifier = FixVerifier(1000L, 250L).apply { submitted(1005L, point) }

    @Test fun realIsBlueAndSimulatedRemainsPurple() {
        assertEquals(0xFF72B8FF.toInt(), FixState.REAL.color)
        assertEquals(0xFFCAACFF.toInt(), FixState.SIMULATED.color)
        assertEquals(0xFFFFD25C.toInt(), FixState.CONNECTING.color)
        assertEquals(0xFFFF757D.toInt(), FixState.EXPOSED.color)
    }

    @Test fun freshMatchingMockIsPurpleOnlyAfterReadback() {
        assertEquals(FixState.CONNECTING, verifier.verify(1500L, emptyList()).state)
        val result = verifier.verify(1500L, listOf(simulated))
        assertEquals(FixState.SIMULATED, result.state)
        assertEquals(point, result.point)
        assertEquals("gps", result.source)
        assertEquals(FixState.CONNECTING, verifier.verify(1500L, listOf(simulated.copy(point = real.point))).state)
        assertEquals(FixState.CONNECTING, verifier.verify(1500L, listOf(simulated.copy(provider = "network"))).state)
    }

    @Test fun realReadbackOverridesMatchingMockAcrossProviders() {
        val result = verifier.verify(1500L, listOf(simulated, real))
        assertEquals(FixState.EXPOSED, result.state)
        assertEquals(real.point, result.point)
        assertEquals(real.provider, result.source)
        assertEquals(FixState.EXPOSED, verifier.verify(1500L, listOf(simulated.copy(mock = false))).state)
    }

    @Test fun stalePreSessionOrFutureFixIsNeverProof() {
        assertEquals(FixState.CONNECTING, verifier.verify(20000L, listOf(simulated, real)).state)
        assertEquals(FixState.CONNECTING, verifier.verify(1001L, listOf(simulated, real)).state)
        assertEquals(FixState.SIMULATED, verifier.verify(2000L, listOf(simulated, real.copy(elapsed = 999))).state)
        assertEquals(FixState.CONNECTING, verifier.verify(10000L, listOf(simulated.copy(elapsed = 9950))).state)
    }

    @Test fun verificationRecoversFromARealFixAndTracksMovingPoints() {
        assertEquals(FixState.EXPOSED, verifier.verify(1300L, listOf(real)).state)
        val next = point.destination(400.0, 90f)
        verifier.submitted(18000L, next)
        verifier.submitted(18250L, next.destination(5.0, 90f))
        val report = verifier.verify(18300L, listOf(real, ObservedFix(next, true, 18001L, "gps")))
        assertEquals(FixState.SIMULATED, report.state)
        assertEquals(next, report.point)
    }
}
