package com.mockingbird.location.ui.components

import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.TextButton
import com.mockingbird.location.data.label
import android.content.Intent
import androidx.core.net.toUri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mockingbird.location.data.RunState
import com.mockingbird.location.data.SimulationMode
import com.mockingbird.location.data.SimulationSnapshot
import com.mockingbird.location.data.manualToolActive

@Composable
internal fun hasLocationAccess(): Boolean {
    val context = LocalContext.current
    fun granted() = androidx.core.content.ContextCompat.checkSelfPermission(
        context, android.Manifest.permission.ACCESS_COARSE_LOCATION
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    val access = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(granted()) }
    androidx.lifecycle.compose.LifecycleResumeEffect(context) {
        access.value = granted()
        onPauseOrDispose { }
    }
    return access.value
}

internal fun durationLabel(seconds: Long): String = when {
    seconds < 60 -> "$seconds s"
    seconds < 3600 -> "${seconds / 60} min ${seconds % 60} s"
    else -> "${seconds / 3600} h ${seconds / 60 % 60} min"
}

@Composable
fun StatusBanner(snapshot: SimulationSnapshot) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(16.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val context = LocalContext.current
        val location = hasLocationAccess()
        val interrupted = snapshot.runState == RunState.STOPPED && snapshot.message !in listOf("Stopped", "Idle")
        Text(
            when {
                snapshot.message == "Route finished" -> "Arrived"
                snapshot.runState != RunState.STOPPED -> "${snapshot.mode.label()} · ${snapshot.message}"
                !location -> "Location permission required"
                !snapshot.mockProviderReady -> "Set up mock location"
                interrupted -> "Location session stopped"
                else -> "Ready to simulate"
            },
            style = MaterialTheme.typography.titleMedium,
            color = if (snapshot.runState != RunState.STOPPED) androidx.compose.ui.graphics.Color(snapshot.report.state.color)
                else if (snapshot.mockProviderReady && location && !interrupted) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.secondary
        )
        if (interrupted) {
            Text(snapshot.message, color = MaterialTheme.colorScheme.error)
        }
        if (!location || !snapshot.mockProviderReady) {
            Text(if (!location) "Allow location access in Permissions."
                else androidx.compose.ui.res.stringResource(com.mockingbird.location.R.string.mock_provider_hint),
                style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = {
                val target = if (!location) Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:${context.packageName}".toUri())
                    else Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                try { context.startActivity(target) }
                catch (_: android.content.ActivityNotFoundException) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }) { Text(if (!location) "App settings" else "Developer options") }
        }
        if (snapshot.report.state == com.mockingbird.location.data.FixState.EXPOSED) {
            Text("Real location visible through ${snapshot.report.source}.", color = androidx.compose.ui.graphics.Color(snapshot.report.state.color))
        }
        snapshot.activatedZone?.let { Text("Triggered by $it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        snapshot.interruptedTool?.let {
            Text("${it.label()} resumes on exit.", style = MaterialTheme.typography.bodySmall)
        }
        if (snapshot.manualToolActive && snapshot.hasEnabledZones) {
            Text(if (snapshot.bypassedZoneIds.isNotEmpty()) "Manual override · current visit skipped"
                else "Watching for zone entry", style = MaterialTheme.typography.bodySmall)
        }
        if (snapshot.checkingGps) Text("Checking zones · Real GPS may be visible",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        else if (snapshot.waitingForZoneGps) Text("Waiting for a real fix to check zones",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        snapshot.activeRandom?.let { area ->
            snapshot.current?.let { current ->
                val offset = com.mockingbird.location.ui.screens.distanceLabel(area.origin.distanceMetersTo(current))
                val radius = com.mockingbird.location.ui.screens.radiusLabel(area.radiusMeters)
                val pace = if (area.walking) " · ${"%.1f".format(current.speedMps * 3.6)} km/h" else ""
                Text("$offset from center · $radius$pace",
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        snapshot.nextRandomSeconds?.let { seconds ->
            val remaining = com.mockingbird.location.ui.screens.intervalText(seconds)
            val label = if (snapshot.runState == RunState.PAUSED) "Timer paused" else "Next point in"
            Text("$label $remaining", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
        }
        snapshot.motion?.let {
            Text("$it · ${"%.1f".format((snapshot.current?.speedMps ?: 0f) * 3.6)} km/h",
                style = MaterialTheme.typography.labelLarge)
        }
        snapshot.progress?.let { trip ->
            androidx.compose.material3.LinearProgressIndicator(
                progress = { trip.fraction }, modifier = Modifier.fillMaxWidth(),
                color = androidx.compose.ui.graphics.Color(snapshot.report.state.color)
            )
            if (trip.remainingSeconds > 0L) {
                val remaining = if (snapshot.activeRoute?.loop == true) "until repeat" else "remaining"
                Text("${durationLabel(trip.remainingSeconds)} $remaining", style = MaterialTheme.typography.bodySmall)
            }
        }
        snapshot.current?.let {
            if (snapshot.mode == SimulationMode.FIXED) {
                Text("±${it.accuracy.toInt()} m · Altitude ${it.altitude.toInt()} m · Bearing ${it.bearing.toInt()}°",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val label = "Simulated target"
            Text("$label  ${"%.6f".format(it.latitude)}, ${"%.6f".format(it.longitude)}",
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun TransportControls(
    snapshot: SimulationSnapshot,
    tool: SimulationMode,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    startEnabled: Boolean = true
) {
    val allowed = snapshot.mockProviderReady && hasLocationAccess()
    val manualRun = if (snapshot.manualToolActive && snapshot.mode == tool) snapshot.runState else RunState.STOPPED
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (manualRun) {
            RunState.STOPPED -> {
                Button(onClick = onStart, enabled = startEnabled && allowed, modifier = Modifier.weight(1f)) {
                    Text("Start")
                }
            }
            RunState.RUNNING -> {
                FilledTonalButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                    Text("Pause")
                }
            }
            RunState.PAUSED -> if (snapshot.message != "Route finished") {
                Button(onClick = onResume, modifier = Modifier.weight(1f)) {
                    Text("Resume")
                }
            }
        }
        if (manualRun != RunState.STOPPED) OutlinedButton(onClick = onStop, modifier = Modifier.weight(1f)) {
            Text("Stop")
        }
    }
}

@Composable
fun CoordFields(
    lat: String,
    lon: String,
    onLat: (String) -> Unit,
    onLon: (String) -> Unit,
    label: String = "Coordinates"
) {
    Text(label, style = MaterialTheme.typography.titleMedium)
    if ((lat.isNotBlank() || lon.isNotBlank()) && parseCoord(lat, lon) == null) {
        Text("Latitude must be −90 to 90 and longitude −180 to 180.", color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = lat,
            onValueChange = onLat,
            label = { Text("Latitude") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f),
            singleLine = true
        )
        OutlinedTextField(
            value = lon,
            onValueChange = onLon,
            label = { Text("Longitude") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f),
            singleLine = true
        )
    }
}

@Composable
fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    valueText: String
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, style = MaterialTheme.typography.labelLarge)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

/** Stable editing precision independent of the phone's numeral system. */
internal fun Double.coordinateText(): String = "%.6f".format(java.util.Locale.ROOT, this)

fun parseCoord(lat: String, lon: String): Pair<Double, Double>? {
    val a = lat.trim().replace(',', '.').toDoubleOrNull() ?: return null
    val b = lon.trim().replace(',', '.').toDoubleOrNull() ?: return null
    if (a !in -90.0..90.0 || b !in -180.0..180.0) return null
    return a to b
}

