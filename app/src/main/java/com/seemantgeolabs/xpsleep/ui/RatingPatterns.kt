package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.core.*
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val RATING_PATTERNS = "Morning rating patterns"

@Composable
internal fun RatingPatterns(data: Trends, open: (String) -> Unit) {
    val count = data.nights.count { it.morningRating != null }
    val summary = if (count == 0) "Compare how rested you felt with when and how long you slept"
        else "${quantity(count, "rated night")} · Bedtime, sleep length and wake time"
    Fold(Icons.Rounded.ScatterPlot, RATING_PATTERNS, summary) {
        if (count == 0) {
            Hint("Rate a main sleep in its report or choose a period with ratings. Naps stay out of this chart.")
            data.nights.lastOrNull()?.let { last ->
                TextButton({ open(last.id) }) { Text("Open latest night in this period") }
            }
        } else PatternControls(data, open)
    }
}

@Composable
private fun PatternControls(data: Trends, open: (String) -> Unit) {
    var axis by rememberSaveable { mutableStateOf(RatingAxis.BED) }
    var group by rememberSaveable { mutableStateOf(RatingGroup.ALL) }
    Choices(RatingAxis.entries, axis, RatingAxis::label) { axis = it }
    Choices(RatingGroup.entries, group, RatingGroup::label) { group = it }
    val pattern = remember(data, axis, group) { RatingPattern(data, axis, group) }
    if (pattern.points.isEmpty()) {
        Hint("No ratings for these days. Choose All days or a longer period.")
        return
    }
    val total = quantity(pattern.points.size, "rated night")
    Gap(8)
    Text("Morning rating · $total", style = face.titleMedium)
    Hint("Each dot represents the longest main sleep on one day. Tap a dot or step through the dates.")
    Gap()
    key(data.days, data.until, data.tag, group) { ExploreRatings(pattern, open) }
    PatternSummary(pattern)
}

@Composable
private fun ExploreRatings(pattern: RatingPattern, open: (String) -> Unit) {
    val points = pattern.points
    var selected by rememberSaveable { mutableStateOf(points.last().id) }
    val index = points.indexOfFirst { it.id == selected }.takeIf { it >= 0 } ?: points.lastIndex
    val point = points[index]
    val seek: (Int) -> Unit = { selected = points[it].id }
    RatingPlot(pattern, point, seek)
    val date = point.date.format(stamp("EEE, MMM d"))
    val time = pattern.axis.format(point.minutes)
    val stars = "${point.rating.ratingText()} / 5"
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PaddedIcon(Icons.Rounded.ChevronLeft, "Earlier rated night", index > 0) { seek(index - 1) }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(date, style = face.titleSmall, color = palette.tertiary)
            Text("$time · $stars", style = face.titleMedium)
        }
        PaddedIcon(Icons.Rounded.ChevronRight, "Later rated night", index < points.lastIndex) { seek(index + 1) }
    }
    if (points.size > 1) Slider(index.toFloat(), { seek(it.roundToInt()) }, valueRange = 0f..points.lastIndex.toFloat(),
        steps = if (points.size <= 91) points.size - 2 else 0,
        modifier = Modifier.semantics {
            contentDescription = "Rated night"
            stateDescription = "$date, ${pattern.axis.label}: $time, $stars"
        })
    TextButton({ open(point.id) }, contentPadding = PaddingValues(0.dp)) { Text("Open rated night") }
}

@Composable
private fun RatingAxis.format(minutes: Double) =
    if (this == RatingAxis.LENGTH) secondsText((minutes * 60).roundToInt()) else clockLabel(minutes.roundToInt())

@Composable
private fun RatingPlot(pattern: RatingPattern, point: RatingPoint, seek: (Int) -> Unit) {
    val chartHeight = 168.dp
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.height(chartHeight + 22.dp), Arrangement.SpaceBetween, Alignment.End) {
            Hint("5")
            Hint("2.5")
            Hint("0")
        }
        RatingDots(pattern, point, Modifier.weight(1f).height(chartHeight).padding(horizontal = 10.dp), seek)
    }
    val fixed = pattern.left == pattern.right
    Row(Modifier.fillMaxWidth().padding(start = 26.dp),
        horizontalArrangement = if (fixed) Arrangement.Center else Arrangement.SpaceBetween) {
        Hint(pattern.axis.format(pattern.left))
        if (!fixed) Hint(pattern.axis.format(pattern.right))
    }
    Gap()
}

private fun RatingPattern.position(point: RatingPoint, width: Float, height: Float) =
    Offset(fraction(point) * width, (1 - point.rating.toFloat() / 5) * height)

@Composable
private fun RatingDots(pattern: RatingPattern, point: RatingPoint, modifier: Modifier, seek: (Int) -> Unit) {
    val dot = palette.primary
    val highlight = palette.tertiary
    val guide = palette.outlineVariant
    val fit = palette.secondary
    val select by rememberUpdatedState(seek)
    val summary = "Morning ratings by ${pattern.axis.label.lowercase()}. Use the arrows to explore each night."
    Canvas(modifier.semantics { contentDescription = summary }.pointerInput(pattern) {
        detectTapGestures { tap ->
            val nearest = pattern.points.indices.minBy { i ->
                val pos = pattern.position(pattern.points[i], size.width.toFloat(), size.height.toFloat())
                (tap - pos).getDistanceSquared()
            }
            select(nearest)
        }
    }) {
        for (i in 0..4) {
            val y = size.height * i / 4
            drawLine(guide, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        pattern.line?.let { line ->
            fun y(minutes: Double) = (1 - line.at(minutes).toFloat() / 5) * size.height
            clipRect {
                drawLine(fit, Offset(0f, y(pattern.left)), Offset(size.width, y(pattern.right)), 2.dp.toPx())
            }
        }
        for (night in pattern.points) {
            drawCircle(dot, 4.dp.toPx(), pattern.position(night, size.width, size.height), alpha = 0.8f)
        }
        val focus = pattern.position(point, size.width, size.height)
        drawCircle(highlight, 4.dp.toPx(), focus)
        drawCircle(highlight, 8.dp.toPx(), focus, style = Stroke(2.dp.toPx()))
    }
}

@Composable
private fun PatternSummary(pattern: RatingPattern) {
    when (pattern.issue) {
        RatingIssue.TOO_FEW -> Hint("A trend line needs at least ${RatingPattern.MIN_NIGHTS} rated nights. Try a longer period.")
        RatingIssue.SCATTERED -> Hint("These times span half a day or more. Try comparing workdays and free days separately.")
        RatingIssue.LITTLE_VARIATION -> Hint("A trend line needs an hour of spread and at least 30 minutes after leaving out the two extremes.")
        RatingIssue.UNSTEADY -> Hint("There’s no consistent direction. One night can change or erase the trend.")
        null -> {
            val slope = requireNotNull(pattern.line).starsPerHour
            val title = when (pattern.axis) {
                RatingAxis.BED -> "Per hour later to bed"
                RatingAxis.WAKE -> "Per hour later waking up"
                RatingAxis.LENGTH -> "Per extra hour asleep"
            }
            val sign = if (slope > 0) "+" else "−"
            val change = if (abs(slope) < 0.005) "Under 0.01 stars" else "$sign${abs(slope).ratingText()} stars"
            StatLine(title, change, palette.secondary)
            Hint("The line summarizes these ratings. Its direction holds when any one night is left out. Other factors can explain the pattern.")
        }
    }
}
