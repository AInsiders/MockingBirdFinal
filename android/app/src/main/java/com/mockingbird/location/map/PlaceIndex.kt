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
    val street: Boolean = false,
    val subdivision: String = "",
    val subdivisionCode: String = "",
    val regionType: String? = null
)

/** Rows are ordered by label importance and city population by the atlas builder. */
class PlaceIndex private constructor(places: List<WorldPlace>) {
    private val countries = places.filter { it.countryLabel }
    private val regions = places.filter { it.regionType != null }
    private val cities = places.filter { !it.countryLabel && it.regionType == null }
    private val bands = cities.groupBy { (it.point.latitude + 90).toInt() }
    private val capitalsAndCities = cities.filter { it.zoom < 9 }
    private val searchOrder = countries + capitalsAndCities + regions + cities.filter { it.zoom >= 9 }

    fun visible(south: Double, north: Double, zoom: Double): Sequence<WorldPlace> {
        val settlements = when {
            zoom < 4 -> emptySequence()
            zoom < 9 -> capitalsAndCities.asSequence()
            else -> ((south + 90).toInt()..(north + 90).toInt()).asSequence().flatMap { bands[it].orEmpty() }
        }
        val countryLabels = if (zoom < 6.0) countries.asSequence() else emptySequence()
        val regionLabels = if (zoom in 4.0..<9.0) regions.asSequence() else emptySequence()
        val labels = countryLabels + regionLabels + settlements
        return labels.filter { it.zoom <= zoom + 0.3 && it.point.latitude in south..north }
    }

    fun search(query: String, count: Int = 8): List<WorldPlace> {
        val terms = query.split(',').map(::normalize)
        val key = terms.first()
        if (key.isEmpty()) return emptyList()
        val qualifiers = terms.drop(1).filter(String::isNotEmpty)
        val exact = ArrayList<WorldPlace>()
        val prefix = ArrayList<WorldPlace>()
        val other = ArrayList<WorldPlace>()
        for (place in searchOrder) {
            val matches = when {
                key == place.primary || key == place.alternate ||
                    (place.countryLabel && key.length == 2 && place.code.equals(key, true)) -> exact
                prefix.size < count && (place.primary.startsWith(key) || place.alternate.startsWith(key)) -> prefix
                other.size < count && key.length > 2 && (place.primary.contains(key) || place.alternate.contains(key)) -> other
                else -> continue
            }
            if (qualifiers.all { place.matchesArea(it) }) matches.add(place)
            if (exact.size >= count) break
        }
        return (exact + prefix + other).take(count)
    }

    private fun WorldPlace.matchesArea(term: String): Boolean =
        code.equals(term, true) || subdivisionCode.equals(term, true) ||
            (code == "US" && term == "usa") ||
            (term.length >= 3 && (normalize(country).startsWith(term) || normalize(subdivision).startsWith(term)))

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
                    normalize(parts[1]), normalize(parts[2]),
                    subdivision = parts.getOrNull(8).orEmpty().let { names.getOrPut(it) { it } },
                    subdivisionCode = parts.getOrNull(9).orEmpty().let { names.getOrPut(it) { it } },
                    regionType = if (parts[0] == "R") parts.getOrNull(10)?.ifBlank { "Region" } ?: "Region" else null)
            }.toList())
        }
    }
}
