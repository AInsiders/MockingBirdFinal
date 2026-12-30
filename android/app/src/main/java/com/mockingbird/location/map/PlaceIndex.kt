package com.mockingbird.location.map

import com.mockingbird.location.data.GeoPoint
import java.io.InputStream
import java.text.Normalizer
import java.util.zip.GZIPInputStream

data class WorldPlace(
    val name: String,
    val country: String,
    val code: String,
    val point: GeoPoint,
    val countryLabel: Boolean,
    val zoom: Int,
    internal val primary: String,
    internal val alternate: String,
    val street: Boolean = false
)

/** Rows are ordered by label importance and city population by the atlas builder. */
class PlaceIndex private constructor(private val places: List<WorldPlace>) {
    private val bands = places.groupBy { (it.point.latitude + 90).toInt() }
    private val regions = places.filter { it.countryLabel }
    private val capitalsAndCities = places.filter { !it.countryLabel && it.zoom < 9 }

    fun visible(south: Double, north: Double, zoom: Double): Sequence<WorldPlace> {
        val cities = when {
            zoom < 4 -> emptySequence()
            zoom < 9 -> capitalsAndCities.asSequence()
            else -> ((south + 90).toInt()..(north + 90).toInt()).asSequence().flatMap { bands[it].orEmpty() }
        }
        val labels = if (zoom < 7.0) regions.asSequence() + cities else cities
        return labels.filter { it.zoom <= zoom + 0.3 && it.point.latitude in south..north }
    }

    fun search(query: String, count: Int = 8): List<WorldPlace> {
        val key = normalize(query.substringBefore(','))
        if (key.isEmpty()) return emptyList()
        val region = normalize(query.substringAfter(',', ""))
        val exact = ArrayList<WorldPlace>()
        val prefix = ArrayList<WorldPlace>()
        val other = ArrayList<WorldPlace>()
        for (place in places) {
            if (region.isNotEmpty() && !place.code.equals(region, true) &&
                !place.country.startsWith(region, true)) continue
            when {
                key == place.primary || key == place.alternate ||
                    (place.countryLabel && key.length == 2 && place.code.equals(key, true)) -> exact.add(place)
                prefix.size < count && (place.primary.startsWith(key) || place.alternate.startsWith(key)) -> prefix.add(place)
                other.size < count && key.length > 2 && (place.primary.contains(key) || place.alternate.contains(key)) -> other.add(place)
            }
            if (exact.size >= count) break
        }
        return (exact + prefix + other).take(count)
    }

    companion object {
        fun empty() = PlaceIndex(emptyList())
        private val marks = Regex("\\p{M}+")
        internal fun normalize(value: String) = Normalizer.normalize(value.trim().lowercase(), Normalizer.Form.NFD)
            .replace(marks, "")

        fun read(input: InputStream): PlaceIndex = GZIPInputStream(input).bufferedReader().useLines { rows ->
            val names = HashMap<String, String>()
            PlaceIndex(rows.map { line ->
                val parts = line.split('\t')
                WorldPlace(parts[1], names.getOrPut(parts[4]) { parts[4] }, parts[3],
                    GeoPoint(parts[5].toDouble(), parts[6].toDouble()), parts[0] == "C", parts[7].toInt(),
                    normalize(parts[1]), normalize(parts[2]))
            }.toList())
        }
    }
}
