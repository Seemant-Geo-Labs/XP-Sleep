package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.core.*

@Composable
internal fun SensorExplorer(n: Night, report: SensorReport) {
    val types = report.measured
    var selected by rememberSaveable { mutableStateOf(types.first()) }
    var other by rememberSaveable { mutableStateOf<SignalMetric?>(null) }
    val type = selected.takeIf { it in types } ?: types.first()
    val trace = remember(report, type) { report.trace(type) }
    val second = remember(report, type, other) {
        other?.takeIf { it in types && it != type }?.let(report::trace)
    }
    var focus by rememberSaveable(n.start, n.end) { mutableLongStateOf(report.samples[trace.first].at) }
    var center by rememberSaveable(n.start, n.end) { mutableLongStateOf(focus) }
    var minutes by rememberSaveable(n.start, n.end) { mutableIntStateOf(0) }
    val window = remember(n.start, n.end, minutes, center) { SignalWindow.around(n, center, minutes) }
    val time = focus.coerceIn(window.start, window.end - 1)
    fun seek(value: Long) {
        focus = value
        if (value !in window.start until window.end) center = value
    }
    Choices(types, type, SignalMetric::label) { next ->
        if (second == null) seek(report.samples[report.trace(next).first].at)
        else if (next == second.metric) other = type
        selected = next
    }
    if (types.size > 1) ComparisonMenu("Compare readings", types - type, second?.metric, SignalMetric::label) { other = it }
    val shared = remember(trace, second) { second?.let(trace::shared) }
    if (shared != null) {
        Hint("Both readings in ${quantity(shared, "interval")}. The charts share a time scale. Each has its own range.")
        Gap()
    }
    ChartZoom(n, minutes) {
        center = time
        minutes = it
    }
    ReadingChart(window, report, trace, time, palette.primary, second != null, ::seek)
    if (second != null) ReadingChart(window, report, second, time, palette.secondary, true, ::seek)
    ChartTimes(n, window) { moved ->
        center = moved.start + moved.length / 2
        focus = time + (moved.start - window.start)
    }
    SelectedReading(n, report, window, time, trace, second, ::seek)
    TraceSummary(trace, ::seek)
    if (second != null) TraceSummary(second, ::seek)
    if (type.isBreathing || second?.metric?.isBreathing == true) {
        Hint("Movement, placement and sensor fit can affect readings. A gap means no reading. These charts cannot identify breathing pauses or diagnose a sleep disorder.")
    }
}

@Composable
private fun ChartZoom(n: Night, minutes: Int, change: (Int) -> Unit) {
    val zoom = listOf(0, 60, 15).filter { it * MINUTE < n.end - n.start }
    if (zoom.size < 2) return
    Choices(zoom, minutes, { if (it == 0) "Full session" else minutesText(it) }, change)
    if (minutes > 0) Hint("Ranges, counts and medians cover the full session.")
    Gap(8)
}

@Composable
private fun ChartTimes(n: Night, window: SignalWindow, move: (SignalWindow) -> Unit) {
    val earlier = window.shift(n, false)
    val later = window.shift(n, true)
    val zoomed = earlier != null || later != null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        if (zoomed) PaddedIcon(Icons.Rounded.ChevronLeft, "Earlier readings", earlier != null) { earlier?.let(move) }
        Hint(readingTime(n, window.start, false), Modifier.weight(1f, false))
        Spacer(Modifier.width(8.dp))
        Hint(readingTime(n, window.end, false), Modifier.weight(1f, false))
        if (zoomed) PaddedIcon(Icons.Rounded.ChevronRight, "Later readings", later != null) { later?.let(move) }
    }
}

@Composable
private fun SelectedReading(
    n: Night, report: SensorReport, window: SignalWindow, time: Long, trace: SignalTrace, second: SignalTrace?, seek: (Long) -> Unit,
) {
    val at = report.indexAt(time)
    val firstValue = trace.display(at)
    val secondValue = second?.display(at)
    val clock = readingTime(n, time)
    if (second == null) StatLine(clock, firstValue, palette.tertiary)
    else {
        Gap()
        Text(clock, style = face.titleMedium, color = palette.tertiary)
        StatLine(trace.metric.label, firstValue, palette.primary)
        StatLine(second.metric.label, requireNotNull(secondValue), palette.secondary)
    }
    val activity = report.timeline.activityAt(time)
    if (activity != null) Hint(activity)
    val sparse = at?.let { report.samples[it].sparse }.orEmpty()
    if (trace.metric in sparse || second != null && second.metric in sparse) {
        val labels = sparse.joinToString { it.label }
        Hint("Too few recent readings to estimate activity from: $labels.", color = palette.tertiary)
    }
    val detail = if (second == null) "" else ", ${second.metric.label}: $secondValue"
    if (report.samples.size > 1 || report.gapSec > 0 || report.timeline.times.isNotEmpty()) {
        ReadingTime(window, time, trace, "$clock, ${trace.metric.label}: $firstValue$detail", seek)
    }
    if (report.timeline.times.isNotEmpty()) EventTime(report.timeline, time, seek)
}

@Composable
private fun EventTime(timeline: SensorTimeline, time: Long, seek: (Long) -> Unit) {
    val previous = timeline.step(time, false)
    val next = timeline.step(time, true)
    val label = timeline.eventAt(time)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PaddedIcon(Icons.Rounded.ChevronLeft, "Earlier event", previous != null) { previous?.let(seek) }
        Hint(label?.let { "Event · $it" } ?: "Jump between events",
            Modifier.weight(1f).padding(horizontal = 8.dp), if (label == null) palette.onSurfaceVariant else palette.tertiary)
        PaddedIcon(Icons.Rounded.ChevronRight, "Later event", next != null) { next?.let(seek) }
    }
}

private val SignalMetric.isBreathing get() = this == SignalMetric.OXYGEN || this == SignalMetric.BREATH

private fun SignalTrace.display(index: Int?) =
    index?.let { values[it] }?.let { "${it.oneDecimal()}${metric.unit}" } ?: "No reading"

@Composable
private fun readingTime(n: Night, time: Long, seconds: Boolean = true): String {
    val local = time.local(n.zoneId)
    val suffix = if (seconds) ":ss" else ""
    val pattern = if (Local24.current) "HH:mm$suffix" else "h:mm$suffix a"
    val day = if (n.start.local(n.zoneId).toLocalDate() == n.date) "" else "MMM d · "
    return local.format(stamp(day + pattern + if (local.repeatedTime) " xxx" else ""))
}

@Composable
internal fun <T : Enum<T>> ComparisonMenu(
    title: String, types: List<T>, active: T?, label: (T) -> String, select: (T?) -> Unit,
) {
    fun name(item: T) = label(item).let { if (it == it.uppercase()) it else it.replaceFirstChar(Char::lowercase) }
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f, fill = false)) {
            TextButton({ open = true }, contentPadding = PaddingValues(0.dp)) {
                Text(if (active == null) title else "Compare with ${name(active)}", Modifier.weight(1f, false))
                Icon(Icons.Rounded.ArrowDropDown, null)
            }
            DropdownMenu(open, { open = false }) {
                for (metric in types) DropdownMenuItem(
                    text = { Text("Add ${name(metric)}") },
                    onClick = { open = false; select(metric) },
                )
            }
        }
        if (active != null) PaddedIcon(Icons.Rounded.Close, "Remove comparison") { select(null) }
    }
}

@Composable
private fun ReadingChart(
    window: SignalWindow, report: SensorReport, trace: SignalTrace, at: Long, color: Color, compact: Boolean, seek: (Long) -> Unit,
) {
    val type = trace.metric
    val label = "${type.label}: ${trace.low.oneDecimal()} to ${trace.high.oneDecimal()}${type.unit}"
    Hint(label, color = color)
    Hint("Readings in ${trace.count} of ${quantity(report.samples.size, "interval")}.")
    if (trace.sparseCount > 0) {
        Hint("Too few recent readings in ${quantity(trace.sparseCount, "interval")} to use this signal for sleep estimates.",
            color = palette.tertiary)
    }
    Gap(8)
    SignalCanvas(window, report, trace, label, at, compact, color, seek)
    Gap(8)
}

@Composable
private fun ReadingTime(window: SignalWindow, time: Long, trace: SignalTrace, label: String, seek: (Long) -> Unit) {
    val before = trace.step(time, false)
    val next = trace.step(time, true)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PaddedIcon(Icons.Rounded.SkipPrevious, "Previous reading", before != null) { before?.let(seek) }
        Slider((time - window.start).toFloat(), { seek((window.start + it.toLong()).coerceAtMost(window.end - 1)) },
            valueRange = 0f..(window.length - 1).toFloat(),
            modifier = Modifier.weight(1f).semantics { contentDescription = "Reading time"; stateDescription = label })
        PaddedIcon(Icons.Rounded.SkipNext, "Next reading", next != null) { next?.let(seek) }
    }
}

@Composable
private fun TraceSummary(trace: SignalTrace, seek: (Long) -> Unit) {
    if (trace.count < 2) return
    val type = trace.metric
    Hint("${type.label} median · ${trace.median.oneDecimal()}${type.unit}")
    if (trace.low == trace.high) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton({ seek(trace.lowestAt) }, contentPadding = PaddingValues(0.dp)) { Text("Lowest ${type.label.lowercase()}") }
        TextButton({ seek(trace.highestAt) }, contentPadding = PaddingValues(0.dp)) { Text("Highest ${type.label.lowercase()}") }
    }
}
