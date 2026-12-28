package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.core.*
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun PairedReadings(pair: TrendPair, i: Int, date: String, value: String, seek: (Int) -> Unit): String {
    val previous = pair.earlier(i)
    val next = pair.later(i)
    val first = pair.first.metric
    val second = pair.second.metric
    val reading = pair.second.values[i]?.let { second.format(it) } ?: "No reading"
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PaddedIcon(Icons.Rounded.ChevronLeft, "Earlier day with both readings", previous != null) { previous?.let(seek) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Text(date, style = face.titleMedium, color = palette.tertiary)
        }
        PaddedIcon(Icons.Rounded.ChevronRight, "Later day with both readings", next != null) { next?.let(seek) }
    }
    StatLine(first.label, value, palette.primary)
    StatLine(second.label, reading, palette.secondary)
    return "$date, ${first.label}: $value, ${second.label}: $reading"
}

@Composable
internal fun PairedMeans(pair: TrendPair) {
    val summary = when (pair.count) {
        0 -> "No day has both readings. Try another measure or a longer period."
        1 -> "Both readings on one day. Use the arrows to find it."
        else -> "Both readings on ${pair.count} days. Use the arrows to move between them."
    }
    Hint(summary)
    Hint("The charts share dates. Each has its own scale and uses all its readings.")
    if (pair.count < 2) return
    Gap(8)
    Fold(Icons.Rounded.CompareArrows, "Same-day averages", "Only the ${pair.count} days with both readings") {
        val first = pair.first.metric
        val second = pair.second.metric
        StatLine(first.label, pair.primary?.let { first.format(it.value) } ?: "Times vary", palette.primary)
        StatLine(second.label, pair.secondary?.let { second.format(it.value) } ?: "Times vary", palette.secondary)
        if (pair.primary == null || pair.secondary == null) Hint("The times vary too much for a typical hour.")
        Hint("These readings can vary together for many reasons.")
    }
}

@Composable
internal fun TagMeasures(data: Trends, name: String) {
    val rows = remember(data, name) { data.tagReadings(name) }
    var selected by rememberSaveable(name) { mutableStateOf(TrendMetric.SLEEP) }
    val row = rows.firstOrNull { it.metric == selected } ?: rows.first()
    val metric = row.metric
    Box {
        MetricPicker(metric, rows.map { it.metric }, "Change measure for $name") { selected = it }
    }
    StatLine("With tag · ${quantity(row.withTag.count, "night")}", metric.format(row.withTag.value), palette.primary)
    StatLine("Without tag · ${quantity(row.withoutTag.count, "night")}", metric.format(row.withoutTag.value))
    StatLine("Difference", row.change(), palette.secondary)
    if (metric.unit == "%") Hint("pp = percentage points")
    Gap(4)
    Hint("Each measure needs two nights with a reading in each group. Widely scattered clock times have no typical hour.")
}

private fun TagReading.change(): String {
    if (metric.clock) return clockChange(difference.roundToInt())
    val magnitude = abs(difference)
    val sign = when {
        difference > 0 -> "+"
        difference < 0 -> "−"
        else -> ""
    }
    val amount = when {
        metric.seconds -> secondsText(magnitude.roundToInt())
        metric == TrendMetric.SLEEP -> minutesText(magnitude.roundToInt())
        metric == TrendMetric.RATING -> magnitude.ratingText()
        metric.unit == "%" -> "${magnitude.oneDecimal()} pp"
        metric == TrendMetric.SCORE -> magnitude.oneDecimal()
        else -> magnitude.oneDecimal() + metric.unit
    }
    return sign + amount
}
