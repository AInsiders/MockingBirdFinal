package com.mockingbird.location.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import com.mockingbird.location.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mockingbird.location.data.*
import com.mockingbird.location.ui.AppViewModel
import com.mockingbird.location.ui.ModeAssistant
import com.mockingbird.location.ui.map.OsmMap
import com.mockingbird.location.ui.components.LocationIndicator
import com.mockingbird.location.ui.components.LocalSimulation

private data class Tab(val id: String, val title: String, val icon: ImageVector)

private val modes = listOf(
    Tab("fixed", "Fixed", Icons.Default.Place),
    Tab("route", "Route", Icons.Default.Route),
    Tab("random", "Random", Icons.Default.Radar),
    Tab("zones", "Zones", Icons.Default.TrackChanges),
    Tab("joystick", "Joystick", Icons.Default.SportsEsports)
)

internal val worldCenter = GeoPoint(15.0, 0.0)

internal data class MapScene(
    val center: GeoPoint,
    val zoom: Double = 10.5,
    val markers: List<Pair<String, GeoPoint>> = emptyList(),
    val circles: List<Triple<GeoPoint, Double, Int>> = emptyList(),
    val path: List<GeoPoint> = emptyList(),
    val estimates: List<RouteCue> = emptyList(),
    val search: Boolean = true,
    val select: ((GeoPoint) -> Unit)? = null
)

internal val LocalShowPlan = staticCompositionLocalOf<() -> Unit> { {} }

private val LocalMap = staticCompositionLocalOf<@Composable (MapScene) -> Unit> { error("No map host") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: AppViewModel) {
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val streets by vm.streets.collectAsStateWithLifecycle()
    val overrideMode by vm.zoneOverrideMode.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf("fixed") }
    var tool by rememberSaveable { mutableStateOf("") }
    val activeTool = when {
        snapshot.activatedZone != null -> "zones"
        snapshot.manualToolActive -> snapshot.mode.name.lowercase()
        else -> null
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    var following by remember { mutableStateOf(true) }
    var inspectSample by remember { mutableStateOf(false) }
    var locate by remember { mutableStateOf<GeoPoint?>(null) }
    var camera by remember { mutableIntStateOf(0) }
    fun focusOnPosition(inspect: Boolean = false) {
        inspectSample = inspect
        following = true
        locate = null
        camera++
    }
    val showPlan = remember { {
        following = false
        locate = null
        camera += 1
    } }
    // Start on the actual source even if a saved editing pin is on a different continent.
    LaunchedEffect(activeTool) {
        focusOnPosition()
        activeTool?.let { selected = it }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) {
        focusOnPosition()
        activeTool?.let { selected = it }
    }
    val current = selected
    val holder = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val map = remember {
        movableContentOf<MapScene> { scene ->
            val status = LocalSimulation.current
            val position = status.cameraPoint
            // Keep scattered points in view without whipping the map on every new sample.
            val area = status.activeRandom
            val scatter = area != null && !area.walking && scene.circles.isNotEmpty()
            val frameArea = scatter && following && !inspectSample
            val anchor = remember(camera, scatter, position != null) { position }
            val focusPoint = when {
                !following -> locate
                frameArea -> area?.origin
                scatter -> anchor
                else -> position
            }
            val waiting = following && position == null
            val local = focusPoint != null && (com.mockingbird.location.ui.map.LocalStreets.current?.covers(focusPoint) == true ||
                vm.atlas.near(focusPoint) != null)
            val zoom = when {
                waiting -> 2.0
                focusPoint == null -> scene.zoom
                status.mode == SimulationMode.ROUTE && scene.path.isNotEmpty() -> when (status.activeRoute?.travel) {
                    TravelMode.WALK -> 17.7
                    TravelMode.RUN -> 17.4
                    TravelMode.BIKE -> 16.9
                    else -> 16.1
                }
                frameArea -> mapZoom(area.origin, area.radiusMeters * 2.4)
                status.mode == SimulationMode.RANDOM && scene.circles.isNotEmpty() && !scatter ->
                    (scene.zoom - 0.5).coerceIn(14.0, 19.0)
                local -> 17.0
                status.mode == SimulationMode.WATCH -> 15.0
                status.mode == SimulationMode.JOYSTICK || status.mode == SimulationMode.RANDOM -> 16.0
                status.mode == SimulationMode.ROUTE -> 15.0
                else -> 12.0
            }
            OsmMap(Modifier.fillMaxSize(), focusPoint ?: if (waiting) worldCenter else scene.center,
                zoom, live = locate ?: position, following = following, frameArea = frameArea, allowSearch = scene.search,
                indicator = status.report.state, cameraRevision = camera, markers = scene.markers,
                zoneCircles = scene.circles, routePoints = scene.path, routeCues = scene.estimates,
                onRecenter = {
                    focusOnPosition(inspect = true)
                    if (status.mode == SimulationMode.IDLE) vm.visible(true)
                    if (position == null) android.widget.Toast.makeText(context,
                        if (status.mode == SimulationMode.IDLE || status.mode == SimulationMode.WATCH)
                            "Waiting for device GPS. Check location access." else "Waiting for the simulated position.",
                        android.widget.Toast.LENGTH_SHORT).show()
                },
                onMapClick = scene.select?.let { select -> { point ->
                    showPlan()
                    select(point)
                } })
        }
    }
    fun choose(id: String) {
        focus.clearFocus()
        showPlan()
        selected = id
        tool = ""
    }
    CompositionLocalProvider(LocalMap provides map, LocalShowPlan provides showPlan, LocalSimulation provides snapshot,
        com.mockingbird.location.ui.map.LocalStreets provides streets,
        com.mockingbird.location.ui.map.LocalStreetAtlas provides vm.atlas) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            val compact = maxHeight < 500.dp && maxWidth >= 560.dp
            val iconOnly = maxWidth < 390.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.2f
            val small = maxWidth < 390.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
                val header: @Composable () -> Unit = {
                    Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!small) Icon(Icons.Default.Explore, null, tint = colors.secondary, modifier = Modifier.size(28.dp))
                        if (iconOnly) {
                            androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                                Icon(Icons.Default.Explore, "Mockingbird", tint = colors.secondary, modifier = Modifier.size(28.dp))
                            }
                        } else if (!compact) {
                            BasicText("Mockingbird", style = MaterialTheme.typography.titleLarge.copy(color = colors.onSurface),
                                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                autoSize = TextAutoSize.StepBased(12.sp, 22.sp, 0.5.sp))
                        }
                        LocationIndicator { point ->
                            if (snapshot.report.state == FixState.EXPOSED) {
                                showPlan()
                                locate = point
                            } else focusOnPosition(inspect = true)
                        }
                        IconButton(onClick = { tool = "menu" }) { Icon(Icons.Default.MoreHoriz, "Tools and saved items") }
                    }
                }
                if (!compact) header()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (compact) header()
                    Surface(Modifier.weight(1f), shape = RoundedCornerShape(22.dp),
                        color = colors.surfaceContainerHigh, border = BorderStroke(1.dp, colors.outlineVariant)) {
                        Row(Modifier.selectableGroup().padding(4.dp)) {
                            modes.forEach { tab ->
                                val chosen = tab.id == current
                                Surface(
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(18.dp),
                                    color = if (chosen) colors.primaryContainer else Color.Transparent,
                                    contentColor = when {
                                        chosen -> colors.primary
                                        else -> colors.onSurfaceVariant
                                    }
                                ) {
                                    Column(Modifier.selectable(chosen, role = Role.Tab,
                                        onClick = { choose(tab.id) }).padding(vertical = if (compact) 3.dp else 5.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(tab.icon, null, Modifier.size(23.dp))
                                        BasicText(tab.title, modifier = Modifier.padding(horizontal = 3.dp),
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                color = androidx.compose.material3.LocalContentColor.current),
                                            maxLines = 1, autoSize = TextAutoSize.StepBased(8.sp, 12.sp, 0.5.sp))
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                holder.SaveableStateProvider(current) {
                    when (current) {
                        "zones" -> ZonesScreen(vm)
                        "random" -> RandomScreen(vm)
                        "route" -> RouteScreen(vm)
                        else -> PointMode(vm, current)
                    }
                }
            }
        }
        overrideMode?.let { mode ->
            val toolName = mode.label()
            val zoneName = snapshot.activatedZone ?: "the current zone"
            val world = vm.zones.collectAsStateWithLifecycle().value.any {
                it.id == snapshot.activeZoneId && it.radiusMeters >= WORLD_RADIUS_METERS
            }
            val resume = if (world) "A worldwide zone has no exit. Use Resume zones to turn it back on."
                else "This visit stays skipped until you leave. A new entry can take over again."
            AlertDialog(
                onDismissRequest = vm::cancelZoneOverride,
                title = { Text("Override zone with $toolName?") },
                text = { Text("Starting $toolName replaces $zoneName. $resume") },
                confirmButton = { TextButton(onClick = vm::confirmZoneOverride) { Text("Start $toolName") } },
                dismissButton = { TextButton(onClick = vm::cancelZoneOverride) { Text("Cancel") } }
            )
        }
        if (tool == "menu") ModalBottomSheet(onDismissRequest = { tool = "" }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Tools", style = MaterialTheme.typography.titleLarge)
                FilledTonalButton(onClick = { tool = "presets" }, modifier = Modifier.fillMaxWidth()) { Text("Saved pins, areas and routes") }
                OutlinedButton(onClick = { tool = "maps" }, modifier = Modifier.fillMaxWidth()) { Text("Offline maps and sources") }
                OutlinedButton(onClick = { tool = "lab" }, modifier = Modifier.fillMaxWidth()) { Text("Device tests") }
                OutlinedButton(onClick = { tool = "privacy" }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.privacy_policy))
                }
                var query by rememberSaveable { mutableStateOf("") }
                OutlinedTextField(query, { query = it.take(200) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Offline mode assistant") }, placeholder = { Text("Try “drive between cities”") }, singleLine = true)
                if (query.isNotBlank()) {
                    val suggestions = remember(query) { ModeAssistant.suggest(query) }
                    if (suggestions.isEmpty()) Text("Try “stay still” or “wander nearby”.")
                    suggestions.forEach { id ->
                        val title = modes.firstOrNull { it.id == id }?.title ?: when (id) {
                            "maps" -> "Offline maps"
                            "lab" -> "Device tests"
                            "presets" -> "Saved pins, areas and routes"
                            else -> "World map"
                        }
                        TextButton(onClick = {
                            if (id in listOf("maps", "presets", "world", "lab")) tool = id
                            else choose(id)
                        }) { Text("Open $title") }
                    }
                }
                Text("Maps, route planning and simulations run entirely on this device.",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
        if (tool == "privacy") PrivacyPolicyDialog { tool = "menu" }
        if (tool == "world") com.mockingbird.location.ui.map.WorldPicker(onDismiss = { tool = "" }, action = "Set fixed pin") {
            vm.updateFixed(vm.fixedSettings.value.copy(point = it))
            choose("fixed")
        }
        if (tool == "presets" || tool == "maps" || tool == "lab") {
            Dialog(onDismissRequest = { tool = "" },
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                if (tool == "lab") DeviceLab { tool = "" }
                else if (tool == "maps") MapsScreen(vm, onPlan = { origin ->
                    holder.removeState("route")
                    vm.routeDraft.value = RouteSettings(points = listOf(origin, origin))
                    choose("route")
                }) { tool = "" }
                else PresetsScreen(vm, onLoaded = { id ->
                    holder.removeState(id)
                    choose(id)
                }) { tool = "" }
            }
        }
    }
}

/** Keep the map visible while editing. On a wider display the same controls dock to the right. */
@Composable
internal fun ModeLayout(
    scene: MapScene,
    title: String,
    summary: String,
    openByDefault: Boolean = false,
    quick: @Composable ColumnScope.() -> Unit = {},
    details: @Composable ColumnScope.() -> Unit,
    actions: @Composable () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(openByDefault) }
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = 8.dp)) {
        val wide = maxWidth >= 760.dp || (maxWidth >= 560.dp && maxWidth > maxHeight * 1.35f)
        val show = wide || expanded
        val panelWidth = (maxWidth * 0.34f).coerceIn(268.dp, 394.dp)
        val panelHeight = (maxHeight * if (expanded) 0.52f else 0.35f).coerceAtLeast(144.dp)
        BackHandler(!wide && expanded) { expanded = false; focus.clearFocus() }
        val panel: @Composable (Modifier) -> Unit = { modifier ->
            Surface(modifier, shape = RoundedCornerShape(24.dp), color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val handle = if (wide) Modifier else Modifier.pointerInput(Unit) {
                        var drag = 0f
                        detectVerticalDragGestures(onDragStart = { drag = 0f }, onDragEnd = {
                            if (kotlin.math.abs(drag) > 22.dp.toPx()) { expanded = drag < 0; focus.clearFocus() }
                        }) { change, amount -> change.consume(); drag += amount }
                    }
                    Surface(onClick = { expanded = !expanded; focus.clearFocus() }, enabled = !wide,
                        modifier = handle.fillMaxWidth(), color = Color.Transparent) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 50.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            if (!wide) Icon(if (expanded) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                if (expanded) "Collapse controls" else "Expand controls", tint = colors.primary)
                        }
                    }
                    Column(Modifier.weight(1f, fill = wide).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        quick()
                        if (show) details()
                    }
                    actions()
                }
            }
        }
        if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f).fillMaxHeight()) { LocalMap.current(scene) }
            panel(Modifier.width(panelWidth).fillMaxHeight())
        } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth()) { LocalMap.current(scene) }
            panel(Modifier.fillMaxWidth().heightIn(max = panelHeight))
        }
    }
}
