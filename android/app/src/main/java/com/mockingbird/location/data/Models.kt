package com.mockingbird.location.data

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class SimulationMode {
    IDLE,
    WATCH,
    FIXED,
    ROUTE,
    RANDOM,
    JOYSTICK
}

fun SimulationMode.label(): String = when (this) {
    SimulationMode.IDLE -> "Idle"
    SimulationMode.WATCH -> "Zones"
    SimulationMode.FIXED -> "Fixed"
    SimulationMode.ROUTE -> "Route"
    SimulationMode.RANDOM -> "Random"
    SimulationMode.JOYSTICK -> "Joystick"
}

enum class RunState {
    STOPPED,
    RUNNING,
    PAUSED
}

const val EARTH_RADIUS_METERS = 6_371_000.0
// The smallest integral radius covering the antipode. Keep this as a Double, since
// the last few million whole metres are not exactly representable as Float.
const val WORLD_RADIUS_METERS = 20_015_087.0

data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double = 0.0,
    val accuracy: Float = 3f,
    val bearing: Float = 0f,
    val speedMps: Float = 0f
) {
    fun distanceMetersTo(other: GeoPoint): Double {
        val r = EARTH_RADIUS_METERS
        val dLat = Math.toRadians(other.latitude - latitude)
        val dLon = Math.toRadians(other.longitude - longitude)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(latitude)) * cos(Math.toRadians(other.latitude)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt((1 - a).coerceAtLeast(0.0)))
    }

    fun bearingTo(other: GeoPoint): Float {
        val lat1 = Math.toRadians(latitude)
        val lat2 = Math.toRadians(other.latitude)
        val dLon = Math.toRadians(other.longitude - longitude)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)) + 360) % 360).toFloat()
    }

    fun destination(distanceMeters: Double, bearingDegrees: Float): GeoPoint {
        val r = EARTH_RADIUS_METERS
        val brng = Math.toRadians(bearingDegrees.toDouble())
        val lat1 = Math.toRadians(latitude)
        val lon1 = Math.toRadians(longitude)
        val lat2 = kotlin.math.asin(
            (sin(lat1) * cos(distanceMeters / r) +
                cos(lat1) * sin(distanceMeters / r) * cos(brng)).coerceIn(-1.0, 1.0)
        )
        // Cancel the common cos(latitude) factor before evaluating at a pole.
        val lon2 = lon1 + atan2(
            sin(brng) * sin(distanceMeters / r),
            cos(lat1) * cos(distanceMeters / r) - sin(lat1) * sin(distanceMeters / r) * cos(brng)
        )
        return copy(
            latitude = Math.toDegrees(lat2),
            longitude = (Math.toDegrees(lon2) + 540.0) % 360.0 - 180.0,
            bearing = bearingDegrees
        )
    }
}

data class LocationPreset(
    val id: String,
    val name: String,
    val point: GeoPoint,
    val area: RandomSettings? = null
)

data class RoutePreset(
    val id: String,
    val name: String,
    val points: List<GeoPoint>,
    val roadFollowed: Boolean = false,
    val playback: Playback? = null
)

enum class TravelMode(val label: String, val cruise: Float, val limit: Float, val access: Int) {
    WALK("Walk", 5f, 12f, 1),
    RUN("Run", 10f, 25f, 1),
    BIKE("Bike", 20f, 60f, 2),
    DRIVE("Drive", 50f, 120f, 4)
}

data class Playback(
    val speedKmh: Float = 40f,
    val loop: Boolean = false,
    val cues: List<RouteCue> = emptyList(),
    val recorded: Boolean = false,
    val offlineRoads: Boolean = false,
    val localStreets: Boolean = false,
    val travel: TravelMode = TravelMode.DRIVE,
    val anchors: List<GeoPoint> = emptyList(),
    val snapMeters: Int = 0,
    val areaName: String? = null
)

data class RouteCue(
    val index: Int,
    val waitSeconds: Double = 0.0,
    val limitKmh: Double? = null,
    val segmentKmh: Double? = null,
    val estimated: Boolean = false,
    val path: Boolean = false,
    val street: String? = null,
    val userPlaced: Boolean = false
)

data class ZoneAction(
    val wanderMeters: Double = 0.0,
    val intervalMs: Long = 1000,
    val routeId: String? = null,
    val speedKmh: Float = 40f,
    val repeat: Boolean = false,
    val walkSpeedKmh: Float = 0f
)

data class TriggerZone(
    val id: String,
    val name: String,
    val center: GeoPoint,
    val radiusMeters: Double,
    val target: GeoPoint,
    val enabled: Boolean = true,
    val action: ZoneAction? = null
)

data class FixedSettings(
    val point: GeoPoint = GeoPoint(37.7749, -122.4194),
    val updateIntervalMs: Long = 1000L,
    val selected: Boolean = true
)

data class RouteSettings(
    val points: List<GeoPoint> = emptyList(),
    val speedKmh: Float = 40f,
    val loop: Boolean = false,
    val updateIntervalMs: Long = 500L,
    val useOnlineRoadFollow: Boolean = false,
    val cues: List<RouteCue> = emptyList(),
    val recorded: Boolean = false,
    val offlineRoads: Boolean = false,
    val localStreets: Boolean = false,
    val travel: TravelMode = TravelMode.DRIVE,
    val anchors: List<GeoPoint> = emptyList(),
    val snapMeters: Int = 0,
    val areaName: String? = null,
    val drawDirect: Boolean = false
)

// Older saved road trips may have repeat enabled without a planned return leg.
fun RouteSettings.canRepeat() = !offlineRoads ||
    (points.size >= 2 && points.first().distanceMetersTo(points.last()) <= 1.0)

fun RouteSettings.playback() = Playback(speedKmh, loop, cues, recorded, offlineRoads, localStreets,
    travel, anchors, snapMeters, areaName)

fun RoutePreset.settings(): RouteSettings {
    val options = playback ?: Playback()
    return RouteSettings(points, options.speedKmh, options.loop, useOnlineRoadFollow = roadFollowed,
        cues = options.cues, recorded = options.recorded, offlineRoads = options.offlineRoads, localStreets = options.localStreets,
        travel = options.travel, anchors = options.anchors, snapMeters = options.snapMeters, areaName = options.areaName,
        drawDirect = !roadFollowed && !options.recorded && !options.offlineRoads)
}

data class RandomSettings(
    val origin: GeoPoint = GeoPoint(37.7749, -122.4194),
    val radiusMeters: Double = 50.0,
    val intervalMs: Long = 1000L,
    val selected: Boolean = true,
    // Zero preserves the original independent samples on upgrades.
    val walkSpeedKmh: Float = 0f
) {
    val walking get() = walkSpeedKmh > 0f
    // Legacy areas could be saved in tenths of a second.
    val intervalSeconds get() = ((intervalMs.coerceIn(1_000L, 86_400_000L) + 500L) / 1_000L).toInt()
}

data class JoystickSettings(
    val start: GeoPoint = GeoPoint(37.7749, -122.4194),
    val speedKmh: Float = 15f,
    val updateIntervalMs: Long = 200L,
    val selected: Boolean = true
)

enum class FixState(val label: String, val color: Int) {
    REAL("Last real GPS", 0xFF72B8FF.toInt()),
    CONNECTING("Connecting", 0xFFFFD25C.toInt()),
    EXPOSED("Real fix visible", 0xFFFF757D.toInt()),
    SIMULATED("Simulated", 0xFFCAACFF.toInt())
}

data class LocationReport(
    val state: FixState = FixState.CONNECTING,
    val point: GeoPoint? = null,
    val source: String = "",
    val elapsedMs: Long = 0
)

enum class ZonePosition { OUTSIDE, INSIDE, BOUNDARY, LOW_ACCURACY }

data class ZoneReading(
    val position: ZonePosition,
    val edgeMeters: Double,
    val accuracyMeters: Float,
    val outsideConfirmed: Boolean = false
)

data class TripProgress(val fraction: Float, val remainingSeconds: Long)

data class SimulationSnapshot(
    val mode: SimulationMode = SimulationMode.IDLE,
    val runState: RunState = RunState.STOPPED,
    val current: GeoPoint? = null,
    val message: String = "Idle",
    val mockProviderReady: Boolean = false,
    val activatedZone: String? = null,
    val zoneReadings: Map<String, ZoneReading> = emptyMap(),
    val motion: String? = null,
    val progress: TripProgress? = null,
    val activeRoute: RouteSettings? = null,
    val activeRandom: RandomSettings? = null,
    val report: LocationReport = LocationReport(),
    val hasEnabledZones: Boolean = false,
    val activeZoneId: String? = null,
    val bypassedZoneIds: Set<String> = emptySet(),
    val interruptedTool: SimulationMode? = null,
    val checkingGps: Boolean = false,
    val waitingForZoneGps: Boolean = false,
    val nextRandomSeconds: Int? = null
)

val SimulationSnapshot.manualToolActive: Boolean
    get() = runState != RunState.STOPPED && mode != SimulationMode.WATCH && activatedZone == null

fun SimulationSnapshot.runningTool(tool: SimulationMode) = manualToolActive && mode == tool

/** The editing pin, device fix and active simulation have distinct lifetimes. */
val SimulationSnapshot.cameraPoint: GeoPoint?
    get() = when (mode) {
        SimulationMode.IDLE, SimulationMode.WATCH -> report.point.takeIf { report.state == FixState.REAL || report.state == FixState.CONNECTING }
        else -> report.point.takeIf { report.state == FixState.SIMULATED } ?: current
    }
