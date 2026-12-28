package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import kotlin.math.abs

@Composable
fun ReportSettings(vm: SleepModel, options: ReportOptions) {
    val free = options.freeDays
    val label = if (free == 0 || free == 127) "No workweek comparison" else "Free days · ${dayLabel(free)}"
    Fold(Icons.Rounded.Insights, "Score and trends", label) {
        Text("Sleep score", style = face.titleMedium)
        val weight = options.durationWeight
        SliderRow("Duration", weight, 0..100, 5, "$weight points") { value ->
            vm.settings { it.copy(reports = it.reports.copy(durationWeight = value)) }
        }
        Hint("Efficiency accounts for the other ${100 - weight} points. This changes scores across your journal.")
        Gap()
        SleepDaySettings(vm, options.sleepDay)
        Gap()
        Text("Free days", style = face.titleMedium)
        Hint("Select mornings when you can usually wake without an alarm. Clear every day to turn off comparisons.")
        Weekdays(free) { mask -> vm.settings { it.copy(reports = it.reports.copy(freeDays = mask)) } }
        Gap()
    }
}

@Composable
fun MorningSummary(n: Night, history: List<Night>) {
    if (!n.eligible) {
        Gap()
        Hint(when {
            n.excluded -> "Excluded from trends. You can change this when editing the entry."
            n.totalSec < 60 -> "Trends skip entries shorter than one minute."
            !n.hasSleepEstimate -> "Trends skip this entry because it has no sleep estimate."
            else -> "Trends skip this entry because more than half the session is unmeasured."
        })
        return
    }
    if (n.nap) return
    val day = LocalPrefs.current.reports.sleepDay
    val result = remember(n, history, day) { JournalDays(history, day).morning(n) }
    val margin = n.sleepSec / 60 - n.goalMin
    val goal = when {
        margin == 0 -> "You met your sleep goal."
        margin > 0 -> "${minutesText(margin)} above your goal."
        else -> "${minutesText(-margin)} short of your goal."
    }
    Gap()
    Text(goal, style = face.titleMedium, color = palette.primary)
    n.reviewNote(result)?.let { note ->
        Gap(6)
        Hint(note.message())
    }
    if (result != null) EarlierNights(result)
}

@Composable
private fun EarlierNights(result: MorningComparison) {
    Gap()
    val difference = result.durationMin
    val message = when {
        difference > 0 -> "${minutesText(difference)} more sleep than usual"
        difference < 0 -> "${minutesText(-difference)} less sleep than usual"
        else -> "Your usual sleep duration"
    }
    Fold(Icons.Rounded.NightsStay, message, "Compared with ${result.count} earlier nights") {
        Hint("Each comparison needs readings from at least three earlier nights. It uses the longest night on each of the past 28 sleep days and skips days with overlaps.")
        result.bedShiftMin?.let { StatLine("Bedtime", clockChange(it)) }
        result.wakeShiftMin?.let { StatLine("Wake time", clockChange(it)) }
        result.latencyChangeSec?.let { StatLine("Time to settle", signed(it, secondsText(abs(it)))) }
        result.wakeCountChange?.let { StatLine("Awakenings", signed(it, abs(it).toString())) }
        result.pulseChange?.let { StatLine("Mean heart rate", signed(it, "${abs(it)} bpm")) }
        for (change in result.signals) {
            StatLine("${change.metric.title} · ${change.count} nights", change.label())
        }
        if (result.signals.isNotEmpty()) Hint("Only nights with a reading count. Sensor placement and time measured can vary.")
        Gap()
    }
    HorizontalDivider(color = palette.outlineVariant)
}

private fun RelativeReading.label(): String {
    val value = abs(delta)
    return signed(delta, when (metric) {
        MorningMetric.SNORE -> secondsText(value)
        MorningMetric.SOUND -> "$value dBFS"
        MorningMetric.LIGHT -> "$value lx"
        MorningMetric.HRV -> "$value ms"
        MorningMetric.OXYGEN -> "$value pp"
        MorningMetric.BREATH -> "$value / min"
    })
}

private fun ReviewNote.message() = when (this) {
    ReviewNote.INCOMPLETE -> "Gaps cover at least a tenth of this session. Check the timeline before comparing sleep times."
    ReviewNote.SETTLING -> "You settled at least 15 minutes later than usual after starting. Check the first part of the timeline."
    ReviewNote.INTERRUPTIONS -> "The estimate shows at least two more awakenings than usual. Review the awake periods below."
    ReviewNote.LATER_BED -> "You went to bed at least 30 minutes later than usual. A bedtime reminder can help you start earlier."
    ReviewNote.EARLIER_WAKE -> "Your wake time was at least 30 minutes earlier than usual. Allow extra time before an early alarm."
    ReviewNote.SHORT_WINDOW -> "Time in bed was at least 30 minutes shorter than your goal. Check the gap between bedtime and your alarm."
    ReviewNote.LONGER_REST -> "You logged at least 30 minutes more sleep than usual. Rate this morning to compare how you felt."
}

@Composable
fun SleepScore(n: Night) {
    val score = n.breakdown(LocalPrefs.current.reports.durationWeight) ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    Surface(onClick = { open = true }, shape = MaterialTheme.shapes.medium, color = palette.surfaceContainer) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Hint("Score")
                Icon(Icons.Rounded.Info, "Explain sleep score", Modifier.padding(start = 6.dp).size(16.dp),
                    tint = palette.onSurfaceVariant)
            }
            Text("${score.total} / 100", style = face.titleLarge, color = palette.primary)
        }
    }
    if (!open) return
    AlertDialog(onDismissRequest = { open = false }, title = { Text("Your score · ${score.total} / 100") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ScorePart("Duration", score.durationPoints, score.durationWeight,
                    "${secondsText(n.sleepSec)} of your ${minutesText(n.goalMin)} goal. Extra sleep earns no extra points.")
                Gap(18)
                val time = secondsText(n.totalSec - n.unknownSec)
                ScorePart("Efficiency", score.efficiencyPoints, score.efficiencyWeight,
                    "${n.efficiency}% asleep across $time in bed with known sleep status. Unmeasured time stays out of this calculation.")
                Gap(18)
                Hint("The total uses unrounded points. Change the weights in Settings → Score and trends. Your morning rating stays separate.")
            }
        },
        confirmButton = { TextButton({ open = false }) { Text("Done") } })
}

@Composable
private fun ScorePart(label: String, value: Int, limit: Int, text: String) {
    if (limit == 0) {
        StatLine(label, "No weight")
        return
    }
    StatLine(label, "$value / $limit", palette.primary)
    LinearProgressIndicator(progress = { value.toFloat() / limit }, Modifier.fillMaxWidth())
    Gap(8)
    Hint(text)
}

@Composable
fun RestDetails(session: Session) {
    val review = remember(session.samples) { NightReview(session.samples) }
    val longest = review.longest ?: return
    val n = session.night
    val span = "${atTime(n, longest.start)} – ${atTime(n, longest.end)}"
    Gap()
    Fold(Icons.Rounded.NightsStay, "Longest stretch of rest", "${secondsText(longest.seconds)} · $span") {
        StatLine("First rest", atTime(n, requireNotNull(review.onset)))
        StatLine("End of last rest", atTime(n, requireNotNull(review.lastRest)))
        StatLine("Awake between stretches", secondsText(requireNotNull(review.awakeBetween)))
        if (review.paused > 0) StatLine("Paused or settling", secondsText(review.paused))
        Hint("Each stretch starts with a quiet interval. Restless movement can continue it. After an awake period, a pause or a gap, the next quiet interval starts a new stretch.")
    }
}

internal fun clockChange(minutes: Int) = when {
    minutes > 0 -> "${minutesText(minutes)} later"
    minutes < 0 -> "${minutesText(-minutes)} earlier"
    else -> "Same time"
}

private fun signed(value: Int, text: String) = when {
    value > 0 -> "+$text"
    value < 0 -> "−$text"
    else -> "No change"
}
