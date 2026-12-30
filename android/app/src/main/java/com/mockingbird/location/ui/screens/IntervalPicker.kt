package com.mockingbird.location.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

internal fun intervalText(total: Int) = listOfNotNull(
    (total / 3600).takeIf { it > 0 }?.let { "$it h" },
    (total / 60 % 60).takeIf { it > 0 }?.let { "$it min" },
    (total % 60).takeIf { it > 0 }?.let { "$it s" }
).joinToString(" ")

@Composable
internal fun IntervalPicker(seconds: Int, change: (Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface(onClick = { open = true }, modifier = Modifier.fillMaxWidth(),
        color = colors.surfaceContainerHigh, shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.padding(horizontal = 12.dp).heightIn(min = 54.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Schedule, null, tint = colors.primary)
            Text("Randomize every", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(intervalText(seconds), color = colors.primary, style = MaterialTheme.typography.titleSmall)
        }
    }
    if (open) Dialog(onDismissRequest = { open = false }) {
        IntervalDialog(seconds, cancel = { open = false }) { value ->
            change(value)
            open = false
        }
    }
}

@Composable
private fun IntervalDialog(initial: Int, cancel: () -> Unit, apply: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val hours = rememberLazyListState(initial / 3_600)
    val minutes = rememberLazyListState(initial / 60 % 60)
    val seconds = rememberLazyListState(initial % 60)
    val scope = rememberCoroutineScope()
    val hour = hours.centerValue()
    val fullDay = hour == 24
    val total = if (fullDay) 86_400 else hour * 3_600 + minutes.centerValue() * 60 + seconds.centerValue()
    val moving = hours.isScrollInProgress || minutes.isScrollInProgress || seconds.isScrollInProgress
    LaunchedEffect(fullDay) {
        if (fullDay) {
            minutes.scrollToItem(0)
            seconds.scrollToItem(0)
        }
    }
    Surface(Modifier.widthIn(max = 420.dp).fillMaxWidth(), shape = RoundedCornerShape(26.dp),
        color = colors.surfaceContainer, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Randomize every", style = MaterialTheme.typography.titleLarge)
                Text(if (total == 0) "Choose at least 1 second" else intervalText(total),
                    color = if (total == 0) colors.error else colors.primary, style = MaterialTheme.typography.titleMedium)
                Surface(color = colors.background, shape = RoundedCornerShape(18.dp)) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TimeWheel("Hours", "hr", hours, 24)
                        TimeWheel("Minutes", "min", minutes, if (fullDay) 0 else 59)
                        TimeWheel("Seconds", "sec", seconds, if (fullDay) 0 else 59)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    for (preset in listOf(1, 60, 3600, 86400)) {
                        TextButton(onClick = {
                            scope.launch {
                                hours.scrollToItem(preset / 3600)
                                minutes.scrollToItem(preset / 60 % 60)
                                seconds.scrollToItem(preset % 60)
                            }
                        }, contentPadding = PaddingValues(horizontal = 4.dp), modifier = Modifier.weight(1f)) {
                            Text(intervalText(preset))
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = cancel) { Text("Cancel") }
                Spacer(Modifier.width(12.dp))
                Button(enabled = !moving && total in 1..86_400, onClick = { apply(total) }) { Text("Apply") }
            }
        }
    }
}

// Symmetric content padding keeps the first and last values centered, too.
@Composable
private fun LazyListState.centerValue(): Int {
    val value by remember(this) {
        derivedStateOf {
            val first = firstVisibleItemIndex
            val size = layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: Int.MAX_VALUE
            if (firstVisibleItemScrollOffset > size / 2) first + 1 else first
        }
    }
    return value
}

@Composable
private fun RowScope.TimeWheel(label: String, shortLabel: String, state: LazyListState, max: Int) {
    val colors = MaterialTheme.colorScheme
    val current = state.centerValue().coerceIn(0, max)
    val scope = rememberCoroutineScope()
    val row = (34 * LocalDensity.current.fontScale).coerceAtLeast(48f).dp
    fun pick(index: Int): Boolean {
        val target = index.coerceIn(0, max)
        scope.launch { state.scrollToItem(target) }
        return true
    }
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(shortLabel, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        Box(Modifier.fillMaxWidth().height(row * 3).onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (event.key) {
                Key.DirectionUp -> pick(current - 1)
                Key.DirectionDown -> pick(current + 1)
                Key.MoveHome -> pick(0)
                Key.MoveEnd -> pick(max)
                else -> false
            }
        }.focusable(max > 0).clearAndSetSemantics {
            contentDescription = label
            stateDescription = "$current $shortLabel"
            if (max == 0) disabled() else {
                progressBarRangeInfo = ProgressBarRangeInfo(current.toFloat(), 0f..max.toFloat(), max - 1)
                setProgress { pick(it.roundToInt()) }
            }
        }, contentAlignment = Alignment.Center) {
            Surface(modifier = Modifier.fillMaxWidth().height(row), shape = RoundedCornerShape(12.dp),
                color = if (max > 0) colors.primaryContainer else colors.surfaceVariant) {}
            LazyColumn(Modifier.fillMaxSize(), state = state, userScrollEnabled = max > 0,
                contentPadding = PaddingValues(vertical = row),
                flingBehavior = rememberSnapFlingBehavior(lazyListState = state)) {
                items(if (max == 0) 60 else max + 1) { index ->
                    val selected = current == index
                    Box(Modifier.fillMaxWidth().height(row).clickable(enabled = max > 0) { pick(index) },
                        contentAlignment = Alignment.Center) {
                        if (max > 0 || index == 0) Text(index.toString().padStart(2, '0'), fontFamily = FontFamily.Monospace,
                            style = if (selected) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            color = if (selected && max > 0) colors.primary else colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
