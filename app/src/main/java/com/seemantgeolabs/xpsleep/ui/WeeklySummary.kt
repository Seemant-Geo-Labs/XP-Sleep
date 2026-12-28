package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun WeeklySummary(vm: SleepModel, index: JournalDays, data: Trends) {
    if (index.first == null && LocalSearchTarget.current != "Weekly review") return
    val options = LocalPrefs.current.reports
    val review = remember(index, data.until, options, data.tag) { WeeklyReview(index, data.until, options, data.tag) }
    val sleep = review.changes[TrendMetric.SLEEP]
    val label = sleep?.difference?.roundToInt()?.let {
        when {
            it < 0 -> "${minutesText(-it)} less sleep per day"
            it > 0 -> "${minutesText(it)} more sleep per day"
            else -> "Same daily sleep average"
        }
    } ?: "7 days compared with the previous 60"
    Fold(Icons.Rounded.AutoGraph, "Weekly review", label) {
        val recent = rangeText(review.start, review.until)
        val earlier = rangeText(review.earlierStart, review.earlierEnd)
        Hint("Averages for $recent compared with $earlier.")
        if (data.tag != null) Hint("Both periods use your tag filter.")
        Gap()
        if (review.focus == null) {
            StatLine("Last 7 days", quantity(review.recentDays, "night"))
            StatLine("Previous 60 days", quantity(review.previousDays, "night"))
        } else {
            WeeklySuggestion(vm, review)
            Gap()
            WeeklyReading(review)
        }
        Gap()
        Hint("Each measure needs ${WeeklyReview.RECENT_MIN} recent nights and ${WeeklyReview.PREVIOUS_MIN} earlier nights. Days with overlaps or only naps are skipped. Daily sleep includes naps. Other readings use the longest night.")
    }
}

private fun rangeText(start: LocalDate, end: LocalDate): String {
    val from = stamp(if (start.year == end.year) "MMM d" else "MMM d, yyyy")
    return "${start.format(from)} – ${end.format(stamp("MMM d, yyyy"))}"
}

@Composable
private fun WeeklySuggestion(vm: SleepModel, review: WeeklyReview) {
    val focus = requireNotNull(review.focus)
    fun amount(metric: TrendMetric) = review.changes.getValue(metric).difference
    val observation = when (focus) {
        WeeklyFocus.GAPS -> "At least one period averaged 15 minutes or more without readings. Check gaps before comparing sleep times."
        WeeklyFocus.LATER_BEDTIME -> "You went to bed ${clockChange(amount(TrendMetric.BED).roundToInt())} and recorded less sleep. Try a wind-down reminder 15 minutes earlier."
        WeeklyFocus.EARLIER_MORNING -> "You woke ${clockChange(amount(TrendMetric.WAKE).roundToInt())} and recorded less sleep. Check whether your bedtime still leaves time for your goal."
        WeeklyFocus.SETTLING -> "Settling took ${secondsText(amount(TrendMetric.SETTLE).roundToInt())} longer on average. Try a short breathing exercise before bed."
        WeeklyFocus.SNOOZES -> "You requested ${secondsText(amount(TrendMetric.REQUESTED).roundToInt())} more snooze time per morning with an alarm. Check whether the first alarm is earlier than you need."
        WeeklyFocus.SHORTER -> "You recorded at least 30 minutes less sleep per day. Try a week with a little more time set aside for sleep."
        WeeklyFocus.LONGER -> "You recorded at least 30 minutes more sleep per day. Rate how you feel each morning to compare rest with sleep time."
        WeeklyFocus.RATING -> {
            val direction = if (amount(TrendMetric.RATING) > 0) "higher" else "lower"
            "Your average morning rating was ${abs(amount(TrendMetric.RATING)).oneDecimal()} points $direction. Tag routines to see what tends to coincide with better mornings."
        }
        WeeklyFocus.ROUTINE -> "Your daily sleep average stayed within 30 minutes of the earlier average. Compare other readings below."
    }
    Text(observation, style = face.bodyLarge)
    when (focus) {
        WeeklyFocus.GAPS -> TextButton({ vm.go(Page.SENSORS) }) { Text("Check tracking setup") }
        WeeklyFocus.SETTLING -> TextButton({ vm.go(Page.BREATH) }) { Text("Try guided breathing") }
        WeeklyFocus.SNOOZES -> TextButton({ vm.home(Page.ALARMS) }) { Text("Review alarms") }
        WeeklyFocus.LATER_BEDTIME, WeeklyFocus.EARLIER_MORNING ->
            TextButton({ vm.go(Page.GOALS) }) { Text("Review sleep schedule") }
        WeeklyFocus.SHORTER -> TextButton({ vm.go(Page.PERSONAL_GOAL) }) { Text("Open sleep challenge") }
        WeeklyFocus.RATING, WeeklyFocus.LONGER, WeeklyFocus.ROUTINE -> Unit
    }
}

@Composable
private fun WeeklyReading(review: WeeklyReview) {
    var chosen by rememberSaveable(review.focus) {
        mutableStateOf(when (review.focus) {
            WeeklyFocus.LATER_BEDTIME -> TrendMetric.BED
            WeeklyFocus.EARLIER_MORNING -> TrendMetric.WAKE
            WeeklyFocus.SETTLING -> TrendMetric.SETTLE
            WeeklyFocus.SNOOZES -> TrendMetric.REQUESTED
            WeeklyFocus.RATING -> TrendMetric.RATING
            else -> TrendMetric.SLEEP
        })
    }
    val changes = review.changes
    val change = changes[chosen] ?: changes.getValue(TrendMetric.SLEEP)
    val metric = change.metric
    Box { MetricPicker(metric, changes.keys.toList(), "Change weekly measure") { chosen = it } }
    StatLine("Last 7 days · ${quantity(change.recent.count, "night")}", metric.format(change.recent.value), palette.primary)
    StatLine("Previous 60 · ${quantity(change.previous.count, "night")}", metric.format(change.previous.value))
    if (metric.clock) Hint(clockChange(change.difference.roundToInt()))
    if (metric == TrendMetric.SNORING || metric == TrendMetric.SOUND) {
        Hint("Microphone placement and recording time can change these values.")
    }
}
