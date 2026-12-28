package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.core.*
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

private fun delta(min: Int) = if (min > 0) "+${minutesText(min)}" else minutesText(min)
private fun signed(value: Int) = if (value > 0) "+$value" else value.toString()

@Composable
fun TagFilter(tags: List<String>, active: String?, change: (String?) -> Unit) {
    if (tags.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    PaddedIcon(Icons.Rounded.FilterAlt, "Filter trends by tag") { open = true }
    if (!open) return
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(tags, query) { tags.filter { it.contains(query.trim().removePrefix("#"), true) } }
    AlertDialog(onDismissRequest = { open = false }, title = { Text("Filter by tag") },
        text = {
            Column {
                OutlinedTextField(query, { query = it.limitedTo(41) }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Find a tag") })
                Gap(8)
                if (matches.isEmpty()) Hint("No matching tags.")
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(matches, key = { it }) { item ->
                        ListRow(if (active == item) Icons.Rounded.Check else Icons.Rounded.Sell, item, null) {
                            change(item)
                            open = false
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ open = false; change(null) }) { Text("All tags") } },
        dismissButton = { TextButton({ open = false }) { Text("Cancel") } })
}

@Composable
fun MilestoneSummary(index: JournalDays, goal: Int, today: LocalDate) {
    val records = remember(index, goal, today) { Milestones(index, goal, today) }
    val first = records.first ?: return
    val latest = requireNotNull(records.latest)
    val count = quantity(records.logged, "recorded day")
    Fold(Icons.Rounded.EmojiEvents, "All-time milestones", "$count · Next: ${records.next}") {
        val format = stamp("MMM d, yyyy")
        Hint("${first.format(format)} – ${latest.format(format)}. Includes eligible entries across all dates and tags.")
        Gap()
        LinearProgressIndicator(progress = { records.logged.toFloat() / records.next }, Modifier.fillMaxWidth())
        StatLine("Days recorded", "${records.logged} of ${records.next}")
        StatLine("Days at your ${minutesText(goal)} goal", "${records.goals}")
        StatLine("Days with tracking", "${records.tracked}")
        StatLine("Days with a rating", "${records.rated}")
        StatLine("Days with tags", "${records.tagged}")
        StatLine("Dream journal days", "${records.dreams}")
        Section("Longest streaks")
        StreakRow("Recording sleep", records.recorded)
        StreakRow("Meeting your goal", records.onTarget)
        StreakRow("Consistent timing", records.routine)
        Hint("For consistent timing, bedtime and wake time each stay within 30 minutes of the previous night. A missing day breaks the streak.")
    }
}

@Composable
private fun StreakRow(label: String, streak: Streak?) {
    if (streak == null) return
    val format = stamp("MMM d, yyyy")
    StatLine(label, quantity(streak.length, "day"), palette.primary)
    Hint(if (streak.start == streak.end) streak.start.format(format)
        else "${streak.start.format(format)} – ${streak.end.format(format)}")
    Gap(8)
}

@Composable
fun SleepBalance(data: Trends) {
    val net = data.surplus - data.debt
    val label = if (net == 0) "On target" else "${delta(net)} over ${quantity(data.logged.size, "recorded day")}"
    Fold(Icons.Rounded.Balance, "Sleep balance", label) {
        val amounts = data.calendar.map { day -> if (day.nights.isEmpty()) null else (day.minutes - data.goal) * 60L }
        DifferenceGraph(amounts, data.start, data.until, "Difference from your daily goal. ${data.met} days at or above target.")
        StatLine("Above goal", minutesText(data.surplus), palette.primary)
        StatLine("Below goal", minutesText(data.debt), palette.tertiary)
        StatLine("Net difference", delta(net))
        Hint("Net difference subtracts shortfalls from extra sleep. The debt figure counts shortfalls alone.")
    }
}

@Composable
fun ComparePeriods(current: Trends, previous: Trends) {
    val before = previous.average ?: return
    val now = current.average ?: return
    Gap()
    val label = when {
        now == before -> "Same daily average"
        now > before -> "${minutesText(now - before)} more per day"
        else -> "${minutesText(before - now)} less per day"
    }
    Fold(Icons.AutoMirrored.Rounded.CompareArrows, "Previous ${current.days} days", label) {
        val range = "${previous.start.format(stamp("MMM d"))} – ${previous.until.format(stamp("MMM d"))}"
        Hint("Change from $range. You logged ${previous.logged.size} days then and ${current.logged.size} this period.")
        StatLine("Daily sleep", delta(now - before))
        val score = previous.score
        if (score != null && current.score != null) StatLine("Average score", signed(current.score - score))
        val efficiency = previous.efficiency
        if (efficiency != null && current.efficiency != null) {
            StatLine("Efficiency", "${signed(current.efficiency - efficiency)} pp")
            Hint("pp = percentage points")
        }
        if (previous.rating != null && current.rating != null) {
            val difference = current.rating - previous.rating
            val sign = if (difference > 0) "+" else ""
            StatLine("Morning rating", "$sign${difference.oneDecimal()}")
        }
    }
    HorizontalDivider(color = palette.outlineVariant)
}

@Composable
fun WeekPattern(data: Trends) {
    val days = data.weekdays
    if (days.size < 2) return
    Gap()
    Fold(Icons.Rounded.DateRange, "By day of the week", "Average sleep by weekday") {
        val max = maxOf(data.goal, days.maxOf { it.minutes }).toFloat()
        for (day in days) {
            val name = day.day.getDisplayName(TextStyle.FULL, Locale.getDefault())
            StatLine("$name · ${day.count}", minutesText(day.minutes))
            LinearProgressIndicator(progress = { day.minutes / max },
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                color = if (day.minutes >= data.goal) palette.primary else palette.secondary,
                trackColor = palette.surfaceContainerHighest)
            Gap(6)
        }
        Hint("The number next to each weekday counts recorded days. Daily totals include naps.")
        Gap()
    }
    HorizontalDivider(color = palette.outlineVariant)
}

@Composable
fun Consistency(rhythm: Rhythm) {
    if (rhythm.pairs > 0) {
        StatLine("Consistent nights", "${rhythm.consistent} of ${rhythm.pairs} pairs")
        Hint("Two nights in a row count when bedtimes and wake times each differ by 30 minutes or less.")
    }
    val estimate = rhythm.correctedMidpoint ?: return
    Gap()
    Fold(Icons.Rounded.SelfImprovement, "Chronotype estimate", "Free-day midpoint · ${clockLabel(estimate)}") {
        rhythm.workMidpoint?.let { StatLine("Workday midpoint", clockLabel(it)) }
        rhythm.freeMidpoint?.let { StatLine("Free-day midpoint", clockLabel(it)) }
        StatLine("Adjusted midpoint", clockLabel(estimate))
        Hint("Free days: ${dayLabel(rhythm.freeDays)}. The midpoint shifts earlier to account for catch-up sleep. Shift work, alarms and travel can make this estimate misleading.")
        Gap()
    }
    HorizontalDivider(color = palette.outlineVariant)
}

@Composable
fun TagInsights(data: Trends) {
    Section("Tags and sleep")
    TagCountInsights(data)
    val tags = data.tags
    if (tags.isEmpty()) {
        Hint("Log two nights with the same tag and two without it to compare sleep duration.")
        return
    }
    var count by rememberSaveable { mutableIntStateOf(6) }
    Hint("Compare the longest night on each day with and without a tag. Naps stay out of this comparison. Other factors can affect sleep too.")
    Gap(8)
    for (tag in tags.take(count)) key(tag.tag) {
        val rating = tag.differenceRating?.let { change ->
            val sign = if (change > 0) "+" else ""
            " · Rating $sign${change.oneDecimal()}"
        }.orEmpty()
        Fold(Icons.Rounded.Sell, "#${tag.tag}", "${tag.count} nights · ${delta(tag.differenceMin)}$rating") {
            TagMeasures(data, tag.tag)
        }
    }
    HorizontalDivider(color = palette.outlineVariant)
    if (tags.size > count) TextButton({ count += 10 }) { Text("Show more tags") }
}
