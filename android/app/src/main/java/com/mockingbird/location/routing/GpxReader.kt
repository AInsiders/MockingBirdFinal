package com.mockingbird.location.routing

import com.mockingbird.location.data.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.time.Instant
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** Import a single continuous GPX track or route. Never connect gaps between different tracks. */
object GpxReader {
    fun read(input: InputStream): RouteSettings {
        val buffer = ByteArrayOutputStream()
        val bytes = ByteArray(8192)
        while (true) {
            val size = input.read(bytes)
            if (size < 0) break
            require(buffer.size() + size <= 5_000_000) { "Choose a GPX file under 5 MB." }
            buffer.write(bytes, 0, size)
        }
        val xml = buffer.toString("UTF-8").removePrefix("\uFEFF")
        require(!xml.contains("<!DOCTYPE", ignoreCase = true) && !xml.contains("<!ENTITY", ignoreCase = true)) {
            "GPX documents must not contain external definitions."
        }
        val points = mutableListOf<GeoPoint>()
        val times = mutableListOf<Long?>()
        var segments = 0
        var open = false
        var readingTime = false
        val timeText = StringBuilder()
        val handler = object : DefaultHandler() {
            override fun startElement(uri: String, local: String, qName: String, values: Attributes) {
                when (local) {
                    "trkseg", "rte" -> {
                        segments++
                        require(segments == 1) { "Choose a single GPX segment to avoid jumps between tracks." }
                    }
                    "trkpt", "rtept" -> {
                        require(points.size < 20000) { "Choose a shorter track (20,000 points maximum)." }
                        val lat = values.getValue("lat")?.toDoubleOrNull()
                        val lon = values.getValue("lon")?.toDoubleOrNull()
                        require(lat != null && lat in -90.0..90.0 && lon != null && lon in -180.0..180.0) {
                            "GPX contains an invalid coordinate."
                        }
                        points += GeoPoint(lat, lon)
                        times.add(null)
                        open = true
                    }
                    "time" -> if (open) {
                        readingTime = true
                        timeText.setLength(0)
                    }
                }
            }

            override fun characters(chars: CharArray, start: Int, length: Int) {
                if (readingTime) timeText.append(chars, start, length)
            }

            override fun endElement(uri: String, local: String, qName: String) {
                when (local) {
                    "time" -> if (readingTime) {
                        times[times.lastIndex] = runCatching { Instant.parse(timeText.toString().trim()).toEpochMilli() }.getOrNull()
                        readingTime = false
                    }
                    "trkpt", "rtept" -> open = false
                }
            }
        }
        SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
            .parse(InputSource(StringReader(xml)), handler)
        require(points.size >= 2 && segments == 1) { "Choose a GPX route or track with at least two points." }
        val path = mutableListOf(points.first())
        val cues = mutableListOf<RouteCue>()
        var wait = 0.0
        for (i in 1..points.lastIndex) {
            val start = times[i - 1]
            val end = times[i]
            val seconds = if (start != null && end != null && end > start) (end - start) / 1000.0 else 0.0
            val meters = path.last().distanceMetersTo(points[i])
            if (meters < 0.1) {
                wait = (wait + seconds).coerceAtMost(3600.0)
                continue
            }
            val speed = if (seconds > 0) (meters * 3.6 / seconds).coerceIn(0.1, 120.0) else null
            if (speed != null || wait > 0) cues += RouteCue(path.lastIndex, wait, segmentKmh = speed)
            path += points[i]
            wait = 0.0
        }
        if (wait > 0) cues += RouteCue(path.lastIndex, wait)
        require(path.size >= 2) { "The track has no movement." }
        return RouteSettings(points = path, cues = cues, recorded = true)
    }
}
