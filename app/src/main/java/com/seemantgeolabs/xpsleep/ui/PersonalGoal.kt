package com.seemantgeolabs.xpsleep.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import java.time.LocalDate
import kotlin.math.abs

@Composable
private fun target(goal: SleepGoal) = when (goal.metric) {
    GoalMetric.DURATION -> "Average ${minutesText(goal.target)} a day"
    GoalMetric.BEDTIME -> "In bed by ${clockLabel(goal.target)}"
}

@Composable
fun GoalLink(vm: SleepModel, goal: SleepGoal?) {
    val text = if (goal == null) "Try a bedtime or duration goal for 7, 14 or 30 days"
    else "${target(goal)} · ${goal.from.format(stamp("MMM d"))} – ${goal.until.format(stamp("MMM d"))}"
    ListRow(Icons.Rounded.Flag, "Sleep challenge", text, color = palette.tertiary) { vm.go(Page.PERSONAL_GOAL) }
}

@Composable
fun PersonalGoalScreen(vm: SleepModel, data: Library) {
    val goal = data.prefs.personalGoal
    val sleepDay = data.prefs.reports.sleepDay
    val today = sleepDay.dateAt(tick(MINUTE))
    var edit by rememberSaveable { mutableStateOf(false) }
    var clear by rememberSaveable { mutableStateOf(false) }
    BackHandler(edit) { edit = false }
    if (goal == null || edit) {
        GoalEditor(data.prefs, today, { edit = false }) { draft ->
            vm.work("Saving challenge", { vm.store.configure { it.copy(personalGoal = draft) } }) { edit = false }
        }
        return
    }
    val progress = remember(goal, data.history, today, sleepDay) { GoalProgress(goal, data.history, today, sleepDay) }
    Body {
        Text(target(goal), style = face.headlineMedium)
        Hint(dateRange(goal))
        if (goal.reason.isNotBlank()) { Gap(); Text(goal.reason) }
        Section(progress.heading())
        GoalGraph(progress)
        StatLine("Days recorded", "${progress.recorded} of ${goal.days}")
        StatLine("Days on target", "${progress.onTarget} of ${progress.recorded}")
        progress.dailyChangeSec?.let {
            StatLine("Daily average", changeText(it, goal.metric), palette.primary)
            StatLine("Total balance", changeText(progress.balanceSec, goal.metric))
        }
        GoalRules(goal)
        if (progress.conflicts > 0) {
            Gap()
            Banner("Some entries overlap. These days stay out of the average.", warn = true,
                action = "Review overlaps") { vm.go(Page.OVERLAPS) }
        }
        Gap()
        DayList(progress)
        Gap()
        Secondary("Edit challenge", Icons.Rounded.Edit) { edit = true }
        if (today >= goal.from) RestartChallenge(vm, goal, today)
        TextButton({ clear = true }) { Text("Remove challenge", color = palette.error) }
    }
    if (clear) Confirm("Remove this challenge?", "You’ll keep all journal entries, alarms and bedtime settings.",
        "Remove", { clear = false }, true) {
        clear = false
        vm.work("Removing challenge", { vm.store.configure { it.copy(personalGoal = null) } }, done = vm::back)
    }
}

@Composable
private fun RestartChallenge(vm: SleepModel, goal: SleepGoal, today: LocalDate) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    TextButton({ confirm = true }) { Text("Restart challenge") }
    if (!confirm) return
    val next = goal.restart(today)
    Confirm("Restart tomorrow?", "The same target will run ${dateRange(next)}. Your journal and schedule stay the same.",
        "Restart", { confirm = false }) {
        confirm = false
        vm.settings { it.copy(personalGoal = next) }
    }
}

@Composable
private fun GoalEditor(p: Preferences, today: LocalDate, cancel: () -> Unit, save: (SleepGoal) -> Unit) {
    val initial = p.personalGoal
    var metric by rememberSaveable { mutableStateOf(initial?.metric ?: GoalMetric.DURATION) }
    var sleep by rememberSaveable { mutableIntStateOf(initial?.takeIf { it.metric == GoalMetric.DURATION }?.target ?: p.goalMin) }
    var bed by rememberSaveable { mutableIntStateOf(initial?.takeIf { it.metric == GoalMetric.BEDTIME }?.target ?: p.bedtime) }
    var start by rememberSaveable { mutableLongStateOf(initial?.firstDay ?: today.plusDays(1).toEpochDay()) }
    var days by rememberSaveable { mutableIntStateOf(initial?.days ?: 14) }
    var reason by rememberSaveable { mutableStateOf(initial?.reason.orEmpty()) }
    val selected = if (metric == GoalMetric.DURATION) sleep else bed
    val goal = SleepGoal(metric, selected, start, days, reason.trim())
    val context = LocalContext.current
    Body {
        Hint("Choose one habit to follow in your journal. Your alarms, reminders and nightly goal stay the same.")
        Section("Your target")
        Choices(GoalMetric.entries, metric, { if (it == GoalMetric.DURATION) "Sleep duration" else "Bedtime" }) { metric = it }
        if (metric == GoalMetric.DURATION) SliderRow("Daily sleep", sleep, 60..960, 15, minutesText(sleep), ::minutesText) { sleep = it }
        else TimeRow("Target bedtime", bed, Icons.Rounded.Bedtime) { bed = it }
        Section("How long?")
        Choices(listOf(7, 14, 30), days, { "$it days" }) { days = it }
        ListRow(Icons.Rounded.DateRange, "First sleep day", dateRange(goal)) {
            context.pickDate(goal.from) { start = it.toEpochDay().coerceIn(0L, 47_500L) }
        }
        Gap()
        OutlinedTextField(reason, { reason = it.limitedTo(140) }, Modifier.fillMaxWidth(),
            label = { Text("Why this matters to me (optional)") }, maxLines = 3)
        Gap(18)
        GoalRules(goal)
        Gap(18)
        Primary(if (initial == null) "Start challenge" else "Save changes", Icons.Rounded.Flag) { save(goal) }
        if (initial != null) TextButton(cancel) { Text("Cancel") }
    }
}

private fun dateRange(goal: SleepGoal) = "${goal.from.format(stamp("MMM d, yyyy"))} – ${goal.until.format(stamp("MMM d, yyyy"))}"

@Composable
private fun GoalRules(goal: SleepGoal) {
    SleepDayCaption(LocalPrefs.current.reports.sleepDay)
    val rule = if (goal.metric == GoalMetric.BEDTIME) "Bedtime uses your longest night on each sleep day. Naps don’t count."
        else "Daily totals include naps. Days with overlapping entries stay out of the average."
    Hint("Meet your target on average across at least ${goal.required} of ${goal.days} days. $rule")
    Gap(6)
    Hint("Missing days, excluded entries, sessions under a minute and sessions with more than half the time unmeasured don’t count.")
}

private fun GoalProgress.heading() = when (state) {
    GoalState.UPCOMING -> "Starts ${goal.from.format(stamp("MMM d"))}"
    GoalState.WAITING -> "Waiting for your first entry"
    GoalState.ACTIVE -> "Day $elapsedDays of ${goal.days}"
    GoalState.REACHED -> "You reached your target"
    GoalState.SHORT -> "Below target"
    GoalState.INCOMPLETE -> "Too few recorded days"
}

private fun changeText(change: Long, metric: GoalMetric): String {
    if (change == 0L) return "On target"
    val amount = secondsText(abs(change).toInt())
    val words = if (metric == GoalMetric.BEDTIME) "earlier" to "later" else "over" to "short"
    return "$amount ${if (change > 0) words.first else words.second}"
}

@Composable
private fun DayList(progress: GoalProgress) {
    if (progress.elapsedDays == 0) return
    Fold(Icons.Rounded.DateRange, "Day by day", "Difference from target by sleep day") {
        for (day in progress.days.take(progress.elapsedDays).asReversed()) {
            val value = when {
                day.conflict -> "Overlap"
                day.changeSec == null -> "No entry"
                else -> changeText(day.changeSec, progress.goal.metric)
            }
            StatLine(day.date.format(stamp("EEE, MMM d")), value)
        }
    }
}

@Composable
private fun GoalGraph(progress: GoalProgress) {
    val goal = progress.goal
    if (progress.recorded == 0) return
    val description = "Daily difference from target. ${progress.onTarget} of ${progress.recorded} days on target. See Day by day for values."
    DifferenceGraph(progress.days.map { it.changeSec }, goal.from, goal.until, description)
}

@Composable
fun DifferenceGraph(changes: List<Long?>, start: LocalDate, end: LocalDate, description: String) {
    val guide = palette.outline
    val above = palette.primary
    val below = palette.tertiary
    val limit = changes.maxOf { abs(it ?: 0) }.coerceAtLeast(60)
    Canvas(Modifier.fillMaxWidth().height(116.dp).semantics { contentDescription = description }) {
        val width = size.width / changes.size
        val bar = minOf(width * 0.72f, 26.dp.toPx())
        val mid = size.height / 2
        drawLine(guide, Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx())
        changes.forEachIndexed { i, change ->
            val delta = change ?: return@forEachIndexed
            val x = width * (i + 0.5f)
            val height = (abs(delta) * mid / limit).coerceAtLeast(3.dp.toPx())
            val y = if (delta >= 0) mid - height else mid
            drawRoundRect(if (delta >= 0) above else below, Offset(x - bar / 2, y), Size(bar, height), CornerRadius(3.dp.toPx()))
        }
    }
    Gap(6)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Hint(start.format(stamp("MMM d")))
        Hint("Target", color = palette.primary)
        Hint(end.format(stamp("MMM d")))
    }
    Hint("Bars above the line meet the target. Gaps mean there’s no result for that day.")
    Gap()
}
