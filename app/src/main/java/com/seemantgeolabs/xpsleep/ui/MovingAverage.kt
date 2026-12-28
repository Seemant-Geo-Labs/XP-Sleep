package com.seemantgeolabs.xpsleep.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.core.MovingAverage
import com.seemantgeolabs.xpsleep.core.TrendSeries

@Composable
internal fun chooseAverageWindow(range: Int): Int {
    if (range <= 7) return 0
    val choices = if (range > 30) listOf(0, 7, 30) else listOf(0, 7)
    val suggested = LocalSearchTarget.current == "Moving averages"
    var window by rememberSaveable { mutableIntStateOf(if (suggested) 7 else 0) }
    val days = window.takeIf { it in choices } ?: 0
    Choices(choices, days, { if (it == 0) "Daily only" else "$it-day average" }) { window = it }
    if (days > 0) {
        Hint("The bold line averages the last $days days. Each point needs a reading on that day and on at least half the days in the window.")
        Gap()
    }
    return days
}

@Composable
internal fun AverageReading(series: TrendSeries, line: MovingAverage, focus: Int) {
    val mean = line.points[focus]
    val window = "${line.days}-day average"
    if (mean != null) {
        StatLine("$window · ${mean.count} days", series.metric.format(mean.value))
        return
    }
    val reason = when {
        series.values[focus] == null -> "No reading on this day."
        focus + 1 < line.days -> "Select a later day for a full ${line.days}-day window."
        series.metric.clock -> "Needs ${line.minimum} days with similar clock times."
        else -> "Needs ${line.minimum} days with readings."
    }
    Hint("$window: $reason")
}

internal fun DrawScope.drawAverage(series: TrendSeries, line: MovingAverage, color: Color, background: Color) {
    val step = size.width / line.points.size
    var last = Offset.Zero
    for ((index, mean) in line.points.withIndex()) {
        if (mean == null) continue
        val current = Offset((index + 0.5f) * step, size.height * (1f - series.scale(mean.value)))
        val previous = line.points.getOrNull(index - 1)
        if (previous != null && series.connected(previous.value, mean.value)) {
            drawLine(background, last, current, 5.dp.toPx(), StrokeCap.Round)
            drawLine(color, last, current, 2.5.dp.toPx(), StrokeCap.Round)
        } else {
            drawCircle(background, 4.dp.toPx(), current)
            drawCircle(color, 2.5.dp.toPx(), current)
        }
        last = current
    }
}
