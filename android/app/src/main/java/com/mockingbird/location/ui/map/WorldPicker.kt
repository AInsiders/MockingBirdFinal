package com.mockingbird.location.ui.map

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.cameraPoint
import com.mockingbird.location.ui.components.LocalSimulation
import com.mockingbird.location.map.WorldPlace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.log2

@Composable
fun WorldPicker(
    onDismiss: () -> Unit,
    initial: GeoPoint? = null,
    action: String = "Use point",
    onChoose: (GeoPoint) -> Unit
) {
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val focus = LocalFocusManager.current
            val places = rememberPlaces()
            val coverage = LocalStreetAtlas.current
            val snapshot = LocalSimulation.current
            var query by rememberSaveable { mutableStateOf("") }
            var name by rememberSaveable { mutableStateOf("") }
            var lat by rememberSaveable { mutableStateOf(initial?.latitude) }
            var lon by rememberSaveable { mutableStateOf(initial?.longitude) }
            val chosen = lat?.let { a -> lon?.let { b -> GeoPoint(a, b) } }
            var centerLat by rememberSaveable { mutableDoubleStateOf(0.0) }
            var centerLon by rememberSaveable { mutableDoubleStateOf(0.0) }
            var zoom by rememberSaveable { mutableDoubleStateOf(0.0) }
            var revision by remember { mutableIntStateOf(0) }
            val searchCenter = chosen ?: snapshot.cameraPoint
            val localCity = searchCenter?.let { coverage?.near(it) }
            var searching by remember { mutableStateOf(false) }
            val results by produceState(emptyList<WorldPlace>(), query, places, localCity) {
                value = emptyList()
                val text = query.trim()
                searching = text.isNotBlank()
                if (text.isNotBlank() && places != null) {
                    val cities = withContext(Dispatchers.Default) { places.search(text) }
                    value = cities
                    if (text.length >= 2 && coverage != null && (localCity != null || ',' in text)) {
                        kotlinx.coroutines.delay(180)
                        val roads = try { coverage.search(text, searchCenter) }
                        catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                        catch (_: java.io.IOException) { emptyList() }
                        catch (_: IllegalArgumentException) { emptyList() }
                        val exact = cities.takeWhile { it.name.equals(text.substringBefore(',').trim(), true) }
                        value = exact + roads + cities.drop(exact.size)
                    }
                    searching = false
                }
            }
            fun select(place: WorldPlace) {
                focus.clearFocus()
                query = ""
                name = place.name
                lat = place.point.latitude
                lon = place.point.longitude
                centerLat = place.point.latitude
                centerLon = place.point.longitude
                zoom = when {
                    place.street -> 18.0
                    place.countryLabel -> (place.zoom + 2.0).coerceIn(3.5, 9.0)
                    place.regionType != null -> (place.zoom + 2.0).coerceAtMost(8.0)
                    coverage?.near(place.point) != null -> 14.5
                    else -> 10.0
                }
                revision++
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 1080.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Text("Offline world", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    com.mockingbird.location.ui.components.LocationIndicator()
                }
                OutlinedTextField(query, { query = it.take(100) }, singleLine = true,
                    modifier = Modifier.widthIn(max = 1080.dp).fillMaxWidth().padding(bottom = 10.dp),
                    shape = RoundedCornerShape(24.dp),
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    placeholder = { Text(if (localCity != null && zoom > 0.0) "Place or street in ${localCity.city}"
                        else "Search cities, states or countries") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { results.firstOrNull()?.let(::select) }),
                    trailingIcon = if (query.isEmpty()) null else {
                        { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear search") } }
                    })
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val worldZoom = log2(constraints.maxWidth.coerceAtLeast(256) / 256.0).coerceAtLeast(1.0)
                    val showRegions = maxHeight > maxWidth + 116.dp && zoom == 0.0 && query.isBlank()
                    val mapArea = if (showRegions) Modifier.fillMaxWidth().aspectRatio(1f) else Modifier.fillMaxSize()
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
                    OsmMap(mapArea, GeoPoint(centerLat, centerLon),
                        zoom = zoom.takeIf { it > 0 } ?: worldZoom, atlas = true, cameraRevision = revision,
                        live = snapshot.cameraPoint, indicator = snapshot.report.state,
                        onRecenter = snapshot.cameraPoint?.let { current ->
                            {
                                centerLat = current.latitude
                                centerLon = current.longitude
                                zoom = 12.0
                                revision += 1
                            }
                        },
                        markers = chosen?.let { listOf("Selection" to it) }.orEmpty(),
                        resetView = { centerLat = 0.0; centerLon = 0.0; zoom = 0.0; revision++ },
                        onMapClick = { point ->
                            focus.clearFocus()
                            query = ""
                            name = ""
                            lat = point.latitude
                            lon = point.longitude
                        })
                    if (showRegions) {
                        Column {
                            val continents = listOf(
                                Triple("N. America", GeoPoint(44.0, -100.0), 2.0),
                                Triple("S. America", GeoPoint(-17.0, -59.0), 2.0),
                                Triple("Europe", GeoPoint(51.0, 15.0), 2.65),
                                Triple("Africa", GeoPoint(2.0, 19.0), 2.0),
                                Triple("Asia", GeoPoint(33.0, 96.0), 1.65),
                                Triple("Oceania", GeoPoint(-24.0, 145.0), 2.15)
                            )
                            continents.chunked(3).forEach { row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    row.forEach { (label, region, extra) ->
                                        FilledTonalButton(modifier = Modifier.weight(1f), onClick = {
                                            centerLat = region.latitude
                                            centerLon = region.longitude
                                            zoom = worldZoom + extra
                                            revision++
                                        }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
                                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    }
                    if (query.isNotBlank()) {
                        Surface(Modifier.align(Alignment.TopCenter).widthIn(max = 1080.dp).fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(22.dp), shadowElevation = 6.dp) {
                            LazyColumn {
                                if (results.isEmpty()) item {
                                    Text(if (searching || places == null) "Searching offline…" else "No match. Try a city, state, or a street with its city.",
                                        Modifier.padding(18.dp), style = MaterialTheme.typography.bodyMedium)
                                }
                                items(results) { place ->
                                    Surface(onClick = { select(place) }, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                        Row(Modifier.fillMaxWidth().padding(14.dp),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            verticalAlignment = Alignment.CenterVertically) {
                                            Icon(if (place.countryLabel || place.regionType != null) Icons.Default.Public else Icons.Default.Place, null,
                                                tint = MaterialTheme.colorScheme.primary)
                                            Column(Modifier.weight(1f)) {
                                                Text(place.name, style = MaterialTheme.typography.titleMedium)
                                                val description = when {
                                                    place.countryLabel -> "Country or territory"
                                                    place.regionType != null -> "${place.regionType} · ${place.country}"
                                                    place.subdivision.isNotEmpty() && !place.subdivision.equals(place.name, true) ->
                                                        "${place.subdivision} · ${place.country}"
                                                    else -> place.country
                                                }
                                                Text(description,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                if (!place.street && !place.countryLabel && place.regionType == null && coverage?.near(place.point) != null) {
                                                    Text("Streets and trails", style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.primary)
                                                }
                                            }
                                            Text("%.2f, %.2f".format(place.point.latitude, place.point.longitude),
                                                style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (query.isBlank()) Row(Modifier.widthIn(max = 1080.dp).fillMaxWidth().padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(name.ifBlank { if (chosen == null) "Tap to place a pin" else "Selected point" },
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text(chosen?.let { "%.5f, %.5f".format(it.latitude, it.longitude) } ?: "City, region or street and city",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(enabled = chosen != null, onClick = { chosen?.let(onChoose) }) { Text(action) }
                }
            }
        }
    }
}
