package com.mockingbird.location.ui

import kotlin.math.ln
import kotlin.math.sqrt

/** Local nearest-example classifier. Queries never leave this process or trigger a simulation. */
object ModeAssistant {
    private val examples = mapOf(
        "fixed" to "hold still stationary pin fixed place single point coordinates latitude longitude stay parked",
        "route" to "drive driving roads follow path walk walking bike bicycle ride cycling run running trail trails travel route trip speed destination directions move between cities brake braking pause stops slowdown slow gpx traffic",
        "random" to "random randomize jitter wander nearby scatter drift radius circle around interval area",
        "zones" to "trigger enter zone zones geofence geofencing boundary jump teleport arrive arriving inside outside arm disarm entry automatic automate automation home workplace",
        "joystick" to "manual manually control steer live joystick overlay drag game pad direction",
        "presets" to "saved save favorites presets reuse recall load locations areas",
        "world" to "world globe atlas search find city cities countries country offline explore",
        "maps" to "maps map offline import coverage tiles mbtiles zip archive region osm street streets",
        "lab" to "device tests notification contact sample synthetic data clipboard message contacts notifications"
    )
    private val words = Regex("[a-z]+")
    private fun tokens(text: String) = words.findAll(text.lowercase()).map { it.value }.toSet()
    private val documents = examples.mapValues { tokens(it.value) }
    private val weights = documents.values.flatten().distinct().associateWith { token ->
        ln(1.0 + documents.size.toDouble() / documents.values.count { token in it })
    }

    fun suggest(query: String): List<String> {
        val terms = tokens(query.take(200))
        return documents.mapValues { (_, doc) ->
            doc.intersect(terms).sumOf { weights.getValue(it) } / sqrt(doc.size.toDouble())
        }.filterValues { it > 0 }.entries.sortedByDescending { it.value }.take(2).map { it.key }
    }
}
