package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.core.*

@Composable
fun SleepWindows(data: Trends, open: (String) -> Unit) {
    val average = data.calendar.mapNotNull { it.timing?.overlap }.mean()
    val summary = average?.let { "$it% average overlap on consecutive nights" } ?: "Time in bed by sleep day"
    Fold(Icons.Rounded.ViewTimeline, "Sleep windows", summary) {
        key(data.until, data.days, data.tag, data.sleepDay) { WindowPage(data, open) }
    }
    HorizontalDivider(color = palette.outlineVariant)
}

@Composable
private fun WindowPage(data: Trends, open: (String) -> Unit) {
    val calendar = data.calendar
    val last = calendar.indexOfLast { it.nights.isNotEmpty() }.coerceAtLeast(0)
    var page by rememberSaveable { mutableIntStateOf((calendar.lastIndex - last) / 7) }
    val end = (calendar.size - page * 7).coerceIn(1, calendar.size)
    val from = (end - 7).coerceAtLeast(0)
    val days = calendar.subList(from, end)
    var focus by rememberSaveable(page) { mutableIntStateOf(days.indexOfLast { it.nights.isNotEmpty() }.coerceAtLeast(0)) }
    var noon by rememberSaveable { mutableStateOf(true) }
    val anchor = if (noon) 720 else 0
    val selected = focus.coerceIn(days.indices)
    Hint("Bars show time in bed on a 24-hour clock. The lower line shows naps. Tap a date to see the times.")
    Gap(8)
    Choices(listOf(true, false), noon, { if (it) "From noon" else "From midnight" }) { noon = it }
    WindowRange(days, from > 0, page > 0) { page += it }
    WindowAxis(anchor)
    Column(Modifier.selectableGroup()) {
        for ((index, day) in days.withIndex()) {
            WindowRow(day, anchor, index == selected) { focus = index }
        }
    }
    WindowDetails(days[selected], open)
    Gap()
}

@Composable
private fun WindowRange(days: List<DayTotal>, earlier: Boolean, later: Boolean, move: (Int) -> Unit) {
    val format = stamp("MMM d")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PaddedIcon(Icons.Rounded.ChevronLeft, "Earlier sleep windows", earlier) { move(1) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Text("${days.first().date.format(format)} – ${days.last().date.format(format)}", style = face.titleSmall)
        }
        PaddedIcon(Icons.Rounded.ChevronRight, "Later sleep windows", later) { move(-1) }
    }
}

@Composable
private fun WindowAxis(anchor: Int) {
    val short = LocalDensity.current.fontScale > 1.2f
    val midnight = if (short) "00:00" else "Midnight"
    val noon = if (short) "12:00" else "Noon"
    val middle = if (anchor == 720) midnight else noon
    val edge = if (anchor == 720) noon else midnight
    Row(Modifier.fillMaxWidth().padding(start = 72.dp, end = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(edge, color = palette.onSurfaceVariant, style = face.labelSmall)
        Text(middle, color = palette.secondary, style = face.labelSmall)
        Text(edge, color = palette.onSurfaceVariant, style = face.labelSmall)
    }
}

@Composable
private fun WindowRow(day: DayTotal, anchor: Int, selected: Boolean, select: () -> Unit) {
    val date = day.date.format(stamp("EEE, MMM d"))
    val inBed = day.nights.sumOf { it.totalSec }
    val detail = if (day.nights.isEmpty()) "No entries" else "${secondsText(inBed)} in bed, ${quantity(day.naps, "nap")}"
    val narrow = LocalDensity.current.fontScale > 1.2f
    val label = day.date.format(stamp(if (narrow) "d" else "EEE d"))
    val color = if (selected) palette.surfaceContainerHigh else palette.surface
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).background(color)
        .selectable(selected, role = Role.RadioButton, onClick = select)
        .semantics { contentDescription = "Sleep windows for $date. $detail." }.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(64.dp), color = if (selected) palette.tertiary else palette.onSurfaceVariant,
            style = face.labelMedium)
        WindowBars(day, anchor, selected, Modifier.weight(1f).height(40.dp))
    }
}

@Composable
private fun WindowBars(day: DayTotal, anchor: Int, selected: Boolean, modifier: Modifier) {
    val bars = remember(day.nights, anchor) { day.nights.map { it.nap to it.clockSpans(anchor) } }
    val night = if (selected) palette.tertiary else palette.primary
    val nap = palette.secondary
    val grid = palette.outlineVariant
    val center = palette.outline
    Canvas(modifier) {
        for (i in 0..4) {
            val x = size.width * i / 4
            drawLine(if (i == 2) center else grid, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        }
        drawLine(grid, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
        for ((isNap, spans) in bars) drawWindow(spans, isNap, if (isNap) nap else night)
    }
}

private fun DrawScope.drawWindow(spans: List<ClockSpan>, nap: Boolean, color: Color) {
    val top = if (nap) 27.dp.toPx() else 9.dp.toPx()
    val height = if (nap) 6.dp.toPx() else 15.dp.toPx()
    val minWidth = 2.dp.toPx().coerceAtMost(size.width)
    for (span in spans) {
        val width = (span.length.toFloat() / DAY * size.width).coerceAtLeast(minWidth)
        val x = (span.from.toFloat() / DAY * size.width).coerceAtMost(size.width - width)
        drawRoundRect(color, Offset(x, top), Size(width, height), CornerRadius(4.dp.toPx()))
    }
}

@Composable
private fun WindowDetails(day: DayTotal, open: (String) -> Unit) {
    Section(day.date.format(stamp("EEEE, MMM d")))
    var count by rememberSaveable(day.date) { mutableIntStateOf(5) }
    if (day.nights.isEmpty()) Hint("No matching entries on this date.")
    for (n in day.nights.sortedBy { it.start }.take(count)) {
        val times = "${timeLabel(n.start, n.zoneId)} – ${timeLabel(n.end, n.zoneId)}"
        val kind = if (n.nap) "Nap" else "Night"
        ListRow(if (n.nap) Icons.Rounded.Timer else Icons.Rounded.Bedtime, times,
            "$kind · ${secondsText(n.totalSec)} in bed", color = if (n.nap) palette.secondary else palette.primary) { open(n.id) }
    }
    if (count < day.nights.size) TextButton({ count += 5 }) { Text("Show more entries") }
    day.timing?.let { timing ->
        StatLine("Overlap with previous night", "${timing.overlap}%")
        Hint("Bedtime differed by ${minutesText(timing.bedtime)} and wake time by ${minutesText(timing.wake)}.")
        Gap(8)
        Hint("Overlap is the share of clock time common to both nights out of their combined time in bed. It uses the longest night on each sleep day.")
    }
}
