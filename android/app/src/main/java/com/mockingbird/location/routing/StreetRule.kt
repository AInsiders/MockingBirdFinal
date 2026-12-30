package com.mockingbird.location.routing

import com.mockingbird.location.data.TravelMode
import kotlin.math.roundToInt

/** Mode access is directional. A general access tag can have a more specific exception. */
data class StreetRule(
    val forward: Int,
    val backward: Int,
    val speed: Int,
    val kind: Kind,
    val cycleFacility: Boolean,
    val rough: Boolean
) {
    enum class Kind { ROAD, MAIN, SERVICE, PATH, FOOT, CYCLE, STEPS, TRACK }

    val trail get() = kind in Kind.PATH..Kind.TRACK

    fun limit(mode: TravelMode): Int = when (mode) {
        TravelMode.DRIVE -> speed
        TravelMode.BIKE -> minOf(speed, if (rough) 13 else if (kind == Kind.PATH || kind == Kind.FOOT) 18 else 60)
        TravelMode.WALK -> minOf(speed, if (kind == Kind.STEPS) 3 else 12)
        TravelMode.RUN -> minOf(speed, if (kind == Kind.STEPS) 5 else if (rough) 10 else 25)
    }

    // Cost is in equivalent metres so a great-circle distance remains admissible in A*.
    fun weight(mode: TravelMode): Int = when (mode) {
        TravelMode.DRIVE -> (75 + 2250 / speed).coerceIn(100, 250)
        TravelMode.BIKE -> when {
            rough -> 156
            kind == Kind.CYCLE || cycleFacility -> 100
            trail -> 107
            kind == Kind.MAIN -> 195
            kind == Kind.SERVICE -> 143
            else -> 129
        }
        TravelMode.WALK, TravelMode.RUN -> when {
            kind == Kind.STEPS -> if (mode == TravelMode.RUN) 195 else 142
            kind == Kind.MAIN -> if (mode == TravelMode.RUN) 175 else 144
            trail -> 100
            else -> if (mode == TravelMode.RUN) 130 else 113
        }
    }

    companion object {
        private const val FOOT = 1
        private const val BIKE = 2
        private const val CAR = 4
        private val roadSpeeds = mapOf("motorway" to 100, "trunk" to 85, "primary" to 65,
            "secondary" to 55, "tertiary" to 45, "unclassified" to 35, "residential" to 30,
            "service" to 15, "living_street" to 10, "road" to 35)
        private val speedPattern = Regex("""([0-9]+(?:\.[0-9]+)?)\s*(mph|km/h|kph)?""")
        private val denied = setOf("no", "private", "agricultural", "forestry", "delivery",
            "customers", "permit", "use_sidepath", "dismount", "military", "emergency")
        private val granted = setOf("yes", "designated", "permissive", "official", "destination", "public")
        private val obstacles = setOf("bollard", "cycle_barrier", "stile", "block", "bus_trap",
            "sump_buster", "jersey_barrier", "kissing_gate")
        private val roughSurfaces = setOf("gravel", "dirt", "earth", "ground", "sand", "grass", "mud",
            "unpaved", "rock", "cobblestone", "pebblestone", "woodchips")
        private val bikeLanes = listOf("cycleway", "cycleway:left", "cycleway:right", "cycleway:both")
        private val footKeys = listOf("foot", "access")
        private val bikeKeys = listOf("bicycle", "vehicle", "access")
        private val carKeys = listOf("motorcar", "motor_vehicle", "vehicle", "access")

        private fun speed(tag: String?, fallback: Int): Int {
            val match = speedPattern.matchEntire(tag?.lowercase()?.trim().orEmpty()) ?: return fallback
            val number = match.groupValues[1].toDoubleOrNull() ?: return fallback
            if (number !in 1.0..300.0) return fallback
            return (number * if (match.groupValues[2] == "mph") 1.609344 else 1.0).roundToInt().coerceIn(1, 120)
        }

        private fun direction(tag: String?, default: Int = 0) = when (tag) {
            "-1", "reverse" -> -1
            "yes", "true", "1" -> 1
            "no", "false", "0" -> 0
            else -> default
        }

        fun blockedAt(tags: Map<String, String>): Int {
            val obstacle = tags["barrier"]
            var blocked = if (obstacle in obstacles) CAR else 0
            if (obstacle == "stile" || obstacle == "kissing_gate") blocked = blocked or BIKE
            fun check(bit: Int, keys: List<String>) {
                when (keys.firstNotNullOfOrNull(tags::get)) {
                    in denied -> blocked = blocked or bit
                    in granted -> blocked = blocked and bit.inv()
                }
            }
            check(FOOT, footKeys)
            check(BIKE, bikeKeys)
            check(CAR, carKeys)
            return blocked
        }

        fun from(tags: Map<String, String>): StreetRule? {
            val type = tags["highway"] ?: return null
            if (tags["area"] == "yes") return null
            val road = type.removeSuffix("_link")
            val base = roadSpeeds[road]
            val kind = when (road) {
                "path" -> Kind.PATH
                "track" -> Kind.TRACK
                "footway", "pedestrian", "corridor", "bridleway" -> Kind.FOOT
                "cycleway" -> Kind.CYCLE
                "steps" -> Kind.STEPS
                "motorway", "trunk", "primary", "secondary" -> Kind.MAIN
                "service" -> Kind.SERVICE
                else -> if (base != null) Kind.ROAD else return null
            }
            val lanes = bikeLanes.mapNotNull(tags::get)
            val cycling = lanes.any { it != "no" && it != "none" } || tags["bicycle_road"] == "yes"
            val motorway = road == "motorway" || tags["motorroad"] == "yes"
            val highSpeed = motorway || road == "trunk"
            val sidewalk = tags["sidewalk"] in setOf("yes", "left", "right", "both")
            val oneway = direction(tags["oneway"], if (road == "motorway" || tags["junction"] == "roundabout") 1 else 0)
            val carDir = direction(tags["oneway:motorcar"] ?: tags["oneway:motor_vehicle"], oneway)
            val bikeDir = direction(tags["oneway:bicycle"],
                if (lanes.any { it.startsWith("opposite") }) 0 else oneway)
            val footDir = direction(tags["oneway:foot"])
            var f = 0
            var b = 0
            fun add(bit: Int, keys: List<String>, default: Boolean, dir: Int) {
                fun allows(side: String, fallback: Boolean): Boolean {
                    for (key in keys) {
                        val specific = tags["$key:$side"]
                        if (specific in denied) return false
                        if (specific in granted) return true
                        val value = tags[key]
                        if (value in denied) return false
                        if (value in granted && key != "access") return fallback || key == keys.first() ||
                            (bit == CAR && key == "motor_vehicle")
                    }
                    return fallback
                }
                if (dir >= 0 && allows("forward", default)) f = f or bit
                if (dir <= 0 && allows("backward", default)) b = b or bit
            }
            if (base != null) add(CAR, carKeys, true, carDir)
            if (!motorway) {
                add(FOOT, footKeys, (!highSpeed || sidewalk) && kind != Kind.CYCLE, footDir)
                if (kind != Kind.STEPS) add(BIKE, bikeKeys,
                    (!highSpeed || cycling) && kind != Kind.FOOT, bikeDir)
            }
            if (f == 0 && b == 0) return null
            val fallback = if (base == null) 30 else if (type.endsWith("_link")) minOf(base, 40) else base
            val rough = tags["surface"] in roughSurfaces ||
                tags["tracktype"] in setOf("grade3", "grade4", "grade5") || tags["smoothness"] == "bad"
            return StreetRule(f, b, speed(tags["maxspeed"], fallback), kind, cycling, rough)
        }
    }
}
