package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import kotlinx.serialization.Serializable
import java.time.LocalDate

/** A change belongs to the alarm and local date the owner reviewed, even after rotation. */
@Serializable
private data class DateReview(val alarm: Alarm, val day: Long)
private val reviewSaver = draftSaver<DateReview?>()

@Composable
fun AlarmWeek(vm: SleepModel, alarms: List<Alarm>, at: Long, active: Running?, deadlines: Map<String, Long>) {
    var selected by rememberSaveable(stateSaver = reviewSaver) { mutableStateOf<DateReview?>(null) }
    selected?.let { review ->
        val alarm = review.alarm
        val close = { selected = null }
        if (alarm !in alarms) {
            AlertDialog(onDismissRequest = close,
                text = { Text("This alarm changed. Reopen it to see the current schedule.") },
                confirmButton = { TextButton(close) { Text("Close") } })
        } else ChangeOneDay(alarm, LocalDate.ofEpochDay(review.day), close) { updated ->
            close()
            if (vm.clock.exact) vm.editAlarm(updated, alarm) else vm.go(Page.HEALTH)
        }
    }
    if (alarms.none { it.enabled }) return
    val zone = LocalZone.current
    val week = remember(alarms, at, zone, deadlines) { alarms.weekAhead(at, zone, deadlines) }
    val count = remember(week) { week.values.sumOf { it.ringCount() } }
    val overview = if (count == 0) "No upcoming alarms in this period" else "${quantity(count, "alarm")} scheduled"
    fun open(slot: AlarmSlot, day: LocalDate) {
        if (slot.alarm.days == 0) vm.go(Page.ALARM_EDIT, slot.alarm.id)
        else selected = DateReview(slot.alarm, (slot.shiftedFrom ?: day).toEpochDay())
    }
    Fold(Icons.Rounded.DateRange, "Next 7 days", overview) {
        Hint("Times follow your phone’s time zone. Tap a repeating alarm to change just that date.")
        for ((day, slots) in week) {
            ScheduleDay(day, slots, active) { open(it, day) }
        }
    }
}

@Composable
private fun ScheduleDay(day: LocalDate, slots: List<AlarmSlot>, active: Running?, open: (AlarmSlot) -> Unit) {
    var count by rememberSaveable(day) { mutableIntStateOf(5) }
    Section(day.format(stamp("EEE, MMM d")))
    if (slots.isEmpty()) Hint("No alarm")
    if (slots.ringCount() < slots.count { !it.skipped }) {
        Hint("The clock jumps forward, so the same alarm appears twice at one time. It will ring once.")
    }
    for (slot in slots.take(count)) Delivery(slot, day, active) { open(slot) }
    if (count < slots.size) {
        TextButton({ count += 10 }) { Text("Show more · ${slots.size - count} left") }
    }
}

@Composable
private fun Delivery(slot: AlarmSlot, day: LocalDate, active: Running?, action: () -> Unit) {
    val alarm = slot.alarm
    val moved = slot.shiftedFrom?.format(stamp("EEE, MMM d"))
    val detail = when {
        moved != null && slot.skipped -> "Skipped · Originally $moved"
        moved != null -> "Clock change · Originally $moved"
        slot.skipped -> "Skipped"
        slot.changed(day) -> "Changed for this date"
        alarm.hasSmartWindow(LocalPrefs.current, active) -> "Smart wake-up from ${scheduledTime(slot.at - alarm.smartMin * MINUTE)}"
        else -> null
    }
    val icon = if (slot.skipped) Icons.Rounded.AlarmOff else Icons.Rounded.Alarm
    val color = if (slot.skipped) palette.onSurfaceVariant else palette.primary
    ListRow(icon, "${scheduledTime(slot.at)} · ${alarm.label}", detail, color = color,
        onClick = action.takeIf { alarm.kind == AlarmKind.REGULAR })
}

@Composable
fun DateChanges(alarm: Alarm, change: (Alarm) -> Unit) {
    val context = LocalContext.current
    val at = tick(MINUTE)
    val today = at.local().toLocalDate()
    val changes = alarm.upcomingChanges(firstScheduleDate(at, LocalZone.current))
    val summary = if (changes.isEmpty()) "Skip, add or move one alarm" else quantity(changes.size, "date")
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    Fold(Icons.Rounded.EditCalendar, "Date exceptions", summary) {
        Hint("A change applies to this alarm for one day. A break takes priority until the schedule resumes.")
        ListRow(Icons.Rounded.Add, "Choose a date", "Keep the usual time on other days") {
            context.pickDate(alarm.repeat.begin(today)) { editing = it.toEpochDay() }
        }
        for (day in changes) {
            val actual = alarm.minuteOn(day)
            val detail = when {
                !alarm.canChange(day) -> "Outside active schedule"
                actual == null -> "Skipped"
                else -> clockLabel(actual)
            }
            ListRow(null, day.format(stamp("EEE, MMM d yyyy")), detail, tail = {
                PaddedIcon(Icons.Rounded.Close, "Remove change for ${day.format(stamp("MMM d"))}") {
                    change(alarm.withoutChange(day))
                }
            }) { editing = day.toEpochDay() }
        }
    }
    editing?.let { date ->
        ChangeOneDay(alarm, LocalDate.ofEpochDay(date), { editing = null }) {
            editing = null
            change(it)
        }
    }
}

@Composable
private fun ChangeOneDay(alarm: Alarm, day: LocalDate, close: () -> Unit, apply: (Alarm) -> Unit) {
    val standard = alarm.usualMinute(day)
    val key = day.toEpochDay()
    val edited = key == alarm.skipDay || key == alarm.pairedSkipDay || key in alarm.repeat.exceptions
    var error by rememberSaveable(day) { mutableStateOf("") }
    fun choose(minute: Int?) {
        try {
            apply(alarm.changeDate(day, minute, now()))
        } catch (e: IllegalArgumentException) {
            error = e.message.orEmpty()
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text(day.format(stamp("EEE, MMM d yyyy"))) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(alarm.label, style = face.titleMedium)
                Hint(if (standard == null) "Usually off" else "Usual time · ${clockLabel(standard)}")
                Gap()
                DateActions(alarm, day, ::choose)
                if (edited) {
                    ListRow(Icons.Rounded.Restore, "Use usual schedule", null) { apply(alarm.withoutChange(day)) }
                }
                if (error.isNotEmpty()) Hint(error, color = palette.error)
            }
        }, confirmButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
private fun DateActions(alarm: Alarm, day: LocalDate, choose: (Int?) -> Unit) {
    if (!alarm.canChange(day) || day < firstScheduleDate(now(), LocalZone.current)) {
        Hint("Choose a date in the active schedule, starting today or after your break.", color = palette.tertiary)
        return
    }
    val context = LocalContext.current
    val use24 = Local24.current
    val actual = alarm.minuteOn(day)
    val title = if (actual == null) "Set a time" else "Change time"
    ListRow(Icons.Rounded.Schedule, title, actual?.let { clockLabel(it) }) {
        context.pickTime(actual ?: alarm.minute, use24) { choose(it) }
    }
    if (actual != null && alarm.usualMinute(day) != null) {
        ListRow(Icons.Rounded.AlarmOff, "Skip this date", null) { choose(null) }
    }
}
