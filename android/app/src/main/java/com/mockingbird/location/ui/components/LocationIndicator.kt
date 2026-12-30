package com.mockingbird.location.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mockingbird.location.data.*
import com.mockingbird.location.data.label

internal val LocalSimulation = compositionLocalOf { SimulationSnapshot() }

private fun SimulationSnapshot.statusText(): String {
    val name = when {
        mode == SimulationMode.IDLE -> "Off"
        activatedZone != null -> "Zone"
        else -> mode.label()
    }
    val fix = when {
        report.state == FixState.EXPOSED -> "Real visible"
        report.state == FixState.CONNECTING && mode == SimulationMode.IDLE -> "Finding GPS"
        report.state == FixState.CONNECTING && current != null -> "Verifying"
        message == "Route finished" -> "Arrived"
        runState == RunState.PAUSED -> "Paused"
        mode == SimulationMode.WATCH && report.state == FixState.REAL -> "Watching"
        report.state == FixState.REAL -> "Real GPS"
        else -> report.state.label
    }
    return "$name · $fix"
}

@Composable
internal fun LocationIndicator(onLocate: ((GeoPoint) -> Unit)? = null) {
    val snapshot = LocalSimulation.current
    val report = snapshot.report
    val color = Color(report.state.color)
    var details by remember { mutableStateOf(false) }
    Surface(onClick = { details = true }, color = color.copy(alpha = 0.12f), shape = RoundedCornerShape(24.dp)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(9.dp).background(color, CircleShape))
            Text(snapshot.statusText(), style = MaterialTheme.typography.labelMedium, color = color,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (details) AlertDialog(onDismissRequest = { details = false }, title = { Text(snapshot.statusText()) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                report.point?.let { point ->
                    Text("%.6f, %.6f".format(point.latitude, point.longitude), style = MaterialTheme.typography.titleMedium)
                    val now by produceState(android.os.SystemClock.elapsedRealtime()) {
                        while (true) {
                            kotlinx.coroutines.delay(1000L)
                            value = android.os.SystemClock.elapsedRealtime()
                        }
                    }
                    val age = ((now - report.elapsedMs) / 1000).coerceAtLeast(0)
                    Text("${report.source.uppercase()} · ${if (age < 60) "$age s" else "${age / 60} min"} ago")
                }
                for (state in FixState.entries) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(10.dp).background(Color(state.color), CircleShape))
                        Text(when (state) {
                            FixState.REAL -> "Last device fix while simulation is off"
                            FixState.CONNECTING -> "Waiting for a matching GPS reading"
                            FixState.EXPOSED -> "A real fix is visible during simulation"
                            FixState.SIMULATED -> "Android GPS matches the simulation"
                        }, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text("This checks location readings available to Mockingbird. Other apps may see different location sources.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            if (onLocate != null && report.point != null) TextButton(onClick = {
                details = false
                onLocate(report.point)
            }) { Text("Show on map") }
        },
        dismissButton = { TextButton(onClick = { details = false }) { Text("Close") } })
}
