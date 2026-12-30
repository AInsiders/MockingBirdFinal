package com.mockingbird.location.routing

import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.map.PlaceIndex
import com.mockingbird.location.map.WorldPlace
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The small coverage index is always available. Only the current area is decompressed. */
class StreetAtlas(private val open: (String) -> InputStream) {
    data class Region(
        val id: String, val city: String, val code: String, val center: GeoPoint, val halfWidth: Int,
        val sections: Int, val date: String, val example: List<GeoPoint>, val subdivision: String = ""
    ) {
        private val dy = halfWidth / 111195.0
        private val dx = dy / cos(Math.toRadians(center.latitude))
        fun covers(point: GeoPoint) = abs(point.latitude - center.latitude) < dy &&
            abs(point.longitude - center.longitude) < dx
        val country: String get() = java.util.Locale.Builder().setRegion(code).build().getDisplayCountry(java.util.Locale.ENGLISH)
    }

    val regions: List<Region> = open("streets/index.tsv").bufferedReader().useLines { rows ->
        rows.filter { it.isNotBlank() }.map { row ->
            val cells = row.trimStart('\uFEFF').split('\t')
            val pins = if (cells.size < 16 || cells[12].isBlank()) emptyList() else listOf(
                GeoPoint(cells[12].toDouble(), cells[13].toDouble()), GeoPoint(cells[14].toDouble(), cells[15].toDouble())
            )
            Region(cells[0], cells[1], cells[2], GeoPoint(cells[3].toDouble(), cells[4].toDouble()),
                cells[5].toInt(), cells[7].toInt(), cells[8], pins, cells.getOrNull(16).orEmpty())
        }.toList().sortedBy { it.city }
    }

    fun near(point: GeoPoint): Region? = regions.asSequence().filter { it.covers(point) }
        .minByOrNull { it.center.distanceMetersTo(point) }
    fun contains(points: List<GeoPoint>): Region? = regions.firstOrNull { region -> points.all(region::covers) }

    suspend fun search(query: String, location: GeoPoint?): List<WorldPlace> = withContext(Dispatchers.Default) {
        val street = query.substringBeforeLast(',').trim()
        if (street.length < 2) return@withContext emptyList()
        val key = PlaceIndex.normalize(query.substringAfterLast(',', ""))
        val area = if (key.isBlank()) location?.let(::near) else regions.firstOrNull {
            PlaceIndex.normalize(it.city) == key || it.id.equals(key, true)
        }
        if (area == null) return@withContext emptyList()
        val near = location?.takeIf(area::covers) ?: area.center
        load(area).searchNames(street, near).map { (name, point) ->
            WorldPlace(name, "Street · ${area.city}", area.code, point, false, 18, name, "", street = true)
        }
    }

    private val mutex = Mutex()
    private var cache: Pair<Region, StreetMap>? = null

    suspend fun load(region: Region): StreetMap = withContext(Dispatchers.Default) {
        mutex.withLock {
            cache?.takeIf { it.first == region }?.let { return@withLock it.second }
            cache = null
            val map = open("streets/${region.id}.mbz").use(StreetMap::readPacked)
            cache = region to map
            map
        }
    }
}
