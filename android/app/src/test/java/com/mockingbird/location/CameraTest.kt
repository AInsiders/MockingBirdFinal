package com.mockingbird.location

import com.mockingbird.location.data.*
import org.junit.Assert.*
import org.junit.Test

class CameraTest {
    private val real = GeoPoint(37.77490, -122.41940)
    private val target = GeoPoint(35.6895, 139.6917)
    private val idle = SimulationSnapshot(report = LocationReport(FixState.REAL, real))

    @Test fun idleAndArmedNeverOpenOnOldSimulatedPoints() {
        assertNull(SimulationSnapshot().cameraPoint)
        assertEquals(real, idle.copy(current = target).cameraPoint)
        val watch = idle.copy(mode = SimulationMode.WATCH, runState = RunState.RUNNING)
        assertEquals(real, watch.cameraPoint)
        assertNull(watch.copy(report = LocationReport(FixState.SIMULATED, target)).cameraPoint)
    }

    @Test fun allRunningAndPausedModesOpenOnTheSimulationEvenDuringRealWarning() {
        for (mode in SimulationMode.entries - setOf(SimulationMode.IDLE, SimulationMode.WATCH)) {
            for (run in listOf(RunState.RUNNING, RunState.PAUSED)) {
                val active = SimulationSnapshot(mode, run, current = target)
                assertEquals(target, active.cameraPoint)
                assertEquals(target, active.copy(report = LocationReport(FixState.EXPOSED, real)).cameraPoint)
                val verified = target.destination(1.0, 45f)
                assertEquals(verified, active.copy(report = LocationReport(FixState.SIMULATED, verified)).cameraPoint)
            }
        }
    }
}
