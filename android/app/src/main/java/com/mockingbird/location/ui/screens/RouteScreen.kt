package com.mockingbird.location.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mockingbird.location.data.*
import com.mockingbird.location.routing.*
import com.mockingbird.location.ui.AppViewModel
import com.mockingbird.location.ui.components.*
import kotlinx.coroutines.*
import kotlin.math.ceil
import kotlin.math.roundToInt

private enum class Tool(val title: String, val hint: String) {
    START("From", "Tap the map to set your departure."),
    END("To", "Tap the map to set your destination."),
    VIA("Via", "Tap to add a waypoint before the destination."),
    STOP("Stop", "Tap near the path to add a timed stop."),
    SLOW("Slow", "Tap near the path to slow down at that point.")
}

private fun newTrip(seed: GeoPoint) = RouteSettings(points = listOf(seed, seed))

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RouteScreen(vm: AppViewModel) {
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val streets by vm.streets.collectAsStateWithLifecycle()
    val stored by vm.routeSettings.collectAsStateWithLifecycle()
    val draft by vm.routeDraft.collectAsStateWithLifecycle()
    val fixed by vm.fixedSettings.collectAsStateWithLifecycle()
    val seed = snapshot.report.point.takeIf { snapshot.report.state == FixState.REAL }
        ?: fixed.point.takeIf { fixed.selected }
    val plan = snapshot.activeRoute.takeIf { snapshot.runningTool(SimulationMode.ROUTE) } ?: draft ?: stored.takeIf { it.points.size >= 2 } ?: newTrip(seed ?: worldCenter)
    val path = plan.points
    val custom = streets?.let { area -> path.all(area::covers) } == true
    val region = remember(path) { if (path.size <= 16) vm.atlas.contains(path) else null }
    val local = custom || region != null
    val start = path.first()
    val end = path.last()
    val editable = !snapshot.runningTool(SimulationMode.ROUTE)
    val locked = plan.useOnlineRoadFollow || plan.recorded || plan.offlineRoads
    val needsRoute = !locked && !plan.drawDirect
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val showPlan = LocalShowPlan.current
    var tool by rememberSaveable { mutableStateOf(if (start == end && start != worldCenter) Tool.END else Tool.START) }
    val unplaced = seed == null && start == worldCenter && start == end && path.size == 2 && draft == null
    var stopSeconds by rememberSaveable { mutableFloatStateOf(8f) }
    var slowKmh by rememberSaveable { mutableFloatStateOf(10f) }
    var busy by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf<TravelMode?>(null) }
    var feedback by remember { mutableStateOf("") }
    var dialog by rememberSaveable { mutableStateOf(false) }
    var showCoverage by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var routeName by rememberSaveable { mutableStateOf("") }
    val undo = remember { mutableStateListOf<RouteSettings>() }
    fun replace(next: RouteSettings) {
        showPlan()
        if (undo.size == 12) undo.removeAt(0)
        undo.add(plan)
        vm.routeDraft.value = next
        feedback = ""
    }
    fun findRoute(request: RouteSettings, keepMarks: Boolean = false) {
        if (busy || !editable) return
        busy = true
        finding = request.travel
        feedback = ""
        scope.launch {
            try {
                val found = vm.offlineRoads(request)
                val updated = if (keepMarks) withContext(Dispatchers.Default) { found.recoverMarks(plan) } else found
                replace(updated)
                tool = Tool.STOP
                val lost = if (keepMarks) plan.cues.count { it.userPlaced } - updated.cues.count { it.userPlaced } else 0
                if (lost > 0) feedback = "$lost manual stops or slowdowns were away from this path. Undo restores them."
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: IllegalArgumentException) {
                feedback = error.message ?: "Move your pins closer to a connected street or path."
            } catch (_: java.io.IOException) {
                feedback = "Could not open the bundled street data."
            } finally {
                busy = false
                finding = null
            }
        }
    }
    fun changeTravel(travel: TravelMode) {
        if (travel == plan.travel || busy) return
        val source = if (plan.offlineRoads) plan.returnToPins() else plan
        val next = source.copy(travel = travel, speedKmh = travel.cruise)
        if (plan.offlineRoads) findRoute(next, keepMarks = true) else {
            vm.routeDraft.value = next
            feedback = ""
        }
    }
    val motion by produceState<RouteMotion?>(null, plan) {
        value = null
        value = withContext(Dispatchers.Default) { runCatching { RouteMotion(plan) }.getOrNull() }
    }
    val marks = remember(plan.cues) { plan.cues.filter { it.waitSeconds > 0 || it.limitKmh != null } }
    val valid = motion != null && !busy
    val activeTool = if (locked && tool !in listOf(Tool.STOP, Tool.SLOW)) Tool.STOP else tool
    fun place(point: GeoPoint) {
        if (busy || !editable) return
        when (activeTool) {
            Tool.START, Tool.END -> {
                val index = if (unplaced || activeTool == Tool.START) 0 else path.lastIndex
                val pins = if (index == 0 && path.size == 2 && start == end) listOf(point, point)
                    else path.toMutableList().apply { set(index, point) }
                replace(plan.copy(points = pins))
                if (activeTool == Tool.START) tool = Tool.END
            }
            Tool.VIA -> if (start != end || path.size > 2) replace(plan.addWaypoint(point))
                else feedback = "Choose a destination first."
            Tool.STOP, Tool.SLOW -> if (needsRoute) {
                feedback = "Find a route or select Draw lines before placing a stop or slowdown."
            } else if (valid) {
                val change = if (activeTool == Tool.STOP) plan.mark(point, waitSeconds = stopSeconds.toDouble())
                    else plan.mark(point, limitKmh = slowKmh.coerceAtMost(plan.travel.limit).toDouble())
                val old = plan.cues.associateBy { it.index }
                val cue = change.cues.firstOrNull { old[it.index] != it && (it.waitSeconds > 0 || it.limitKmh != null) }
                if (activeTool == Tool.SLOW && cue != null && cue.index in listOf(0, change.points.lastIndex)) {
                    feedback = "Choose a point between departure and arrival."
                } else replace(change)
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use(GpxReader::read)
                            ?: error("Cannot open this GPX.")
                    }
                    replace(imported.copy(speedKmh = plan.speedKmh, travel = plan.travel))
                    tool = Tool.STOP
                    feedback = "Imported ${imported.points.size} points. Save as a preset to reuse offline."
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    feedback = if (error is IllegalArgumentException) error.message.orEmpty() else "Cannot read this GPX track."
                } finally { busy = false }
            }
        }
    }
    val center = remember(path) {
        val far = path.maxBy { it.distanceMetersTo(start) }
        start.destination(start.distanceMetersTo(far) / 2, start.bearingTo(far))
    }
    val span = remember(path) { path.maxOf { it.distanceMetersTo(center) } * 2.3 }
    val markers = remember(path, marks, locked, unplaced, plan.anchors) {
        buildList {
            if (!unplaced) add("Start" to start)
            if (end != start) add("End" to end)
            else plan.anchors.lastOrNull()?.let { turn ->
                val nearest = path.minByOrNull { it.distanceMetersTo(turn) }
                if (nearest != null && nearest.distanceMetersTo(start) > 5.0) add("Destination" to nearest)
            }
            val indices = marks.map { it.index }.toSet()
            if (!locked) path.indices.drop(1).dropLast(1).filterNot { it in indices }.take(80).forEach {
                add("Waypoint $it" to path[it])
            }
            marks.take(80).forEach { cue ->
                path.getOrNull(cue.index)?.let { add((if (cue.waitSeconds > 0) "Stop" else "Slow") to it) }
            }
        }
    }
    val framing = when {
        span > 1 -> span
        custom -> (streets?.span ?: 500.0).coerceAtMost(1200.0) * 1.3
        local -> 950.0
        else -> 5000.0
    }
    val scene = MapScene(center, if (unplaced) 2.0 else mapZoom(center, framing),
        markers = markers, path = if (unplaced || needsRoute) emptyList() else path, estimates = plan.cues,
        search = activeTool != Tool.STOP && activeTool != Tool.SLOW,
        select = if (editable && !busy) { pin -> place(pin) } else null)
    val title = when {
        plan.localStreets -> "${plan.travel.label} · ${plan.areaName ?: "Local streets"}"
        plan.offlineRoads -> "Offline major roads"
        plan.recorded -> "GPX track"
        plan.useOnlineRoadFollow -> "Saved road geometry"
        needsRoute && custom -> "Plan · Imported streets"
        needsRoute && region != null -> "Plan · ${region.city}"
        needsRoute -> "Plan a route"
        else -> "Drawn path"
    }
    val summary = if (needsRoute) when {
        unplaced -> "Set From and To on the map"
        start == end -> "Choose a destination"
        local -> "${path.size} pins · Streets and trails available"
        plan.travel == TravelMode.DRIVE -> "${path.size} pins · Major roads only"
        else -> "Outside detailed street coverage"
    } else motion?.let { trip ->
        val seconds = ceil(trip.duration).toLong()
        val duration = durationLabel(seconds)
        val distance = if (trip.distance < 1000) "${trip.distance.roundToInt()} m" else "${"%.2f".format(trip.distance / 1000)} km"
        "$distance  ·  $duration  ·  ${plan.speedKmh.toInt()} km/h"
    } ?: "Set two distinct points"
    ModeLayout(scene, title, summary, openByDefault = true, quick = {
        LocationStatus(snapshot)
        if (editable) {
            ChoiceBar(TravelMode.entries.map { it.label }, (finding ?: plan.travel).ordinal) { index ->
                changeTravel(TravelMode.entries[index])
            }
            if (feedback.isNotBlank()) Text(feedback, color = MaterialTheme.colorScheme.secondary,
                style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Tool.entries.filter { !locked || it == Tool.STOP || it == Tool.SLOW }.forEach { option ->
                    FilterChip(selected = activeTool == option, onClick = { tool = option }, enabled = !busy,
                        label = { Text(option.title) })
                }
                if (locked) {
                    TextButton(enabled = !busy, onClick = {
                        replace(plan.returnToPins())
                        tool = Tool.END
                    }) { Text("Edit pins") }
                    if (undo.isNotEmpty()) TextButton(enabled = !busy, onClick = {
                        vm.routeDraft.value = undo.removeAt(undo.lastIndex)
                        feedback = ""
                        showPlan()
                    }) { Text("Undo") }
                }
            }
            if (activeTool == Tool.STOP) AreaSlider("Wait at stop", stopSeconds, 1f..120f, "s") { stopSeconds = it }
            if (activeTool == Tool.SLOW) AreaSlider("Speed at point", slowKmh.coerceAtMost(plan.travel.limit), 1f..plan.travel.limit, "km/h") { slowKmh = it }
            Text(when {
                activeTool in listOf(Tool.SLOW, Tool.STOP) && needsRoute -> "Find a route first, then tap along its path."
                activeTool in listOf(Tool.SLOW, Tool.STOP) && motion == null -> "Choose two distinct points before marking the path."
                else -> activeTool.hint
            }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!editable && snapshot.activeRoute != null) TextButton(onClick = showPlan) { Text("Show full route") }
    }, details = {
        if (editable && !locked && !busy) {
            ChoiceBar(listOf("Follow map", "Draw lines"), if (needsRoute) 0 else 1) {
                if ((it == 1) != plan.drawDirect) replace(plan.copy(drawDirect = it == 1))
            }
            Text(if (needsRoute) when (plan.travel) {
                TravelMode.WALK -> "Favors walkable paths, footways and crossings."
                TravelMode.RUN -> "Favors paths and avoids stairs where possible."
                TravelMode.BIKE -> "Favors cycleways and rideable trails. Avoids stairs."
                TravelMode.DRIVE -> "Uses driving roads and respects mapped one-way streets."
            } else "Direct lines connect your pins in order, even off the road.",
                style = MaterialTheme.typography.bodyMedium)
        }
        if (!needsRoute) motion?.let { trip ->
            val stops = marks.count { it.waitSeconds > 0 }
            val turns = if (trip.turns == 1) "1 turn slowdown" else "${trip.turns} turn slowdowns"
            val stopCount = if (stops == 1) "1 stop" else "$stops stops"
            Text("${path.size} points  ·  $turns  ·  $stopCount",
                style = MaterialTheme.typography.bodyMedium)
        }
        if (plan.offlineRoads) {
            val linkMeters = remember(plan.cues, path) {
                plan.cues.filter { it.estimated && it.index in 0 until path.lastIndex }
                    .sumOf { path[it.index].distanceMetersTo(path[it.index + 1]) }
            }
            val info = if (plan.localStreets) {
                val meters = remember(plan.cues, path) {
                    plan.cues.filter { it.path && it.index in 0 until path.lastIndex }
                        .sumOf { path[it.index].distanceMetersTo(path[it.index + 1]) }.roundToInt()
                }
                val trails = when {
                    meters >= 1000 -> "${"%.1f".format(meters / 1000.0)} km on paths · "
                    meters > 0 -> "$meters m on paths · "
                    else -> ""
                }
                "${trails}Pins matched within ${plan.snapMeters} m. Speed and stops use mapped signs where available."
            } else "World overview · estimated roads and speeds. Street-level access is unknown."
            val links = when {
                linkMeters < 1 -> ""
                linkMeters < 1000 -> " Orange links cover ${linkMeters.roundToInt()} m."
                else -> " Orange links cover ${"%.2f".format(linkMeters / 1000)} km between pins or gaps."
            }
            Text(info + links,
                color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodyMedium)
        }
        if (plan.recorded && plan.cues.any { it.segmentKmh != null }) {
            Text("Recorded speeds and stops are applied up to your cruise limit.", color = MaterialTheme.colorScheme.secondary)
        }
        if (editable && !busy) {
            FlowRow {
                if (!locked) {
                    if (activeTool in listOf(Tool.START, Tool.END, Tool.VIA)) {
                        TextButton(onClick = { dialog = true }) { Text("${activeTool.title} coordinates") }
                    }
                    TextButton(enabled = undo.isNotEmpty(), onClick = {
                        vm.routeDraft.value = undo.removeAt(undo.lastIndex)
                        feedback = ""
                    }) { Text("Undo") }
                }
                TextButton(onClick = { showCoverage = true }) { Text("Included areas") }
                TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Import GPX") }
                if (locked || valid) TextButton(onClick = {
                    replace(newTrip(seed ?: start).copy(speedKmh = plan.speedKmh, travel = plan.travel))
                    tool = Tool.END
                }) { Text("New trip") }
            }
            AreaSlider("Cruise limit", plan.speedKmh.coerceIn(1f, plan.travel.limit), 1f..plan.travel.limit, "km/h") {
                vm.routeDraft.value = plan.copy(speedKmh = it)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Repeat route", Modifier.weight(1f))
                Switch(checked = plan.loop && plan.canRepeat(), enabled = !busy, onCheckedChange = { enabled ->
                    if (plan.offlineRoads) findRoute(plan.returnToPins().copy(loop = enabled), keepMarks = true)
                    else vm.routeDraft.value = plan.copy(loop = enabled)
                }, modifier = Modifier.semantics { contentDescription = "Repeat route" })
            }
            if (needsRoute || plan.offlineRoads) {
                Text(if (plan.loop && plan.canRepeat()) "Round trip · follows mapped roads back to the start."
                    else "Repeat adds a mapped return to the start.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (marks.isNotEmpty()) {
                Text("Planned slowdowns and stops", style = MaterialTheme.typography.titleMedium)
                marks.take(40).forEach { cue ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val description = if (cue.waitSeconds > 0) "Wait ${cue.waitSeconds.roundToInt()} s"
                            else "Slow to ${cue.limitKmh?.roundToInt()} km/h"
                        Text("Point ${cue.index + 1} · $description", Modifier.weight(1f))
                        TextButton(onClick = { replace(plan.clearCue(cue.index)) }) { Text("Remove") }
                    }
                }
            }
            HorizontalDivider()
            if (!unplaced) Text("From  ${"%.5f, %.5f".format(start.latitude, start.longitude)}")
            if (valid) Text("To       ${"%.5f, %.5f".format(end.latitude, end.longitude)}")
            if (plan.recorded || plan.useOnlineRoadFollow) {
                Text("Playback keeps the recorded path. Travel mode changes pace and turning speed.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }, actions = {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (editable && needsRoute) {
                OutlinedButton(enabled = valid, onClick = {
                    replace(plan.copy(points = path.reversed(),
                        cues = plan.cues.map { it.copy(index = path.lastIndex - it.index) }.reversed()))
                }) { Text("Reverse") }
                Button(modifier = Modifier.weight(1f), enabled = valid, onClick = { findRoute(plan) }) {
                    Text(if (busy) "Finding…" else "Find route")
                }
                return@Row
            }
            if (editable) OutlinedButton(enabled = valid, onClick = {
                routeName = "Trip ${"%.4f".format(start.latitude)} → ${"%.4f".format(end.latitude)}"
                naming = true
            }) { Text("Save preset") }
            Box(Modifier.weight(1f)) {
                TransportControls(snapshot, SimulationMode.ROUTE, { vm.updateRoute(plan, run = true) }, vm::pause, vm::resume, vm::stop, valid)
            }
        }
    })
    if (showCoverage) CoverageDialog(vm, { showCoverage = false }, choose = { centerPoint ->
        replace(newTrip(centerPoint).copy(speedKmh = plan.speedKmh, travel = plan.travel))
        tool = Tool.END
        showCoverage = false
    }, sample = { points ->
        showCoverage = false
        findRoute(RouteSettings(points = points, speedKmh = plan.speedKmh, travel = plan.travel))
    })
    if (dialog) {
        val selected = when (activeTool) { Tool.START -> start; Tool.END -> end; else -> center }
        PointDialog(vm, "${activeTool.title} coordinates", selected, false, { dialog = false }) { point, _ ->
            place(point)
            dialog = false
        }
    }
    if (naming) AlertDialog(onDismissRequest = { naming = false }, title = { Text("Save offline route") },
        text = { OutlinedTextField(routeName, { routeName = it.take(80) }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(enabled = routeName.isNotBlank(), onClick = {
            vm.saveRoutePreset(routeName.trim(), plan) { feedback = "Saved to Presets" }
            naming = false
        }) { Text("Save") } }, dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } })
}
