package com.mockingbird.location

import com.mockingbird.location.data.*
import com.mockingbird.location.routing.*
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CoverageTest {
    private val assets = File("src/main/assets")
    private val atlas = StreetAtlas { File(assets, it).inputStream() }
    private val priority = "US GB AU CA NZ DK NL NO BE SE IT DE FR ES".split(' ').toSet()

    @Test fun everyIndexedAreaHasACompletePackAndThePriorityCountriesAreIncluded() {
        val rows = File(assets, "streets/index.tsv").readLines().filter { it.isNotBlank() }
        assertTrue(atlas.regions.map { it.code }.containsAll(priority))
        assertEquals(rows.size, atlas.regions.map { it.id }.toSet().size)
        assertEquals(rows.size, File(assets, "streets").listFiles()!!.count { it.extension == "mbz" })
        for (row in rows) {
            val fields = row.split('\t')
            val file = File(assets, "streets/${fields[0]}.mbz")
            val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
                "%02x".format(it)
            }
            assertEquals(file.name, fields[9], digest)
        }
    }

    @Test fun findAStreetByNameAndCityOrByNearbyLocation() = runBlocking {
        val result = atlas.search("Market Street, San Francisco", null).first()
        assertTrue(result.street)
        assertEquals("Market Street", result.name)
        assertEquals("San Francisco", atlas.near(result.point)?.city)
        assertEquals(result.point, atlas.search("market street", result.point).first().point)
        assertTrue(atlas.search("Market Street, Unknown", result.point).isEmpty())
    }

    @Test fun tennesseePacksIncludeStreetSearchAcrossTheState() = runBlocking {
        val areas = atlas.regions.filter { it.subdivision == "Tennessee" }
        assertEquals(14, areas.size)
        assertTrue(areas.all { it.code == "US" })
        val broadway = atlas.search("Broadway, Nashville", null).first()
        assertEquals("Broadway", broadway.name)
        assertEquals("Nashville", atlas.near(broadway.point)?.city)
        assertEquals("Beale Street", atlas.search("Beale Street, Memphis", null).first().name)
        assertEquals("Market Street", atlas.search("Market Street, Chattanooga", null).first().name)
    }

    private fun nearestStreet(area: StreetMap, location: GeoPoint): GeoPoint? {
        val lat = location.latitude * 100000
        val lon = location.longitude * 100000
        var best = 1200.0
        var result: GeoPoint? = null
        area.visible(lat-1350, lon-2400, lat+1350, lon+2400) { edge ->
            if (edge.rule.forward != 7 || edge.rule.backward != 7 ||
                edge.rule.kind != StreetRule.Kind.ROAD || area.barriers[edge.from].toInt() != 0) return@visible
            val xy = area.coords
            val p = GeoPoint(xy[2*edge.from] / 100000.0, xy[2*edge.from + 1] / 100000.0)
            val gap = location.distanceMetersTo(p)
            if (gap < best) {
                best = gap
                result = p
            }
        }
        return result
    }

    /** Used once to find a shared example, then always verifies the exact pins shipped in the APK. */
    private suspend fun verifyRegion(region: StreetAtlas.Region): Pair<List<GeoPoint>, List<String>> {
        val map = atlas.load(region)
        val graphs = TravelMode.entries.associateWith { map.graphFor(it) }
        val failed = ArrayList<String>()
        for (attempt in 0..20) {
            val example = region.example
            if (attempt > 0 && example.isNotEmpty()) break
            val spot = if (attempt < 6) region.center else region.center.destination(850.0, 59f * attempt)
            val heading = (attempt * 61f + 55f) % 360
            val a = example.firstOrNull() ?: nearestStreet(map, spot) ?: continue
            val b = example.lastOrNull() ?: nearestStreet(map, a.destination(550.0 + 100 * (attempt % 4), heading)) ?: continue
            if (a.distanceMetersTo(b) < 160 || !region.covers(a) || !region.covers(b)) continue
            val pins = listOf(a, b)
            try {
                val results = ArrayList<String>()
                for (mode in TravelMode.entries) {
                    val trip = graphs.getValue(mode).follow(RouteSettings(points = pins, travel = mode, speedKmh = mode.cruise))
                    check(trip.localStreets && trip.points.size >= 2 && trip.cues.none { it.estimated })
                    if (mode == TravelMode.DRIVE) check(trip.cues.none { it.path })
                    val motion = RouteMotion(trip)
                    check(motion.duration > 0 && motion.distance.isFinite())
                    check(motion.advance(motion.duration).distanceMetersTo(trip.points.last()) < 0.01)
                    results += listOf(region.id, region.code, mode.label, trip.points.size, motion.distance.roundToInt(),
                        motion.duration.roundToInt(), trip.cues.count { it.path }, trip.cues.count { it.waitSeconds > 0 },
                        trip.cues.count { it.limitKmh != null }, trip.snapMeters).joinToString(",")
                }
                return pins to results
            } catch (invalid: IllegalArgumentException) {
                failed.add(invalid.message.orEmpty())
            }
        }
        error("No complete example in ${region.id} · ${failed.take(3)}")
    }

    @Test fun routeAllTravelModesInsideEveryCity() = runBlocking {
        val root = File("build/reports/coverage/${System.getProperty("org.gradle.test.worker", "1")}").apply { mkdirs() }
        val examples = File(root, "examples.tsv").apply { writeText("") }
        val metrics = File(root, "routes.csv").apply {
            writeText("city,country,mode,vertices,metres,seconds,path_segments,stops,slowdowns,match_metres\n")
        }
        val failed = ArrayList<String>()
        for (region in atlas.regions) {
            try {
                val (pins, details) = verifyRegion(region)
                examples.appendText(region.id + "\t" + pins.joinToString("\t") { "${it.latitude}\t${it.longitude}" } + "\n")
                metrics.appendText(details.joinToString("\n", postfix = "\n"))
            } catch (error: Exception) {
                failed.add("${region.id} ${error.message}")
            }
        }
        assertTrue("Invalid coverage $failed", failed.isEmpty())
    }
}
