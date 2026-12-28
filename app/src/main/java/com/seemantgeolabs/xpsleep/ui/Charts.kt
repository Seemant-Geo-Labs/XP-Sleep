package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.core.*
import kotlin.math.*

@Composable
private fun phaseColors() = mapOf(
    Phase.AWAKE to palette.tertiary, Phase.MOVING to palette.secondary,
    Phase.QUIET to palette.primary, Phase.STILL to palette.primaryContainer,
    Phase.PAUSED to palette.outline, Phase.UNKNOWN to palette.surfaceContainerHighest,
)

@Composable
fun PhaseStrip(samples: List<Sample>, start: Long, end: Long) {
    val colors = phaseColors()
    val bands = remember(samples, colors) { samples.map { s ->
        Band(s.at, s.seconds, s.phase.label, s.phase.ordinal.coerceAtMost(4), colors.getValue(s.phase))
    } }
    TimeStrip(bands, start, end)
}

@Composable
fun ImportedStages(session: Session) {
    val stages = remember(session.events) { session.events.importedStages() }
    if (stages.isEmpty()) return
    val colors = mapOf(ImportedStage.AWAKE to palette.tertiary, ImportedStage.REM to palette.secondary,
        ImportedStage.LIGHT to palette.primary, ImportedStage.DEEP to palette.primaryContainer)
    val levels = listOf(ImportedStage.AWAKE, ImportedStage.REM, ImportedStage.LIGHT, ImportedStage.DEEP)
    val bands = remember(stages, colors) { stages.map {
        Band(it.start, it.seconds, it.stage.label, levels.indexOf(it.stage), colors.getValue(it.stage))
    } }
    Section("Imported stages")
    TimeStrip(bands, session.night.start, session.night.end)
    Gap()
    Hint("These estimates come from Sleep as Android. The chart shows intervals with both a start and an end.")
}

private data class Band(val at: Long, val seconds: Int, val label: String, val row: Int, val color: Color)

@Composable
private fun TimeStrip(bands: List<Band>, start: Long, end: Long) {
    val intervals = remember(bands) { bands.groupBy { it.label }.mapValues { (_, values) ->
        values.first().color to values.sumOf { it.seconds }
    } }
    val description = intervals.entries.joinToString { "${it.key}: ${secondsText(it.value.second)}" }
    val length = (end - start).coerceAtLeast(1).toFloat()
    Canvas(Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = description }) {
        bands.forEach { s ->
            val x = size.width * (s.at - start) / length
            val width = max(1f, size.width * s.seconds * 1000f / length)
            val top = size.height * s.row / 6f
            drawRect(s.color, Offset(x, top), Size(width, size.height - top))
        }
    }
    Gap(8)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((label, data) in intervals) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(data.first, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text("$label · ${secondsText(data.second)}", style = face.bodySmall, color = palette.onSurfaceVariant)
        }
    }
}

@Composable
fun SignalChart(session: Session) {
    val n = session.night
    val report = remember(session) { SensorReport(session) }
    val types = report.measured
    if (types.isEmpty() && report.absent.isEmpty()) return
    Section("Sensor readings")
    if (report.absent.isNotEmpty()) {
        Hint("No readings: ${report.absent.joinToString { it.label }}.", color = palette.tertiary)
        if (SignalMetric.HEART in session.requested) Hint("Bluetooth readings depend on the services your sensor supports.")
        Gap(8)
    }
    if (types.isEmpty()) return
    if (n.source == Source.TRACKED && report.gapSec > 0) Hint("No saved intervals for ${secondsText(report.gapSec)}.")
    if (n.source == Source.SLEEP_AS_ANDROID) Hint("Each interval shows the available imported readings. The gaps have no reading.")
    SensorExplorer(n, report)
}

@Composable
internal fun SignalCanvas(
    window: SignalWindow, report: SensorReport, trace: SignalTrace, label: String, time: Long, compact: Boolean,
    color: Color, select: (Long) -> Unit,
) {
    val selection = palette.tertiary
    val guide = palette.outlineVariant
    val scale = window.length.toDouble()
    Canvas(Modifier.fillMaxWidth().height(if (compact) 96.dp else 156.dp).semantics { contentDescription = label }
        .pointerInput(window, trace) {
            detectTapGestures { p ->
                select(window.at(p.x / size.width))
            }
        }) {
        fun x(at: Long) = (size.width * ((at - window.start) / scale)).toFloat().coerceIn(0f, size.width)
        for (i in 0..4) {
            val top = size.height * i / 4
            drawLine(guide, Offset(0f, top), Offset(size.width, top))
        }
        val selected = drawSignal(window, report.samples, trace, time, color, ::x)
        for (at in report.timeline.times) {
            if (at in window.start until window.end) {
                drawLine(selection, Offset(x(at), 0f), Offset(x(at), 5.dp.toPx()), 1.5.dp.toPx())
            }
        }
        drawLine(selection, Offset(x(time), 0f), Offset(x(time), size.height), 1.2.dp.toPx())
        selected?.let { drawCircle(selection, 4.dp.toPx(), Offset(x(time), it)) }
    }
}

private fun DrawScope.drawSignal(
    window: SignalWindow, samples: List<Sample>, trace: SignalTrace, time: Long, color: Color, x: (Long) -> Float,
): Float? {
    val line = Path()
    var previousEnd: Long? = null
    var selected: Float? = null
    for (i in trace.values.indices) {
        val sample = samples[i]
        if (sample.at >= window.end) break
        val stop = sample.at + sample.seconds * 1000L
        if (stop <= window.start) continue
        val value = trace.values[i] ?: continue
        val fraction = if (trace.high == trace.low) 0.5 else (value - trace.low) / (trace.high - trace.low)
        val y = size.height * (0.93f - 0.86f * fraction.toFloat())
        if (time in sample.at until stop) selected = y
        val start = x(sample.at)
        if (sample.at != previousEnd) {
            line.moveTo(start, y)
            drawCircle(color, 1.5.dp.toPx(), Offset(start, y))
        } else line.lineTo(start, y)
        // Each observation describes an interval. Leave unobserved time blank.
        line.lineTo(x(stop), y)
        previousEnd = stop
    }
    drawPath(line, color, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    return selected
}

@Composable
fun TrendChart(trends: Trends, filter: @Composable () -> Unit, open: (String) -> Unit) {
    val choices = remember(trends) { TrendMetric.entries.filter { metric -> trends.calendar.any { metric.reading(it) != null } } }
    var selected by rememberSaveable { mutableStateOf(TrendMetric.SLEEP) }
    var other by rememberSaveable { mutableStateOf<TrendMetric?>(null) }
    val metric = selected.takeIf { it in choices } ?: TrendMetric.SLEEP
    val series = remember(trends, metric) { TrendSeries(trends, metric) }
    val pair = remember(series, other) {
        other?.takeIf { it in choices && it != metric }?.let { TrendPair(series, TrendSeries(trends, it)) }
    }
    // Reuse the saved cursor only if the calendar still groups the same dates after a trip to Settings.
    var focus by key(trends.until, trends.days, trends.tag, trends.sleepDay) {
        rememberSaveable { mutableIntStateOf(series.latest) }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            MetricPicker(metric, choices) { next ->
                if (pair == null) focus = TrendSeries(trends, next).latest
                if (next == other) other = metric
                selected = next
            }
        }
        filter()
    }
    val i = focus.coerceIn(trends.calendar.indices)
    val averageDays = chooseAverageWindow(trends.days)
    ChartCanvas(series, i, palette.primary, pair != null, averageDays) { focus = it }
    if (choices.size > 1) {
        ComparisonMenu("Compare trends", choices - metric, pair?.second?.metric, TrendMetric::label) { other = it }
    }
    if (pair != null) {
        ChartCanvas(pair.second, i, palette.secondary, true, averageDays) { focus = it }
    }
    SelectedDay(series, pair, i) { focus = it }
    DayLinks(trends.calendar[i], open)
}

@Composable
private fun SelectedDay(series: TrendSeries, pair: TrendPair?, i: Int, seek: (Int) -> Unit) {
    val days = series.data.calendar
    val metric = series.metric
    val day = days[i]
    val date = day.date.format(stamp("EEE, MMM d"))
    val value = series.values[i]?.let { metric.format(it) } ?: "No reading"
    val detail = if (pair == null) {
        StatLine(date, value, palette.tertiary)
        "$date: $value"
    } else showPairedReadings(pair, i, date, value, seek)
    if (days.size > 1) Slider(i.toFloat(), { seek(it.roundToInt()) }, valueRange = 0f..days.lastIndex.toFloat(),
        steps = if (days.size <= 91) days.size - 2 else 0,
        modifier = Modifier.semantics { contentDescription = "Sleep day"; stateDescription = detail })
    if (pair != null) PairedMeans(pair)
    if (metric != TrendMetric.SLEEP || pair != null) Hint("Only daily sleep includes naps. Other readings use the longest night. Gaps mean no reading.")
    ChartExplanation(metric)
    if (pair != null) ChartExplanation(pair.second.metric)
}

@Composable
private fun ChartExplanation(metric: TrendMetric) {
    when (metric) {
        TrendMetric.REQUESTED -> Hint("This is how much snooze time you asked for. You may have woken earlier.")
        TrendMetric.EARLY -> Hint("How early the first smart alarm rang. Zero means it rang at the deadline or later.")
        TrendMetric.HRV_CHANGE -> Hint("Last quiet HRV minus first quiet HRV. Each half of the session needs five continuous minutes of quiet readings.")
        TrendMetric.HRV_LAST -> Hint("Average RMSSD in the last five-minute quiet window of nights with readings in both halves.")
        TrendMetric.AWAKE -> Hint("Includes settling time and pauses. Excludes unmeasured time.")
        TrendMetric.MIDPOINT -> Hint("Halfway between the recorded start and end of the night.")
        TrendMetric.ONSET -> Hint("When the first quiet or very still period began.")
        TrendMetric.OVERLAP -> Hint("The share of clock time in bed common to two consecutive nights. See Sleep windows for the recorded times.")
        TrendMetric.SHIFT -> Hint("The average of the bedtime and wake time differences from the previous night. Smaller changes mean steadier timing.")
        else -> Unit
    }
}

@Composable
internal fun MetricPicker(
    metric: TrendMetric, choices: List<TrendMetric>, description: String = "Change measure", select: (TrendMetric) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    TextButton({ expanded = true }, contentPadding = PaddingValues(0.dp)) {
        Text(metric.label, Modifier.weight(1f, false), style = face.titleMedium)
        Icon(Icons.Rounded.ArrowDropDown, description)
    }
    DropdownMenu(expanded, { expanded = false }) {
        for (item in choices) DropdownMenuItem(
            text = { Text(item.label) },
            onClick = { expanded = false; select(item) },
        )
    }
}

@Composable
private fun ChartCanvas(series: TrendSeries, focus: Int, color: Color, compact: Boolean, averageDays: Int, select: (Int) -> Unit) {
    val days = series.data.calendar
    val active = palette.tertiary
    val muted = palette.outlineVariant
    val goal = if (color == palette.secondary) palette.outline else palette.secondary
    val background = palette.surface
    val line = remember(series, averageDays) { if (averageDays == 0) null else MovingAverage(series, averageDays) }
    val summary = "${series.metric.label} over ${days.size} days. Use the slider to explore dates."
    Canvas(Modifier.fillMaxWidth().height(if (compact) 104.dp else 170.dp).semantics { contentDescription = summary }
        .pointerInput(series) { detectTapGestures { p -> select((p.x / size.width * days.size).toInt().coerceIn(days.indices)) } }) {
        drawValues(series, focus, if (line == null) color else color.copy(alpha = 0.7f), active, muted)
        series.reference?.let {
            val y = size.height * (1 - series.scale(it))
            drawLine(goal, Offset(0f, y), Offset(size.width, y), 1.3.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx())))
        }
        if (line != null) drawAverage(series, line, color, background)
        val value = series.values[focus]
        if (series.metric != TrendMetric.SLEEP || value == null) {
            val x = size.width * (focus + 0.5f) / days.size
            drawLine(active, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            if (value != null) drawCircle(active, 5.dp.toPx(), Offset(x, size.height * (1 - series.scale(value))))
        }
    }
    ChartLabels(series)
    if (line != null) AverageReading(series, line, focus)
}

private fun DrawScope.drawValues(series: TrendSeries, focus: Int, color: Color, active: Color, muted: Color) {
    val bars = series.metric == TrendMetric.SLEEP
    val step = size.width / series.values.size
    val w = (step * 0.68f).coerceAtMost(32.dp.toPx())
    val radius = min(w / 2, 6.dp.toPx())
    val path = Path()
    var prior: Double? = null
    for ((i, value) in series.values.withIndex()) {
        val x = (i + 0.5f) * step
        val h = if (value == null) 0f else size.height * series.scale(value)
        val c = when { i == focus -> active; value == null -> muted; else -> color }
        if (bars || value == null) {
            val height = h.coerceAtLeast(3.dp.toPx())
            drawRoundRect(c, Offset(x - w / 2, size.height - height), Size(w, height), CornerRadius(radius, radius))
            prior = null
        } else {
            val y = size.height - h
            if (prior != null && series.connected(prior, value)) path.lineTo(x, y) else path.moveTo(x, y)
            prior = value
            drawCircle(c, min(3.dp.toPx(), max(1.dp.toPx(), step * 0.2f)), Offset(x, y))
        }
    }
    drawPath(path, color, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
private fun ChartLabels(series: TrendSeries) {
    val days = series.data.calendar
    val prefix = if (series.metric == TrendMetric.SLEEP) "Goal" else "Avg"
    Gap(8)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        val format = stamp("MMM d")
        Hint(days.first().date.format(format))
        series.reference?.let {
            Text("$prefix ${series.metric.format(it)}", Modifier.weight(1f).padding(horizontal = 4.dp),
                color = palette.secondary, style = face.labelMedium, textAlign = TextAlign.Center)
        }
        Hint(days.last().date.format(format))
    }
}

@Composable
internal fun TrendMetric.format(value: Double) = when {
    clock -> clockLabel(value.roundToInt())
    this == TrendMetric.SLEEP -> minutesText(value.roundToInt())
    seconds -> secondsText(value.roundToInt())
    this == TrendMetric.RATING -> value.ratingText() + unit
    value % 1.0 != 0.0 -> value.oneDecimal() + unit
    else -> "${value.toInt()}$unit"
}

@Composable
private fun DayLinks(day: DayTotal, open: (String) -> Unit) {
    var list by remember { mutableStateOf(false) }
    val entries = day.nights
    if (entries.isEmpty()) return
    val label = if (entries.size == 1) "Open sleep report" else "View ${entries.size} entries"
    TextButton({ if (entries.size == 1) open(entries.single().id) else list = true },
        contentPadding = PaddingValues(0.dp)) { Text(label) }
    if (list) {
        AlertDialog(onDismissRequest = { list = false }, title = { Text(day.date.format(stamp("EEEE, MMM d"))) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (n in entries) {
                        val title = if (n.nap) "Nap" else "Night"
                        val times = "${timeLabel(n.start, n.zoneId)} – ${timeLabel(n.end, n.zoneId)}"
                        ListRow(null, "$title · ${secondsText(n.sleepSec)}", times) { list = false; open(n.id) }
                    }
                }
            }, confirmButton = { TextButton({ list = false }) { Text("Close") } })
    }
}
