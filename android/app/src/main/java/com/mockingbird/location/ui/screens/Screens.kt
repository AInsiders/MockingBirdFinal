package com.mockingbird.location.ui.screens

import android.content.Intent
import androidx.core.net.toUri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mockingbird.location.data.FixedSettings
import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.JoystickSettings
import com.mockingbird.location.ui.AppViewModel
import com.mockingbird.location.ui.components.CoordFields
import com.mockingbird.location.ui.components.coordinateText
import com.mockingbird.location.ui.components.LabeledSlider
import com.mockingbird.location.ui.components.StatusBanner
import com.mockingbird.location.ui.components.LocationIndicator
import com.mockingbird.location.ui.components.TransportControls
import com.mockingbird.location.ui.components.parseCoord
import com.mockingbird.location.data.settings

@Composable
internal fun LocationStatus(snapshot: com.mockingbird.location.data.SimulationSnapshot) {
    if (!snapshot.mockProviderReady || snapshot.runState != com.mockingbird.location.data.RunState.STOPPED ||
        snapshot.message !in listOf("Idle", "Stopped") || !com.mockingbird.location.ui.components.hasLocationAccess()) {
        StatusBanner(snapshot)
    }
}

@Composable
internal fun PointMode(vm: AppViewModel, mode: String) {
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val fixed by vm.fixedSettings.collectAsStateWithLifecycle()
    val joystick by vm.joystickSettings.collectAsStateWithLifecycle()
    val showPlan = LocalShowPlan.current
    val saved = when (mode) {
        "joystick" -> joystick.start.takeIf { joystick.selected }
        else -> fixed.point.takeIf { fixed.selected }
    }
    val device = snapshot.report.point.takeIf { snapshot.report.state == com.mockingbird.location.data.FixState.REAL }
    val initial = saved ?: (device ?: fixed.point.takeIf { fixed.selected }).takeUnless { mode == "fixed" }
    val context = LocalContext.current
    var overlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(context) {
        overlay = Settings.canDrawOverlays(context)
        onPauseOrDispose { }
    }
    var lat by rememberSaveable(saved) { mutableStateOf(initial?.latitude?.coordinateText().orEmpty()) }
    var lon by rememberSaveable(saved) { mutableStateOf(initial?.longitude?.coordinateText().orEmpty()) }
    androidx.compose.runtime.LaunchedEffect(initial) {
        if (initial != null && lat.isBlank() && lon.isBlank()) {
            lat = initial.latitude.coordinateText()
            lon = initial.longitude.coordinateText()
        }
    }
    var speed by rememberSaveable(joystick) { mutableFloatStateOf(joystick.speedKmh) }
    val milliseconds = fixed.updateIntervalMs
    var interval by rememberSaveable(milliseconds) { mutableFloatStateOf(milliseconds / 1000f) }
    var radio by rememberSaveable { mutableStateOf(false) }
    var horizontal by rememberSaveable(fixed) { mutableFloatStateOf(fixed.point.accuracy.coerceIn(1f, 500f)) }
    var altitude by rememberSaveable(fixed) { mutableFloatStateOf(fixed.point.altitude.toFloat().coerceIn(-500f, 9000f)) }
    var course by rememberSaveable(fixed) { mutableFloatStateOf(fixed.point.bearing.coerceIn(0f, 359f)) }
    fun reportedPoint(point: GeoPoint) = if (mode != "fixed") point else point.copy(
        accuracy = horizontal, altitude = altitude.toDouble(), bearing = course, speedMps = 0f)
    val point = coordinates(lat, lon)?.let(::reportedPoint)
    val stopped = snapshot.runState == com.mockingbird.location.data.RunState.STOPPED
    val live = snapshot.current?.takeUnless { stopped }
    val activeHere = snapshot.mode.name.lowercase() == mode
    val origin = point ?: initial ?: device ?: worldCenter
    val missingOverlay = mode == "joystick" && !overlay
    val title = when (mode) {
        "joystick" -> "Joystick · ${speed.toInt()} km/h"
        else -> if (point == null && stopped) "Choose a fixed location" else "Fixed target"
    }
    val nearbyStreets = com.mockingbird.location.ui.map.LocalStreets.current?.covers(origin) == true || vm.atlas.near(origin) != null
    val mapCenter = if (activeHere && snapshot.activatedZone != null) live ?: origin else origin
    val scene = MapScene(
        center = mapCenter,
        zoom = if (mapCenter == worldCenter && point == null) 2.0 else when (mode) {
            "joystick" -> if (nearbyStreets) 18.0 else 15.0
            else -> if (nearbyStreets) 17.0 else 10.5
        },
        markers = if (point != null && (!activeHere || live == null)) listOf("Origin" to origin) else emptyList(),
        select = if (!stopped) null else { value ->
            lat = value.latitude.coordinateText()
            lon = value.longitude.coordinateText()
            if (mode == "fixed") vm.updateFixed(FixedSettings(reportedPoint(value), (interval * 1000).toLong().coerceAtLeast(200)))
        }
    )
    ModeLayout(scene, title, when {
        !stopped -> "Stop simulation to edit"
        point == null && lat.isBlank() && lon.isBlank() -> "Tap the map or search World"
        point == null -> "Check coordinates"
        else -> "%.5f, %.5f".format(origin.latitude, origin.longitude)
    }, quick = {
        LocationStatus(snapshot)
        if (missingOverlay) TextButton(onClick = {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
            try { context.startActivity(intent) }
            catch (_: android.content.ActivityNotFoundException) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }) { Text("Allow the joystick to appear over other apps") }
    }, details = {
        if (stopped) {
            if (mode == "joystick") {
                LabeledSlider("Maximum speed", speed, 1f..80f, { speed = it }, "${speed.toInt()} km/h")
                Text("Drag the top strip to move the pad. Release the knob to stop moving.")
            } else {
                AreaSlider("Update interval", interval, 0.2f..5f, "s") { interval = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("GPS details", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { radio = !radio }) {
                        Text(if (radio) "Hide" else "±${horizontal.toInt()} m · ${altitude.toInt()} m · ${course.toInt()}°")
                    }
                }
                if (radio) {
                    AreaSlider("Accuracy", horizontal, 1f..500f, "m") { horizontal = it }
                    AreaSlider("Altitude", altitude, -500f..9000f, "m") { altitude = it }
                    AreaSlider("Bearing", course, 0f..359f, "°") { course = it }
                    Text("Accuracy changes the reported uncertainty. It leaves the pin in place.",
                        style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { horizontal = 3f; altitude = 0f; course = 0f }) { Text("Reset GPS details") }
                }
            }
            if (point != null) TextButton(onClick = showPlan) { Text("Show target on map") }
            CoordFields(lat, lon, { lat = it; showPlan() }, { lon = it; showPlan() }, if (mode == "fixed") "Coordinates" else "Start point")
            Text("Tap the map, search the world or enter coordinates.", style = MaterialTheme.typography.bodyMedium)
        }
    }, actions = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (stopped) androidx.compose.material3.OutlinedButton(enabled = point != null, onClick = {
                if (point != null) {
                    vm.savePreset("Pin ${"%.4f".format(point.latitude)}, ${"%.4f".format(point.longitude)}", point) {
                        android.widget.Toast.makeText(context, "Pin saved to Presets", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }) { Text("Save pin") }
            androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                TransportControls(snapshot, onStart = {
                    if (point != null) {
                        val ms = (interval * 1000).toLong().coerceAtLeast(200)
                        when (mode) {
                            "joystick" -> vm.updateJoystick(JoystickSettings(point, speed, joystick.updateIntervalMs))
                            else -> vm.updateFixed(FixedSettings(point, ms), run = true)
                        }
                    }
                }, vm::pause, vm::resume, vm::stop, startEnabled = !missingOverlay && point != null)
            }
        }
    })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetsScreen(vm: AppViewModel, onLoaded: (String) -> Unit, onBack: () -> Unit) {
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val stopped = snapshot.runState == com.mockingbird.location.data.RunState.STOPPED
    val presets by vm.presets.collectAsStateWithLifecycle()
    val zones by vm.zones.collectAsStateWithLifecycle()
    var removePin by remember { mutableStateOf<String?>(null) }
    var removeRoute by remember { mutableStateOf<String?>(null) }
    val routes by vm.routePresets.collectAsStateWithLifecycle()
    if (removePin != null || removeRoute != null) {
        val used = removeRoute != null && zones.any { it.action?.routeId == removeRoute }
        fun cancel() { removePin = null; removeRoute = null }
        androidx.compose.material3.AlertDialog(onDismissRequest = ::cancel,
            title = { Text(if (used) "Route used by a zone" else "Delete this preset?") },
            text = { Text(if (used) "Choose a different route for that zone before deleting this one."
                else "This removes the saved preset from this device.") },
            confirmButton = {
                if (!used) TextButton(onClick = {
                    removeRoute?.let(vm::deleteRoutePreset)
                    removePin?.let(vm::deletePreset)
                    cancel()
                }) { Text("Delete") }
            }, dismissButton = { TextButton(onClick = ::cancel) { Text(if (used) "Close" else "Cancel") } })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Presets") }, actions = { LocationIndicator() },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(if (stopped) "Select a preset to open it on the map." else "Stop simulation to change presets.", style = MaterialTheme.typography.bodyMedium)
            Text("Pins and areas", style = MaterialTheme.typography.titleLarge)
            if (presets.isEmpty()) Text("No saved pins or areas yet.")
            presets.forEach { p ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(modifier = Modifier.weight(1f).clickable(enabled = stopped) {
                        if (p.area != null) {
                            vm.updateRandom(p.area, run = false)
                            onLoaded("random")
                        } else {
                            vm.updateFixed(vm.fixedSettings.value.copy(point = p.point))
                            onLoaded("fixed")
                        }
                    }) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        p.area?.let { Text(it.shortDescription(), color = MaterialTheme.colorScheme.primary) }
                        Text(
                            "${"%.6f".format(p.point.latitude)}, ${"%.6f".format(p.point.longitude)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    TextButton(enabled = stopped, onClick = { removePin = p.id }) { Text("Delete") }
                }
                HorizontalDivider()
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text("Routes", style = MaterialTheme.typography.titleLarge)
            if (routes.isEmpty()) Text("No route presets yet.")
            routes.forEach { r ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(modifier = Modifier.weight(1f).clickable(enabled = stopped) {
                        vm.routeDraft.value = r.settings()
                        vm.updateRoute(r.settings())
                        onLoaded("route")
                    }) {
                        Text(r.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${r.points.size} points · " + when {
                                r.playback?.localStreets == true -> "local streets"
                                r.playback?.offlineRoads == true -> "offline roads"
                                r.playback?.recorded == true -> "GPX"
                                r.roadFollowed -> "saved roads"
                                else -> "manual"
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    TextButton(enabled = stopped, onClick = { removeRoute = r.id }) { Text("Delete") }
                }
                HorizontalDivider()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapsScreen(vm: AppViewModel, onPlan: (GeoPoint) -> Unit, onBack: () -> Unit) {
    val streets by vm.streets.collectAsStateWithLifecycle()
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    var remove by remember { mutableStateOf(false) }
    var localNotice by remember { mutableStateOf("") }
    var showCoverage by rememberSaveable { mutableStateOf(false) }
    if (showCoverage) CoverageDialog(vm, { showCoverage = false },
        if (snapshot.runState == com.mockingbird.location.data.RunState.STOPPED) onPlan else null)
    var message by remember { mutableStateOf("Local archives add detail wherever they have coverage.") }
    var archives by remember { mutableStateOf(vm.listArchives()) }
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    val streetPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            localNotice = "Indexing local streets…"
            scope.launch {
                try {
                    vm.importStreets(uri)
                    localNotice = "Street data is ready."
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    localNotice = if (error is IllegalArgumentException) error.message.orEmpty()
                        else "Cannot read this area. Choose an uncompressed .osm XML file."
                } finally { importing = false }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importing = true
            scope.launch {
                try {
                    val file = vm.importArchive(uri)
                    archives = vm.listArchives()
                    message = "Imported ${file.name}"
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    message = error.message ?: "Could not read this archive."
                } finally { importing = false }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Offline maps") }, actions = { LocationIndicator() },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("World map included", style = MaterialTheme.typography.titleLarge)
            Text("Browse countries, 34,319 cities, lakes and major roads without a connection. Use the World button on any editable map.")
            val regions = vm.atlas.regions
            Text("Streets and trails", style = MaterialTheme.typography.titleLarge)
            Text("${regions.size} built-in areas in ${regions.distinctBy { it.code }.size} countries. Zoom in to see street names, dotted paths and mint cycleways.")
            androidx.compose.material3.FilledTonalButton(onClick = { showCoverage = true },
                modifier = Modifier.fillMaxWidth()) { Text("Browse included areas") }
            Text("Building outlines are bundled for San Francisco and appear when zoomed in. Other areas show streets or the world overview. Satellite imagery is not bundled. Import your own licensed offline tiles for imagery. For exact playback, draw a path or open a local GPX file.")
            Text("Street data © OpenStreetMap contributors · ODbL 1.0 · openstreetmap.org/copyright. Extracts from BBBike and Geofabrik, processed for offline simulation.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Map and roads adapted from Natural Earth (public domain). City names and coordinates adapted from GeoNames, geonames.org, CC BY 4.0. Search, labels and road estimates are processed locally.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("creativecommons.org/licenses/by/4.0/", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Text("Optional local files", style = MaterialTheme.typography.titleLarge)
            Text("Add one .osm XML area up to 16 MB. It takes priority over bundled streets inside its bounds.",
                style = MaterialTheme.typography.bodyMedium)
            streets?.let { area ->
                Text("${area.edges.size} street sections · ${area.controlCount} controls",
                    color = MaterialTheme.colorScheme.primary)
                Text("Around ${"%.4f, %.4f".format(area.center.latitude, area.center.longitude)}. Starting a new route replaces the current draft.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.FilledTonalButton(
                        enabled = snapshot.runState == com.mockingbird.location.data.RunState.STOPPED && !importing,
                        onClick = { onPlan(area.center) }) { Text("New route here") }
                    TextButton(enabled = !importing, onClick = { remove = true }) { Text("Remove") }
                }
                if (remove) androidx.compose.material3.AlertDialog(onDismissRequest = { remove = false },
                    title = { Text("Remove local streets?") },
                    text = { Text("Saved routes keep their path and stops.") },
                    confirmButton = { TextButton(onClick = {
                        remove = false
                        scope.launch { vm.removeStreets(); localNotice = "" }
                    }) { Text("Remove") } },
                    dismissButton = { TextButton(onClick = { remove = false }) { Text("Cancel") } })
            }
            TextButton(enabled = !importing, onClick = { streetPicker.launch(arrayOf("*/*")) }) {
                Text(if (streets == null) "Import streets (.osm)" else "Replace street area")
            }
            if (localNotice.isNotBlank()) Text(localNotice)
            Text("© OpenStreetMap contributors · ODbL · openstreetmap.org/copyright",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            Text("Import archive", style = MaterialTheme.typography.titleLarge)
            TextButton(enabled = !importing, onClick = {
                picker.launch(arrayOf("*/*"))
            }) { Text(if (importing) "Importing…" else "Import MBTiles / ZIP") }
            Text(message)
            archives.forEach { file ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(file.name, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        vm.deleteArchive(file)
                        archives = vm.listArchives()
                    }) { Text("Delete") }
                }
            }
        }
    }
}
