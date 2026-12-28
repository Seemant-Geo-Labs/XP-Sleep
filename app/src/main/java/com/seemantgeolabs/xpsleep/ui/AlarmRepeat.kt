package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

fun dayLabel(days: Int) = when (days) {
    0 -> "Once"
    31 -> "Weekdays"
    96 -> "Weekends"
    127 -> "Every day"
    else -> DayOfWeek.entries.filter { days and (1 shl it.ordinal) != 0 }
        .joinToString(", ") { it.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
}

fun Alarm.repeatLabel() = when {
    repeat.firstShift != null -> "${repeat.onDays} on, ${repeat.offDays} off"
    repeat.weeks == AlarmWeeks.EVERY -> dayLabel(days)
    days == 127 -> "Mon–Sun · ${repeat.weeks.label}"
    else -> "${dayLabel(days)} · ${repeat.weeks.label}"
}

@Composable
fun Schedule(a: Alarm, change: (Alarm) -> Unit) {
    val rotating = a.repeat.firstShift != null
    fun days(value: Int) = change(a.copy(days = value, skipDay = null, date = null, consumedDay = null, enabled = true,
        repeat = if (value == 0) RepeatRule() else a.repeat.copy(firstShift = null)))
    Section("Repeat")
    Choices(listOf(0, 31, 96, 127, -1), if (rotating) -1 else a.days, { if (it == -1) "Shift cycle" else dayLabel(it) }) {
        if (it != -1) days(it)
        else if (!rotating) change(a.copy(days = 127, date = null, consumedDay = null, skipDay = null, enabled = true,
            repeat = a.repeat.copy(firstShift = LocalDate.now().toEpochDay(), weeks = AlarmWeeks.EVERY, firstWeek = null)))
    }
    if (rotating) ShiftCycle(a.repeat) { change(a.copy(repeat = it, enabled = true, skipDay = null, consumedDay = null)) }
    else {
        Weekdays(a.days, ::days)
        if (a.days != 0) WeekInterval(a.repeat) { change(a.copy(repeat = it, enabled = true, skipDay = null)) }
    }
    if (a.days == 0) SpecificDate(a, change)
    else {
        PauseUntil(a.repeat) { change(a.copy(repeat = it, skipDay = null)) }
        DateChanges(a, change)
    }
}

@Composable
private fun WeekInterval(rule: RepeatRule, change: (RepeatRule) -> Unit) {
    val context = LocalContext.current
    val today = LocalDate.now()
    Fold(Icons.Rounded.DateRange, "Which weeks", rule.weeks.label) {
        Choices(AlarmWeeks.entries, rule.weeks, { it.label }) { weeks ->
            val first = if (weeks == AlarmWeeks.ALTERNATE) rule.firstWeek ?: today.toEpochDay() else null
            change(rule.copy(weeks = weeks, firstWeek = first))
        }
        Gap(6)
        when (rule.weeks) {
            AlarmWeeks.EVERY -> Hint("Repeat on your selected days each week.")
            AlarmWeeks.ALTERNATE -> {
                val day = LocalDate.ofEpochDay(requireNotNull(rule.firstWeek))
                val monday = day.minusDays(day.dayOfWeek.ordinal.toLong())
                Hint("Choose a date in the first active week. Weeks run from Monday to Sunday.")
                ListRow(Icons.Rounded.Event, "First active week",
                    "${monday.format(stamp("MMM d"))} – ${monday.plusDays(6).format(stamp("MMM d, yyyy"))}") {
                    context.pickDate(day) { change(rule.copy(firstWeek = it.toEpochDay())) }
                }
            }
            AlarmWeeks.ODD, AlarmWeeks.EVEN -> {
                val week = today.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR)
                Hint("This is ISO week $week. Weeks start on Monday. Week 53 and week 1 are both odd.")
            }
        }
    }
}

@Composable
fun Weekdays(selected: Int, change: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (day in DayOfWeek.entries) {
            val bit = 1 shl day.ordinal
            FilterChip(selected and bit != 0, { change(selected xor bit) },
                label = { Text(day.getDisplayName(TextStyle.SHORT, Locale.getDefault())) })
        }
    }
}

@Composable
private fun ShiftCycle(rule: RepeatRule, change: (RepeatRule) -> Unit) {
    val context = LocalContext.current
    val day = LocalDate.ofEpochDay(requireNotNull(rule.firstShift))
    Hint("Repeat a block of workdays and days off, even when the weekdays change.")
    ListRow(Icons.Rounded.Event, "First workday", day.format(stamp("EEE, MMM d yyyy"))) {
        context.pickDate(day) { change(rule.copy(firstShift = it.toEpochDay())) }
    }
    SliderRow("Days on", rule.onDays, 1..30, 1, rule.onDays.toString()) { change(rule.copy(onDays = it)) }
    SliderRow("Days off", rule.offDays, 1..30, 1, rule.offDays.toString()) { change(rule.copy(offDays = it)) }
}

@Composable
private fun SpecificDate(a: Alarm, change: (Alarm) -> Unit) {
    val context = LocalContext.current
    val date = a.date?.let(LocalDate::ofEpochDay)
    ListRow(Icons.Rounded.Event, date?.format(stamp("EEEE, MMM d")) ?: "Next occurrence", "Choose a specific date") {
        context.pickDate(date ?: LocalDate.now()) { change(a.copy(date = it.toEpochDay(), enabled = true)) }
    }
    if (date != null) TextButton({ change(a.copy(date = null, enabled = true)) }) { Text("Use next occurrence") }
}

@Composable
private fun PauseUntil(rule: RepeatRule, change: (RepeatRule) -> Unit) {
    val context = LocalContext.current
    val today = LocalDate.now()
    val day = rule.resumeDay?.let(LocalDate::ofEpochDay)?.takeIf { it > today }
    ListRow(Icons.Rounded.EventBusy, "Pause until", day?.format(stamp("EEE, MMM d yyyy")) ?: "Skip alarms during a break") {
        context.pickDate(day ?: today.plusDays(1)) { change(rule.copy(resumeDay = it.takeIf { d -> d > today }?.toEpochDay())) }
    }
    if (day != null) TextButton({ change(rule.copy(resumeDay = null)) }) { Text("End break now") }
}

@Composable
fun AlarmFolds(vm: SleepModel, a: Alarm, defaults: Boolean, pick: (() -> Unit)?, change: (Alarm) -> Unit) {
    val options = a.options
    val snooze = if (a.snoozes == 0) "Snooze off" else "${a.snoozes} × ${a.snoozeMin} min"
    val check = if (a.checkMin == 0) "" else " · Follow-up in ${a.options.check.afterMin + a.checkMin} min"
    val safety = if (options.backupAfterMin == 0) "Off" else "Switch after ${options.backupAfterMin} min"
    val notification = when {
        !options.hasReminder -> "Off"
        options.durationMin > 0 -> "${minutesText(options.durationMin)} in bed"
        else -> options.bedtimeRule.label
    }
    Gap()
    Fold(Icons.Rounded.WbSunny, "Smart wake-up", if (a.smartMin == 0) "Off" else "${a.smartMin} min early") {
        SmartSettings(a, defaults, change)
    }
    val sound = listOfNotNull(a.soundLabel, a.soundDelayLabel).joinToString(" · ")
    Fold(Icons.AutoMirrored.Rounded.VolumeUp, "Sound and light", sound) { AlarmAudio(a, pick, change) }
    Fold(Icons.Rounded.Snooze, "Snooze and wake-up check", snooze + check) { Snoozing(a, change) }
    Fold(Icons.Rounded.Psychology, "Dismissal task", a.taskLabel) { TaskSettings(a, change) }
    Fold(Icons.Rounded.NotificationsActive, "Backup alarm", safety) {
        BackupSettings(options) { change(a.copy(options = it)) }
    }
    Fold(Icons.Rounded.Bedtime, "Bedtime reminder", notification) { AlarmBedtime(vm, a, defaults, change) }
    AfterRinging(a, change)
    HorizontalDivider(color = palette.outlineVariant)
}

private fun dismissalLabel(stop: Boolean?) = when (stop) {
    null -> "Use sleep schedule"
    true -> "End tracking"
    false -> "Keep tracking"
}

@Composable
private fun AfterRinging(alarm: Alarm, change: (Alarm) -> Unit) {
    val options = alarm.options
    val end = options.stopOnDismiss
    val once = alarm.days == 0
    val remove = if (once && options.removeOnce) " · Remove alarm" else ""
    Fold(Icons.Rounded.AlarmOn, "After ringing", dismissalLabel(end) + remove) {
        Text("When I dismiss", style = face.titleMedium)
        Choices(listOf(null, true, false), end, ::dismissalLabel) { choice ->
            change(alarm.copy(options = options.copy(stopOnDismiss = choice)))
        }
        val setting = if (LocalPrefs.current.stopOnDismiss) "ends tracking" else "keeps tracking"
        Hint("Your sleep schedule $setting on dismissal. Snoozing always keeps tracking open.")
        if (once) Toggle("Remove after ringing", options.removeOnce,
            "Remove one-time alarms from the list when they ring. Snoozes and wake-up checks still work.") { on ->
            change(alarm.copy(options = options.copy(removeOnce = on)))
        }
    }
}

@Composable
fun Fold(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, summary: String, content: @Composable () -> Unit) {
    val found = LocalSearchTarget.current == title
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(found) }
    HorizontalDivider(color = palette.outlineVariant)
    ListRow(icon, title, summary, tail = {
        Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            if (open) "Collapse" else "Expand", tint = palette.onSurfaceVariant)
    }) { open = !open }
    if (open) {
        Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) { content() }
    }
}
