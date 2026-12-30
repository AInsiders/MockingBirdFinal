package com.mockingbird.location.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mockingbird.location.data.FixState
import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.data.RandomSettings
import com.mockingbird.location.location.RandomMotion
import com.mockingbird.location.data.WORLD_RADIUS_METERS
import kotlin.math.ln
import kotlin.math.exp
import com.mockingbird.location.ui.AppViewModel
import com.mockingbird.location.ui.components.CoordFields
import com.mockingbird.location.ui.components.coordinateText
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.launch

internal val entryColor = Color(FixState.REAL.color)
internal val destinationColor = Color(FixState.SIMULATED.color)
internal const val ENTRY_FILL = 0x4272B8FF
internal const val AREA_FILL = 0x42CAACFF

internal fun RandomSettings.shortDescription(): String {
    val movement = if (walking) "Walk · ${"%.1f".format(walkSpeedKmh)} km/h"
        else "Scatter · every ${intervalText(intervalSeconds)}"
    return "${radiusLabel(radiusMeters)} · $movement"
}

@Stable
internal class MotionOptions {
    var radius by mutableDoubleStateOf(50.0)
    var walking by mutableStateOf(false)
    var speed by mutableFloatStateOf(5f)
    var interval by mutableIntStateOf(1)

    fun load(area: RandomSettings) {
        radius = area.radiusMeters.coerceIn(RandomMotion.MIN_RADIUS, WORLD_RADIUS_METERS)
        walking = area.walking
        speed = if (walking) area.walkSpeedKmh.coerceIn(1f, 12f) else 5f
        interval = area.intervalSeconds
    }

    fun settings(center: GeoPoint) = RandomSettings(center, radius,
        interval * 1_000L, walkSpeedKmh = if (walking) speed else 0f)

    companion object {
        val saver = listSaver<MotionOptions, Any>(
            save = { listOf(it.radius, it.walking, it.speed, it.interval) },
            restore = { data -> MotionOptions().apply {
                radius = data[0] as Double
                walking = data[1] as Boolean
                speed = data[2] as Float
                interval = data[3] as Int
            } }
        )
    }
}

@Composable
internal fun ChoiceBar(options: List<String>, index: Int, change: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.background, shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.fillMaxWidth().selectableGroup().padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEachIndexed { i, label ->
                val active = i == index
                Surface(modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp),
                    color = if (active) colors.primaryContainer else Color.Transparent,
                    contentColor = if (active) colors.primary else colors.onSurfaceVariant) {
                    Box(Modifier.selectable(active, role = Role.RadioButton, onClick = { change(i) })
                        .heightIn(min = 48.dp).padding(horizontal = 2.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                        Text(label, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/** The value doubles as a keyboard-accessible precise editor. Radius uses a finer scale near zero. */
@Composable
internal fun AreaSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    unit: String,
    change: (Float) -> Unit
) {
    val radius = unit == "m" && range.start >= 0
    val whole = unit == "m" || unit == "°"
    fun round(x: Float) = if (whole) x.roundToInt().toFloat() else (x * 10).roundToInt() / 10f
    fun number(x: Float) = if (whole) x.roundToInt().toString() else "%.1f".format(Locale.ROOT, x)
    val display = "${number(value)} $unit"
    val span = range.endInclusive - range.start
    val fraction = ((value - range.start) / span).coerceIn(0f, 1f)
    var editing by rememberSaveable(label) { mutableStateOf(false) }
    val edit: @Composable () -> Unit = {
        TextButton(onClick = { editing = true }, modifier = Modifier.semantics { contentDescription = "Edit $label" },
            contentPadding = PaddingValues(horizontal = 2.dp)) {
            Text(display, Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.labelLarge)
        }
    }
    val slider: @Composable (Modifier) -> Unit = { modifier ->
        Slider(if (radius) sqrt(fraction) else fraction, { input ->
            val fractionIn = if (radius) input * input else input
            change(round(range.start + span * fractionIn).coerceIn(range))
        }, modifier = modifier.semantics {
            contentDescription = label
            stateDescription = display
        })
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 282.dp && LocalDensity.current.fontScale <= 1.25f) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(86.dp))
                slider(Modifier.weight(1f))
                edit()
            }
        } else Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                edit()
            }
            slider(Modifier.fillMaxWidth())
        }
    }
    if (editing) {
        val text = number(value)
        var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
            mutableStateOf(TextFieldValue(text, TextRange(0, text.length)))
        }
        val focus = remember { FocusRequester() }
        val v = field.text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it in range }
        fun applyNumber() {
            v?.let { change(round(it)); editing = false }
        }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(label) },
            text = {
                OutlinedTextField(field, { field = it }, modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true, isError = v == null, suffix = { Text(unit) },
                    supportingText = { Text("Enter ${number(range.start)} to ${number(range.endInclusive)} $unit") },
                    keyboardOptions = KeyboardOptions(keyboardType = if (range.start < 0) KeyboardType.Ascii else if (whole) KeyboardType.Number else KeyboardType.Decimal,
                        imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { applyNumber() }))
                LaunchedEffect(focus) { focus.requestFocus() }
            },
            confirmButton = { TextButton(enabled = v != null, onClick = ::applyNumber) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
    }
}

internal fun distanceLabel(meters: Double): String = when {
    meters < 1_000 -> "${meters.roundToInt()} m"
    meters < 10_000 -> "%.2f km".format(meters / 1_000)
    meters < 100_000 -> "%.1f km".format(meters / 1_000)
    else -> "%,.0f km".format(meters / 1_000)
}

internal fun radiusLabel(meters: Double) =
    if (meters >= WORLD_RADIUS_METERS) "Whole world" else distanceLabel(meters)

/** Each scale decade gets the same travel. The exact editor preserves whole metres. */
@Composable
internal fun RadiusControl(label: String, meters: Double, minimum: Double, change: (Double) -> Unit) {
    var editing by rememberSaveable(label) { mutableStateOf(false) }
    val color = MaterialTheme.colorScheme
    val display = distanceLabel(meters)
    val span = ln(WORLD_RADIUS_METERS / minimum)
    val global = meters >= WORLD_RADIUS_METERS
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { editing = true }, modifier = Modifier.semantics {
                contentDescription = "Edit $label"
                stateDescription = display
            }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(display, Modifier.border(1.dp, color.outlineVariant, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Slider((ln(meters.coerceIn(minimum, WORLD_RADIUS_METERS) / minimum) / span).toFloat(),
                { ratio ->
                    change((minimum * exp(ratio * span)).roundToInt().toDouble().coerceIn(minimum, WORLD_RADIUS_METERS))
                }, modifier = Modifier.weight(1f).semantics {
                    contentDescription = label
                    stateDescription = display
                })
            var local by rememberSaveable { mutableDoubleStateOf(if (global) 150.0 else meters) }
            FilterChip(global, onClick = {
                if (global) change(local) else {
                    local = meters
                    change(WORLD_RADIUS_METERS)
                }
            }, label = { Text("Whole world") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = color.primaryContainer,
                    selectedLabelColor = color.primary), modifier = Modifier.semantics {
                contentDescription = "Whole world for $label"
            })
        }
    }
    if (editing) {
        val initial = meters.roundToInt().toString()
        var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
            mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
        }
        val focus = remember { FocusRequester() }
        val value = field.text.trim().toIntOrNull()?.toDouble()?.takeIf { it in minimum..WORLD_RADIUS_METERS }
        fun apply() {
            value?.let { change(it); editing = false }
        }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(label) },
            text = {
                OutlinedTextField(field, { field = it }, modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true, isError = value == null, suffix = { Text("m") },
                    supportingText = { Text("Enter ${minimum.toInt()} to ${WORLD_RADIUS_METERS.toInt()} m") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { apply() }))
                LaunchedEffect(focus) { focus.requestFocus() }
            },
            confirmButton = { TextButton(enabled = value != null, onClick = ::apply) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
    }
}

@Composable
internal fun MotionControls(options: MotionOptions, radiusLabel: String, compact: Boolean = false, showPlan: () -> Unit) {
    ChoiceBar(listOf("Walk", "Scatter"), if (options.walking) 0 else 1) { options.walking = it == 0 }
    if (!compact) Text(if (options.walking) "Move between points at a steady pace, slowing before each turn."
        else "Jump to a new point anywhere inside the circle.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    RadiusControl(radiusLabel, options.radius, RandomMotion.MIN_RADIUS) {
        options.radius = it
        showPlan()
    }
    if (options.walking) AreaSlider("Walking speed", options.speed, 1f..12f, "km/h") { options.speed = it }
    else IntervalPicker(options.interval) { options.interval = it }
}

@Composable
internal fun PointDialog(
    vm: AppViewModel, title: String, initial: GeoPoint?, allowAreas: Boolean,
    dismiss: () -> Unit, choose: (GeoPoint, RandomSettings?) -> Unit
) {
    val presets by vm.presets.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var lat by rememberSaveable { mutableStateOf(initial?.latitude?.coordinateText().orEmpty()) }
    var lon by rememberSaveable { mutableStateOf(initial?.longitude?.coordinateText().orEmpty()) }
    val point = coordinates(lat, lon)
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CoordFields(lat, lon, { lat = it }, { lon = it })
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            val gps = vm.devicePoint()
                            if (gps == null) error = "No fresh GPS reading. Check device location."
                            else choose(gps, null)
                        } catch (_: SecurityException) { error = "Allow precise location in app settings." }
                        catch (_: IllegalStateException) { error = "Enable device location to use GPS." }
                        finally { busy = false }
                    }
                }) { Text(if (busy) "Locating…" else "Use device GPS") }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                if (presets.isNotEmpty()) {
                    HorizontalDivider()
                    Text(if (allowAreas) "Saved pins and areas" else "Saved centers", style = MaterialTheme.typography.titleSmall)
                    presets.forEach { item ->
                        Surface(onClick = { choose(item.point, if (allowAreas) item.area else null) },
                            color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(12.dp)) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text(item.name, style = MaterialTheme.typography.titleSmall)
                                Text(if (allowAreas && item.area != null) item.area.shortDescription()
                                    else "${item.point.latitude.coordinateText()}, ${item.point.longitude.coordinateText()}",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = point != null && !busy, onClick = { point?.let { choose(it, null) } }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
internal fun CoverageDialog(vm: AppViewModel, dismiss: () -> Unit, choose: ((GeoPoint) -> Unit)?,
                            sample: ((List<GeoPoint>) -> Unit)? = null) {
    val regions = vm.atlas.regions
    var example by rememberSaveable { mutableStateOf(false) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(regions, query) {
        val search = query.trim()
        val country = when (search.uppercase()) { "USA" -> "US"; "UK" -> "GB"; else -> search.uppercase() }
        val codeMatch = regions.any { it.code == country }
        regions.filter { area ->
            if (codeMatch) return@filter area.code == country
            search.isBlank() || area.city.contains(search, true) || area.country.contains(search, true) ||
                area.subdivision.contains(search, true) || area.code.equals(search, true) || area.id.contains(search, true)
        }
    }
    AlertDialog(onDismissRequest = dismiss,
        title = { Text("Included areas") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sample != null) ChoiceBar(listOf("Start here", "Try a trip"), if (example) 1 else 0) {
                    example = it == 1
                }
                Text(when {
                    example -> "Preview a sample route using the selected travel mode."
                    choose != null -> "Start a new route draft on a street near the city center."
                    else -> "Each area includes streets and trails for offline use."
                }, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(query, { query = it.take(80) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    label = { Text("City, state or country") }, modifier = Modifier.fillMaxWidth())
                Text("${matches.size} of ${regions.size} areas · approximate widths",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (matches.isEmpty()) Text("World search still works outside these areas.")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 350.dp).weight(1f, fill = false)) {
                    items(matches, key = { it.id }) { area ->
                        Surface(onClick = {
                            if (example) sample?.invoke(area.example)
                            else choose?.invoke(area.example.firstOrNull() ?: area.center)
                        }, enabled = choose != null && (!example || area.example.size == 2),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text(area.city, style = MaterialTheme.typography.titleSmall)
                                    Text(area.subdivision.ifBlank { area.country }, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("${"%.1f".format(area.halfWidth / 500.0)} km", style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } })
}
