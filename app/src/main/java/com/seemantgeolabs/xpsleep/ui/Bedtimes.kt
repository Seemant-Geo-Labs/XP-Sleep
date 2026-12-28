package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*

@Composable
fun RoutineDays(vm: SleepModel, p: Preferences) {
    val schedule = p.schedule
    val at = tick(MINUTE)
    val zone = LocalZone.current
    val next = schedule.nextBedtime(at, p.bedtime, zone)
    val label = next.at.local(zone).format(stamp("EEE, MMM d"))
    val summary = "${dayLabel(schedule.days)} · Next $label at ${scheduledTime(next.at)}"
    fun changeDays(days: Int) {
        if (days == schedule.days) return
        if (days == 0) vm.show("Keep one bedtime or turn reminders and automatic tracking off.")
        else vm.settings { it.copy(schedule = it.schedule.withSkip(null).copy(days = days)) }
    }
    Fold(Icons.Rounded.CalendarMonth, "Bedtime schedule", summary) {
        Hint("Select the days you go to bed. These days apply to reminders and automatic tracking.")
        Choices(listOf(31, 96, 127), schedule.days, ::dayLabel, ::changeDays)
        Weekdays(schedule.days, ::changeDays)
        AlternateBedtime(vm, schedule)
        val skipped = schedule.pendingSkips(at, p.bedtime, zone)
        val canUndo = skipped.isNotEmpty()
        val action = if (canUndo) "Undo skip" else "Skip $label"
        if (canUndo) Hint("Routine paused for ${skipped.joinToString(" and ") { it.format(stamp("EEEE, MMM d")) }}.")
        Gap()
        Secondary(action, Icons.Rounded.EventBusy, Modifier.fillMaxWidth()) {
            vm.settings {
                require(it.schedule == schedule && it.bedtime == p.bedtime) {
                    "Your bedtime changed. Check the schedule and try again."
                }
                it.copy(schedule = schedule.withSkip(if (canUndo) null else next))
            }
        }
        Gap()
        Hint("Skipping bedtime leaves wake-up alarms and their own reminders on.")
        Gap()
    }
    HorizontalDivider(color = palette.outlineVariant)
}

@Composable
private fun AlternateBedtime(vm: SleepModel, schedule: BedSchedule) {
    val enabled = schedule.alternateDays != 0
    Toggle("Second bedtime", enabled, "Use a different bedtime on selected days.") { on ->
        val defaults = (schedule.days and 96).takeIf { it != 0 } ?: schedule.days
        vm.settings { it.copy(schedule = it.schedule.copy(alternateDays = if (on) defaults else 0)) }
    }
    if (!enabled) return
    TimeRow("Second bedtime at", schedule.alternateMinute) { minute ->
        vm.settings { it.copy(schedule = it.schedule.copy(alternateMinute = minute)) }
    }
    Hint("Use this time on the following days when scheduled:")
    Weekdays(schedule.alternateDays) { days ->
        vm.settings { it.copy(schedule = it.schedule.copy(alternateDays = days)) }
    }
}

@Composable
fun StartConditions(vm: SleepModel, prefs: Preferences) {
    Toggle("Only while charging", prefs.chargeOnly) { value -> vm.settings { it.copy(chargeOnly = value) } }
    Text("Wait for screen off", style = face.titleMedium)
    Choices(BedtimeWindow.delays, prefs.screenOffMin, { if (it == 0) "No wait" else "$it min" }) { minutes ->
        vm.settings { it.copy(screenOffMin = minutes) }
    }
    if (prefs.screenOffMin > 0) {
        Hint("From bedtime, keep the screen off for ${prefs.screenOffMin} min to start. Turning it on resets the delay. " +
            "After 2 hours, XP-Sleep skips the night. Waiting uses no sensors and adds no time to your journal.")
        if (prefs.chargeOnly) Hint("Unplugging during the wait cancels tonight’s start.")
        Gap()
    }
    if (!prefs.timerOnly) Hint("Auto-start uses phone sensors only. Start manually for sonar, Bluetooth, audio or sound analysis.")
}

@Composable
fun AutoEnd(vm: SleepModel, p: Preferences) {
    val rule = p.endRule
    val limit = if (rule.limitMin == 0) "No time limit" else minutesText(rule.limitMin)
    Fold(Icons.Rounded.StopCircle, "Automatic finish", limit) {
        Text("Save after", style = face.titleMedium)
        Choices(listOf(0, 360, 480, 540, 600, 720, 840, 960), rule.limitMin,
            { if (it == 0) "Off" else minutesText(it) }) { time ->
            vm.settings { it.copy(endRule = it.endRule.copy(limitMin = time)) }
        }
        Hint("The timer includes pauses and settling time. It leaves wake-up alarms on.")
        val canDetect = p.detectUnlock && !p.timerOnly
        Toggle("Finish when I’m up", rule.afterWake && canDetect,
            "After most of your planned night, look for a phone unlock followed by at least 3 minutes of activity.",
            enabled = canDetect) { on ->
            vm.settings { it.copy(endRule = it.endRule.copy(afterWake = on)) }
        }
        if (!canDetect) Hint("Turn off Timer only and enable Notice unlocks in Tracking setup to use this option.")
        Gap()
        Hint("These options apply to nights. Naps have a separate alarm. The maximum recording length is 48 hours.")
        Gap()
    }
    HorizontalDivider(color = palette.outlineVariant)
}
