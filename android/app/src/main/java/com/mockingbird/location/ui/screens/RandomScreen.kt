package com.mockingbird.location.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mockingbird.location.data.*
import com.mockingbird.location.ui.AppViewModel
import com.mockingbird.location.ui.components.TransportControls
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun RandomScreen(vm: AppViewModel) {
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val saved by vm.randomSettings.collectAsStateWithLifecycle()
    val fixed by vm.fixedSettings.collectAsStateWithLifecycle()
    val device = snapshot.report.point.takeIf { snapshot.report.state == FixState.REAL }
    val seed = saved.origin.takeIf { saved.selected } ?: device ?: fixed.point.takeIf { fixed.selected }
    val options = rememberSaveable(saved, saver = MotionOptions.saver) {
        MotionOptions().apply { if (saved.selected) load(saved) }
    }
    var lat by rememberSaveable(saved) { mutableStateOf(seed?.latitude) }
    var lon by rememberSaveable(saved) { mutableStateOf(seed?.longitude) }
    LaunchedEffect(seed) {
        if (lat == null && seed != null) {
            lat = seed.latitude
            lon = seed.longitude
        }
    }
    val active = snapshot.activeRandom.takeIf { snapshot.runningTool(SimulationMode.RANDOM) }
    val editable = !snapshot.runningTool(SimulationMode.RANDOM)
    val center = active?.origin ?: lat?.let { y -> lon?.let { x -> GeoPoint(y, x) } }
    val plan = active ?: center?.let(options::settings)
    val radius = plan?.radiusMeters ?: options.radius
    val showPlan = LocalShowPlan.current
    var measuring by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf("") }
    fun setCenter(point: GeoPoint) {
        lat = point.latitude
        lon = point.longitude
        error = ""
        measuring = false
        showPlan()
    }
    val scene = MapScene(
        center ?: worldCenter, if (center == null) 2.0 else mapZoom(center, radius * 1.8),
        markers = if (active == null && center != null) listOf("Wander" to center) else emptyList(),
        circles = if (center == null) emptyList() else listOf(Triple(center, radius, AREA_FILL)),
        search = editable && !measuring,
        select = if (!editable) null else { point ->
            if (measuring && center != null) {
                val distance = center.distanceMetersTo(point).roundToInt()
                if (distance >= 5) {
                    options.radius = distance.toDouble().coerceAtMost(WORLD_RADIUS_METERS)
                    error = ""
                } else error = "Choose an edge at least 5 m from the center."
            } else setCenter(point)
        }
    )
    if (choosing && editable) PointDialog(vm, "Choose center", center, true, { choosing = false }) { point, area ->
        if (area != null) options.load(area)
        setCenter(point)
        choosing = false
    }
    if (naming && editable && plan != null) SaveAreaDialog(vm, plan) { naming = false }
    ModeLayout(scene,
        if (active == null) "Random area" else if (active.walking) "Walking" else "Scattering",
        plan?.shortDescription() ?: "Choose a center on the map",
        openByDefault = true,
        quick = { LocationStatus(snapshot) },
        details = {
            if (editable) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!measuring, { measuring = false; error = ""; showPlan() }, label = { Text("Center") })
                    FilterChip(measuring, { measuring = true; error = ""; showPlan() },
                        enabled = center != null, label = { Text("Set edge") })
                    TextButton(onClick = { choosing = true }) { Text("Choose area") }
                }
                Text(when {
                    error.isNotEmpty() -> error
                    measuring -> "Tap the edge of the circle to set its radius."
                    radius >= WORLD_RADIUS_METERS -> "All locations on Earth are in range."
                    center == null -> "Tap the map, use GPS or open a saved area."
                    else -> "Tap to move the center · ${center.shortLabel()}"
                }, style = MaterialTheme.typography.bodyMedium,
                    color = if (error.isEmpty()) destinationColor else MaterialTheme.colorScheme.error)
                MotionControls(options, "Area radius") {
                    if (options.radius >= WORLD_RADIUS_METERS) {
                        measuring = false
                        if (center == null) setCenter(worldCenter)
                    }
                    error = ""
                    showPlan()
                }
            } else {
                TextButton(onClick = showPlan) { Text("Show whole area") }
            }
        },
        actions = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (editable) OutlinedButton(enabled = plan != null, modifier = Modifier.weight(1f),
                    onClick = { naming = true }) { Text("Save area") }
                Box(Modifier.weight(1f)) {
                    TransportControls(snapshot, SimulationMode.RANDOM, { plan?.let { vm.updateRandom(it) } },
                        vm::pause, vm::resume, vm::stop, startEnabled = plan != null)
                }
            }
        })
}

@Composable
private fun SaveAreaDialog(vm: AppViewModel, settings: RandomSettings, dismiss: () -> Unit) {
    val presets by vm.presets.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val used = presets.any { it.name.equals(name.trim(), ignoreCase = true) }
    AlertDialog(onDismissRequest = { if (!saving) dismiss() },
        title = { Text("Save area") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(settings.shortDescription(), color = destinationColor)
                Text(settings.origin.shortLabel(), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(name, { name = it.take(60) }, singleLine = true, enabled = !saving,
                    label = { Text("Area name") }, isError = used,
                    supportingText = { if (used) Text("Choose a different name.") })
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && !used && name.isNotBlank(), onClick = {
                saving = true
                scope.launch {
                    vm.saveArea(name.trim(), settings) {
                        Toast.makeText(context, "Area saved", Toast.LENGTH_SHORT).show()
                        dismiss()
                    }.join()
                    saving = false
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !saving) { Text("Cancel") } })
}
