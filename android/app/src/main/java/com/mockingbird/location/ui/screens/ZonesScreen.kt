package com.mockingbird.location.ui.screens

import android.Manifest
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.location.LocationManager
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mockingbird.location.data.*
import com.mockingbird.location.ui.AppViewModel
import com.mockingbird.location.ui.components.*
import java.util.UUID
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.roundToInt
import com.mockingbird.location.location.readingAt
import com.mockingbird.location.location.overlaps
import kotlinx.coroutines.launch

internal fun mapZoom(point: GeoPoint, spanMeters: Double): Double =
    log2(40075016.0 * cos(Math.toRadians(point.latitude)) / spanMeters.coerceAtLeast(5.0))
        .coerceIn(2.0, 20.0)

internal fun coordinates(lat: String, lon: String) = parseCoord(lat, lon)?.let { GeoPoint(it.first, it.second) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZonesScreen(vm: AppViewModel) {
    val zones by vm.zones.collectAsStateWithLifecycle()
    val routes by vm.routePresets.collectAsStateWithLifecycle()
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val fixed by vm.fixedSettings.collectAsStateWithLifecycle()
    val checkGps by vm.zoneGpsChecks.collectAsStateWithLifecycle()
    var consent by rememberSaveable { mutableStateOf(false) }
    var reset by rememberSaveable { mutableStateOf(false) }
    var edit by rememberSaveable { mutableStateOf<String?>(null) }
    val showPlan = LocalShowPlan.current
    var featuredId by rememberSaveable { mutableStateOf<String?>(null) }
    var showTarget by rememberSaveable { mutableStateOf(false) }
    var step by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    var precise by remember { mutableStateOf(false) }
    var gpsEnabled by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        val manager = context.getSystemService(LocationManager::class.java)
        fun refresh() {
            precise = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            gpsEnabled = precise && try { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }
                catch (_: SecurityException) { false }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refresh()
        }
        val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION).apply {
            addAction(LocationManager.MODE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
        onPauseOrDispose { context.unregisterReceiver(receiver) }
    }
    var newLat by rememberSaveable { mutableStateOf<Double?>(null) }
    var newLon by rememberSaveable { mutableStateOf<Double?>(null) }
    val stopped = snapshot.runState == RunState.STOPPED
    fun create(point: GeoPoint) {
        showPlan()
        newLat = point.latitude
        newLon = point.longitude
        edit = "new"
        step = 0
    }
    fun cancel() {
        showPlan()
        if (step == 1) step = 0 else edit = null
    }
    BackHandler(enabled = edit != null) { cancel() }
    val enabled = zones.filter { it.enabled }
    val missing = enabled.filter { zone ->
        zone.action?.routeId?.let { id -> routes.none { it.id == id && it.points.size >= 2 } } == true
    }
    val device = snapshot.report.point.takeIf { snapshot.report.state == FixState.REAL }
    val seed = device ?: fixed.point.takeIf { fixed.selected }
    var choosingCenter by rememberSaveable { mutableStateOf(false) }
    if (choosingCenter) com.mockingbird.location.ui.map.WorldPicker(
        onDismiss = { choosingCenter = false }, action = "Set center"
    ) { point ->
        choosingCenter = false
        create(point)
    }
    fun newZone() {
        if (seed == null) choosingCenter = true else create(seed)
    }
    if (edit != null) {
        val existing = zones.firstOrNull { it.id == edit }
        val fallback = GeoPoint(newLat ?: seed?.latitude ?: worldCenter.latitude, newLon ?: seed?.longitude ?: worldCenter.longitude)
        val proposedName = remember(zones) {
            generateSequence(1) { it + 1 }.map { "Zone $it" }.first { candidate -> zones.none { it.name == candidate } }
        }
        key(edit) {
            ZoneEditor(vm, existing, fallback, routes,
                gpsEnabled && (snapshot.mode == SimulationMode.IDLE || snapshot.mode == SimulationMode.WATCH),
                step, { step = it }, ::cancel, proposedName) { saved ->
                showPlan()
                featuredId = saved.id
                showTarget = false
                edit = null
                if (vm.offerGpsChecks && saved.enabled && saved.radiusMeters < WORLD_RADIUS_METERS) consent = true
            }
        }
        return
    }
    val focus = zones.firstOrNull { it.id == featuredId }
    val target = focus?.takeIf { showTarget }
    val location = target?.target ?: focus?.center ?: zones.firstOrNull()?.center ?: seed ?: worldCenter
    val span = if (focus != null) focus.radiusMeters * 1.8
        else zones.maxOfOrNull { (it.center.distanceMetersTo(location) + it.radiusMeters) * 2.1 }
    fun showZone(zone: TriggerZone, automation: Boolean) {
        featuredId = zone.id
        showTarget = automation
        showPlan()
    }
    fun editZone(zone: TriggerZone) {
        showZone(zone, false)
        edit = zone.id
        step = 0
    }
    val conflicts = remember(zones) {
        enabled.associate { zone -> zone.id to enabled.firstOrNull { zone.overlaps(it) } }
    }
    if (consent) AlertDialog(onDismissRequest = { consent = false },
        title = { Text("Allow GPS checks during simulation?") },
        text = { Text("Android replaces device GPS during simulation. If a real reading is unavailable, Mockingbird can release simulated GPS for up to 6 seconds every 30 seconds to check for entry or exit. Other apps may see your real location during a check. You can turn this off in Zones.") },
        confirmButton = { TextButton(onClick = { vm.allowZoneGpsChecks(true); consent = false }) { Text("Allow checks") } },
        dismissButton = { TextButton(onClick = { vm.allowZoneGpsChecks(false); consent = false }) { Text("Keep off") } })
    if (reset) AlertDialog(onDismissRequest = { reset = false },
        title = { Text("Resume zones now?") },
        text = { Text("This stops the current tool and checks your device location again. Enabled zones can take over on the next precise fix.") },
        confirmButton = { TextButton(onClick = { vm.resumeCurrentZones(); reset = false }) { Text("Resume") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Cancel") } })
    val zoneRoute = snapshot.activeRoute.takeIf { snapshot.activatedZone != null }
    val zoneArea = snapshot.activeRandom.takeIf { snapshot.activatedZone != null }
    val showing = focus?.let { listOf(it) } ?: zones
    val scene = if (target != null) {
        val action = target.action ?: ZoneAction()
        automationMap(location, action.wanderMeters, routes.firstOrNull { it.id == action.routeId })
    } else MapScene(
        location, span?.let { mapZoom(location, it) } ?: when {
            location == worldCenter -> 2.0
            vm.atlas.near(location) != null -> 15.8
            else -> 12.0
        },
        markers = showing.distinctBy { it.center }.map { it.name to it.center },
        circles = showing.map { Triple(it.center, it.radiusMeters, if (it.enabled) ENTRY_FILL else 0x40929895) } +
            listOfNotNull(zoneArea?.let { Triple(it.origin, it.radiusMeters, AREA_FILL) }),
        path = zoneRoute?.points.orEmpty(),
        estimates = zoneRoute?.cues.orEmpty(),
        select = { pin ->
            val hit = showing.filter { it.radiusMeters < WORLD_RADIUS_METERS && pin.distanceMetersTo(it.center) <= it.radiusMeters }
                .minByOrNull { pin.distanceMetersTo(it.center) }
            if (hit != null) editZone(hit) else create(pin)
        }
    )
    ModeLayout(scene, if (target == null) "Trigger zones" else "Preview · ${target.name}",
        when {
            target != null -> "Simulated destination · preview only"
            zones.isEmpty() -> "Tap the map to set an entry area"
            snapshot.activatedZone != null -> "Active · ${snapshot.activatedZone}"
            snapshot.bypassedZoneIds.isNotEmpty() -> "Manual override · current visit skipped"
            snapshot.manualToolActive && snapshot.hasEnabledZones -> "Watching during ${snapshot.mode.label()}"
            else -> "${enabled.size} enabled · ${zones.size} saved"
        }, openByDefault = true, quick = {
        LocationStatus(snapshot)
        if (!precise) {
            Text("Precise location is required to detect entry.", color = MaterialTheme.colorScheme.secondary)
            TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:${context.packageName}".toUri()))
            }) { Text("Location permissions") }
        } else if (!gpsEnabled && stopped) {
            if (snapshot.message in listOf("Stopped", "Idle")) {
                Text("Turn on device GPS to watch zones.", color = MaterialTheme.colorScheme.secondary)
            }
            TextButton(onClick = {
                try { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                catch (_: android.content.ActivityNotFoundException) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }) { Text("Location settings") }
        }
        if (missing.isNotEmpty()) Text("Zones with missing routes need a new saved trip.", color = MaterialTheme.colorScheme.error)
        if (focus != null && zones.size > 1) {
            TextButton(onClick = { showPlan(); featuredId = null; showTarget = false }) {
                Text("Show all entry areas")
            }
        }
        if (zones.isEmpty()) Text("Set an entry area and choose what should happen when you arrive.",
            style = MaterialTheme.typography.bodyMedium)
    }, details = {
        if (snapshot.bypassedZoneIds.isNotEmpty() && snapshot.activatedZone == null) {
            TextButton(onClick = {
                if (snapshot.manualToolActive) reset = true
                else vm.resumeCurrentZones()
            }) { Text("Resume zones") }
        }
        if (snapshot.activatedZone != null) TextButton(onClick = { newZone() }) { Text("New zone") }
        if (zones.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Automatic GPS checks", style = MaterialTheme.typography.titleSmall)
                    Text(if (checkGps) "Brief GPS checks may show your real location to other apps."
                        else "During simulation, entry and exit wait for an independent real fix. Enable for offline GPS checks.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = checkGps, onCheckedChange = {
                    if (it) consent = true else vm.allowZoneGpsChecks(false)
                }, modifier = Modifier.semantics { contentDescription = "Automatic GPS checks" })
            }
        }
        if (conflicts.values.any { it != null }) {
            Text("Overlapping zones run in list order. Only the first confirmed entry starts.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary)
        }
        zones.forEachIndexed { index, zone ->
            key(zone.id) {
                val watching = snapshot.mode == SimulationMode.WATCH
                val reading = snapshot.zoneReadings[zone.id] ?: device?.let(zone::readingAt)
                val overlap = conflicts[zone.id]
                ZoneCard(zone, index, zones.size, routes, reading, watching, zone.id in snapshot.bypassedZoneIds,
                    focus?.id == zone.id, target?.id == zone.id, overlap,
                    earlier = overlap != null && zones.indexOf(overlap) < index,
                    select = { showZone(zone, it) },
                    edit = { editZone(zone) },
                    toggle = { vm.saveZone(zone.copy(enabled = it)) },
                    first = { vm.prioritizeZone(zone.id); showZone(zone, false) },
                    delete = { vm.deleteZone(zone.id) })
            }
        }
        if (zones.isNotEmpty()) Text("Entry checks use precise GPS on this device. No location history is saved.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }, actions = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (snapshot.activatedZone != null) {
                val paused = snapshot.runState == RunState.PAUSED
                FilledTonalButton(onClick = if (paused) vm::resume else vm::pause,
                    enabled = snapshot.message != "Route finished", modifier = Modifier.weight(1f)) {
                    Text(if (paused) "Resume" else "Pause")
                }
            } else {
                Button(onClick = { newZone() }, modifier = Modifier.weight(1f)) {
                    Text(if (zones.isEmpty()) "Create zone" else "New zone")
                }
            }
            if (snapshot.activatedZone != null || snapshot.manualToolActive) {
                OutlinedButton(onClick = vm::stop, modifier = Modifier.weight(1f)) {
                    Text(if (snapshot.manualToolActive) "Stop tool" else "Stop action")
                }
            } else if (stopped && snapshot.hasEnabledZones && gpsEnabled && snapshot.mockProviderReady &&
                snapshot.bypassedZoneIds.isEmpty()) {
                OutlinedButton(onClick = vm::resumeZoneMonitoring, modifier = Modifier.weight(1f)) {
                    Text("Resume zones")
                }
            }
        }
    })
}

@Composable
private fun ZoneCard(
    zone: TriggerZone, index: Int, count: Int, routes: List<RoutePreset>, reading: ZoneReading?,
    watching: Boolean, bypassed: Boolean, focused: Boolean, preview: Boolean, overlap: TriggerZone?,
    earlier: Boolean, select: (Boolean) -> Unit, edit: () -> Unit, toggle: (Boolean) -> Unit,
    first: () -> Unit, delete: () -> Unit
) {
    val config = zone.action ?: ZoneAction()
    val colors = MaterialTheme.colorScheme
    val action = when {
        config.routeId != null -> routes.find { it.id == config.routeId }?.let { "Trip · ${it.name}" } ?: "Choose a new route"
        config.wanderMeters > 0 -> RandomSettings(zone.target, config.wanderMeters, config.intervalMs,
            walkSpeedKmh = config.walkSpeedKmh).shortDescription()
        else -> "Hold location"
    }
    Surface(shape = RoundedCornerShape(18.dp), color = colors.surfaceContainerHigh,
        border = if (focused) BorderStroke(1.dp, if (preview) destinationColor else entryColor) else null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable(onClickLabel = "Show entry") { select(false) }
                    .heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
                    Text(if (count > 1) "${index + 1} · ${zone.name}" else zone.name,
                        style = MaterialTheme.typography.titleMedium)
                    Text(when {
                        !zone.enabled -> "Disabled"
                        zone.radiusMeters >= WORLD_RADIUS_METERS -> "Whole world"
                        else -> "${radiusLabel(zone.radiusMeters)} entry radius"
                    },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (zone.enabled) entryColor else colors.onSurfaceVariant)
                }
                Switch(checked = zone.enabled,
                    modifier = Modifier.semantics { contentDescription = "Enable ${zone.name}" },
                    onCheckedChange = toggle)
            }
            Text("On entry  →  $action", color = destinationColor, style = MaterialTheme.typography.bodyMedium)
            if (bypassed) {
                Text(if (zone.radiusMeters >= WORLD_RADIUS_METERS) "Skipped until you resume zones" else "Skipped until exit",
                    style = MaterialTheme.typography.bodyMedium, color = colors.secondary)
            } else if (reading != null && zone.enabled && zone.radiusMeters < WORLD_RADIUS_METERS) {
                Text(reading.description(), style = MaterialTheme.typography.bodyMedium,
                    color = if (reading.position == ZonePosition.OUTSIDE) entryColor else colors.secondary)
            }
            if (watching && zone.enabled && reading == null &&
                (config.routeId == null || routes.any { it.id == config.routeId && it.points.size >= 2 })
            ) Text("Waiting for GPS")
            if (focused) Text(if (preview) "Target  ${zone.target.shortLabel()}" else "Entry  ${zone.center.shortLabel()}",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (overlap != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Overlaps ${overlap.name}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
                if (earlier) TextButton(onClick = first) { Text("Move first") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { select(!preview) }) { Text(if (preview) "Show entry" else "Preview") }
                TextButton(onClick = edit) { Text("Edit zone") }
                var deleting by remember { mutableStateOf(false) }
                TextButton(onClick = { deleting = true }) { Text("Delete", color = colors.error) }
                if (deleting) AlertDialog(onDismissRequest = { deleting = false },
                    title = { Text("Delete ${zone.name}?") },
                    confirmButton = { TextButton(onClick = { deleting = false; delete() }) { Text("Delete") } },
                    dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
            }
        }
    }
}

private fun ZoneReading.description(): String {
    val edge = if (edgeMeters >= 1000) "${"%.1f".format(edgeMeters / 1000)} km" else "${edgeMeters.roundToInt()} m"
    val accuracy = "±${accuracyMeters.roundToInt()} m"
    return when (position) {
        ZonePosition.OUTSIDE -> "$edge outside · $accuracy"
        ZonePosition.INSIDE -> "$edge inside · $accuracy"
        ZonePosition.BOUNDARY -> "At the edge · $accuracy"
        ZonePosition.LOW_ACCURACY -> "GPS uncertainty $accuracy · waiting for precision"
    }
}

private fun automationMap(point: GeoPoint, wander: Double, route: RoutePreset?,
                          select: ((GeoPoint) -> Unit)? = null): MapScene {
    val path = route?.points.orEmpty()
    val far = path.maxByOrNull { it.distanceMetersTo(point) }
    val center = if (far == null) point else point.destination(point.distanceMetersTo(far) / 2, point.bearingTo(far))
    val span = path.maxOfOrNull { it.distanceMetersTo(center) }?.times(2.3)
        ?: if (wander > 0) wander * 1.8 else 500.0
    val markers = if (path.size >= 2) listOf("Start" to path.first(), "End" to path.last()) else listOf("Target" to point)
    return MapScene(center, mapZoom(center, span), markers = markers, path = path,
        estimates = route?.playback?.cues.orEmpty(),
        circles = if (wander > 0) listOf(Triple(point, wander, AREA_FILL)) else emptyList(), select = select)
}

internal fun GeoPoint.shortLabel() = "%.5f, %.5f".format(latitude, longitude)

@Composable
private fun ZoneEditor(
    vm: AppViewModel, existing: TriggerZone?, fallback: GeoPoint, routes: List<RoutePreset>,
    gpsEnabled: Boolean, step: Int, switchStep: (Int) -> Unit, cancel: () -> Unit,
    proposedName: String, done: (TriggerZone) -> Unit
) {
    val showPlan = LocalShowPlan.current
    val initial = existing?.center ?: fallback
    val destination = existing?.target ?: initial
    val config = existing?.action ?: ZoneAction()
    var name by rememberSaveable { mutableStateOf(existing?.name ?: proposedName) }
    var lat by rememberSaveable { mutableStateOf(initial.latitude.coordinateText()) }
    var lon by rememberSaveable { mutableStateOf(initial.longitude.coordinateText()) }
    var targetLat by rememberSaveable { mutableStateOf(destination.latitude.coordinateText()) }
    var targetLon by rememberSaveable { mutableStateOf(destination.longitude.coordinateText()) }
    var radius by rememberSaveable { mutableDoubleStateOf(existing?.radiusMeters ?: 150.0) }
    var measuring by rememberSaveable { mutableStateOf(false) }
    var kind by rememberSaveable { mutableIntStateOf(if (config.routeId != null) 2 else if (config.wanderMeters > 0) 1 else 0) }
    val movement = rememberSaveable(saver = MotionOptions.saver) {
        MotionOptions().apply {
            if (config.wanderMeters > 0) load(RandomSettings(destination, config.wanderMeters, config.intervalMs,
                walkSpeedKmh = config.walkSpeedKmh))
        }
    }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var interval by rememberSaveable {
        mutableFloatStateOf(if (config.wanderMeters > 0) 1f else (config.intervalMs / 1000f).coerceIn(0.2f, 10f))
    }
    var routeId by rememberSaveable { mutableStateOf(config.routeId ?: routes.firstOrNull()?.id) }
    var speed by rememberSaveable { mutableFloatStateOf(if (config.routeId == null) routes.firstOrNull()?.playback?.speedKmh ?: config.speedKmh else config.speedKmh) }
    var repeat by rememberSaveable { mutableStateOf(if (config.routeId == null) routes.firstOrNull()?.playback?.loop ?: false else config.repeat) }
    val center = coordinates(lat, lon)
    val route = routes.firstOrNull { it.id == routeId }?.takeIf { it.points.size >= 2 }
    val canRepeatTrip = route?.settings()?.canRepeat() == true
    val target = if (kind == 2) route?.points?.firstOrNull() else coordinates(targetLat, targetLon)
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var targetChosen by rememberSaveable { mutableStateOf(existing != null) }
    fun next() {
        if (center == null || name.isBlank()) return
        if (!targetChosen) {
            targetLat = lat
            targetLon = lon
        }
        showPlan()
        switchStep(1)
    }
    val entry = center ?: initial
    val point = target ?: destination
    var locating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    if (choosing) PointDialog(vm,
        if (step == 0) "Entry center" else if (kind == 1) "Wander area" else "Hold location",
        if (step == 0) entry else point, allowAreas = step == 1 && kind == 1, dismiss = { choosing = false }
    ) { selected, area ->
        if (step == 0) {
            lat = selected.latitude.coordinateText()
            lon = selected.longitude.coordinateText()
            measuring = false
            error = ""
        } else {
            targetChosen = true
            targetLat = selected.latitude.coordinateText()
            targetLon = selected.longitude.coordinateText()
            if (area != null) movement.load(area)
        }
        showPlan()
        choosing = false
    }
    val scene = if (step == 0) MapScene(entry, mapZoom(entry, radius * 1.8),
        markers = listOf("Entry" to entry), circles = listOf(Triple(entry, radius, ENTRY_FILL)),
        search = !measuring,
        select = if (locating) null else { pin ->
            error = ""
            if (measuring) {
                val meters = entry.distanceMetersTo(pin).roundToInt()
                if (meters >= 10) radius = meters.toDouble().coerceAtMost(WORLD_RADIUS_METERS)
                else error = "Choose an edge at least 10 m from the center."
            } else {
                lat = pin.latitude.coordinateText()
                lon = pin.longitude.coordinateText()
            }
        })
    else automationMap(point, if (kind == 1) movement.radius else 0.0,
        route.takeIf { kind == 2 },
        select = if (kind == 2) null else { fix ->
            targetChosen = true
            targetLat = fix.latitude.coordinateText()
            targetLon = fix.longitude.coordinateText()
        })
    key(step) {
        ModeLayout(scene, if (step == 0) "1 of 2 · Entry area" else "2 of 2 · Automation",
            if (step == 0) "Real GPS · ${radiusLabel(radius)}" else "On entry to ${name.trim()}",
            openByDefault = true, quick = {
                if (step == 1) ChoiceBar(listOf("Hold", "Wander", "Saved trip"), kind) { index ->
                    showPlan()
                    if (index == 2 && route == null && config.routeId == null) {
                        routeId = routes.firstOrNull()?.id
                        speed = routes.firstOrNull()?.playback?.speedKmh ?: 40f
                        repeat = routes.firstOrNull()?.playback?.loop ?: false
                    }
                    kind = index
                }
            }, details = {
            if (step == 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(!measuring, { measuring = false; error = ""; showPlan() }, label = { Text("Center") })
                    FilterChip(measuring, { measuring = true; error = ""; showPlan() },
                        enabled = !locating && center != null, label = { Text("Set edge") })
                    TextButton(enabled = gpsEnabled && !locating, onClick = {
                        locating = true
                        error = ""
                        scope.launch {
                            val fix = try { vm.devicePoint() } catch (_: SecurityException) { null }
                                catch (_: IllegalStateException) { null }
                            if (fix != null) {
                                showPlan()
                                measuring = false
                                lat = fix.latitude.coordinateText()
                                lon = fix.longitude.coordinateText()
                            }
                            else error = "No fresh GPS fix. Check precise location or enter coordinates."
                            locating = false
                        }
                    }) { Text(if (locating) "Locating…" else "Use GPS") }
                }
                Text(if (measuring) "Tap the edge to resize the circle. The center stays fixed."
                    else if (radius >= WORLD_RADIUS_METERS) "Starts on the first precise device fix. Use Resume zones after a manual override."
                    else "Tap to move the center. A real GPS fix inside the circle triggers the action.",
                    style = MaterialTheme.typography.bodyMedium)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                Surface(onClick = { choosing = true }, enabled = !locating, modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.shortLabel(), Modifier.weight(1f), color = entryColor,
                            style = MaterialTheme.typography.bodyMedium)
                        Text("Edit center", color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge)
                    }
                }
                RadiusControl("Entry radius", radius, 10.0) {
                    radius = it
                    error = ""
                    showPlan()
                }
                OutlinedTextField(name, { name = it.take(60) }, label = { Text("Zone name") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true)
            } else {
                if (kind == 2) {
                    Text("Choose a saved route. Playback starts at its first point and follows its stops offline.")
                    if (routes.isEmpty()) Text("Save a trip in Route first.", color = MaterialTheme.colorScheme.secondary)
                    routes.forEach { item ->
                        FilterChip(selected = routeId == item.id, onClick = {
                            showPlan()
                            routeId = item.id
                            speed = item.playback?.speedKmh ?: 40f
                            repeat = item.playback?.loop ?: false
                        }, label = { Text(item.name) })
                    }
                    if (route != null) {
                        val profile = route.settings().travel
                        Text("${profile.label} · ${route.points.size} points", color = destinationColor)
                        AreaSlider("Cruise speed", speed.coerceAtMost(profile.limit), 1f..profile.limit, "km/h") { speed = it }
                    }
                    if (route != null && !canRepeatTrip) {
                        Text("To repeat, enable Repeat route in Route and save the round trip.",
                            style = MaterialTheme.typography.bodySmall)
                    } else if (route != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Repeat route", Modifier.weight(1f))
                        Switch(repeat, { repeat = it }, Modifier.semantics { contentDescription = "Repeat route" })
                    }
                } else {
                    Surface(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Row(Modifier.padding(horizontal = 12.dp).heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(point.shortLabel(), Modifier.weight(1f), color = destinationColor,
                                style = MaterialTheme.typography.bodyMedium)
                            Text(if (kind == 0) "Edit target" else "Choose area",
                                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    if (kind == 1) {
                        MotionControls(movement, "Wander radius", compact = true, showPlan = showPlan)
                    } else {
                        Text("Tap the map to set the location to hold after entry.",
                            style = MaterialTheme.typography.bodyMedium)
                        AreaSlider("Update interval", interval, 0.2f..10f, "s") { interval = it }
                    }
                }
                Text(when {
                    existing?.enabled == false -> "Enable this zone to start watching for entry."
                    else -> "Enabled zones watch automatically for real GPS entry."
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }, actions = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = !saving, onClick = cancel) { Text(if (step == 0) "Cancel" else "Back") }
                Button(enabled = !saving && !locating && center != null && name.isNotBlank() && (step == 0 || target != null),
                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    onClick = {
                        if (step == 0) next()
                        else if (center != null && target != null) {
                            saving = true
                            val area = if (kind == 1) movement.settings(target) else null
                            val action = ZoneAction(
                                wanderMeters = area?.radiusMeters ?: 0.0,
                                intervalMs = area?.intervalMs ?: (interval * 1000).roundToInt().toLong(),
                                routeId = if (kind == 2) routeId else null,
                                speedKmh = speed.coerceAtMost(route?.settings()?.travel?.limit ?: 120f), repeat = repeat && canRepeatTrip,
                                walkSpeedKmh = area?.walkSpeedKmh ?: 0f
                            )
                            val item = TriggerZone(existing?.id ?: UUID.randomUUID().toString(), name.trim(), center,
                                radius, target, existing?.enabled ?: true, action)
                            scope.launch {
                                vm.saveZone(item) { done(item) }.join()
                                saving = false
                            }
                        }
                    }) { Text(if (step == 0) "Next · Automation" else "Save zone") }
            }
        })
    }
}
