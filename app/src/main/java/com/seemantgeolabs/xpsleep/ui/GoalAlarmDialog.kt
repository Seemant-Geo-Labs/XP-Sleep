package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AlarmOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.alarms.ClockState
import com.seemantgeolabs.xpsleep.core.*

@Composable
internal fun GoalAlarmAction(vm: SleepModel, clock: ClockState, tags: List<String> = emptyList()) {
    val prefs = LocalPrefs.current
    val pending = clock.alarms.firstOrNull { it.kind == AlarmKind.GOAL }
    var review by rememberSaveable { mutableStateOf(false) }
    val detail = when {
        pending != null -> "Review in Alarms · ${wakeTime(requireNotNull(pending.fixed))}"
        prefs.timerOnly -> "Start a timer for your ${minutesText(prefs.goalMin)} goal"
        else -> "Start tracking for your ${minutesText(prefs.goalMin)} goal"
    }
    ListRow(Icons.Rounded.AlarmOn, "Sleep goal alarm", detail, color = palette.tertiary) {
        if (pending == null) review = true else vm.home(Page.ALARMS)
    }
    if (review && pending == null) GoalAlarmDialog(vm, clock, tags) { review = false }
}

@Composable
internal fun wakeTime(at: Long): String {
    val local = at.local()
    val repeated = local.zone.rules.getValidOffsets(local.toLocalDateTime()).size > 1
    val offset = if (repeated) " (UTC${local.offset.id.removeSuffix("Z")})" else ""
    return "${local.format(stamp("EEE"))} ${timeLabel(at)}$offset"
}

@Composable
internal fun GoalAlarmDialog(vm: SleepModel, clock: ClockState, tags: List<String>, close: () -> Unit) {
    val prefs = LocalPrefs.current
    var extra by rememberSaveable { mutableIntStateOf(0) }
    var smart by rememberSaveable { mutableStateOf(true) }
    val goal = prefs.goalAlarm(extra, smart)
    val access = rememberAlarmAccess()
    val start = tick(MINUTE)
    AlertDialog(onDismissRequest = close, title = { Text("If you start now") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val label = if (goal.window > 0) "Wake by" else "Wake at"
                Text("$label ${wakeTime(goal.deadline(start))}", style = face.headlineSmall, color = palette.primary)
                StatLine("Nightly goal", minutesText(prefs.goalMin))
                if (goal.settling > 0) StatLine("Time to settle in", minutesText(goal.settling))
                if (prefs.timerOnly) Hint("Timer only. Sensors and smart wake-up are off.")
                else if (!prefs.hasActivitySensor) Hint("Smart wake-up needs motion, sonar or a heart rate sensor.")
                else if (goal.defaults.smartMin > 0) {
                    Toggle("Smart wake-up", smart, "Allow ${minutesText(goal.defaults.smartMin)} after your goal.") { smart = it }
                }
                SliderRow("Extra rest", extra, 0..45, 5, minutesText(extra), ::minutesText) { extra = it }
                if (goal.window > 0) Hint("Once you reach your estimated sleep goal, movement can trigger the alarm from ${wakeTime(goal.earliest(start))}.")
                Gap()
                GoalWarnings(goal, prefs.endRule, start, clock, access)
            }
        },
        confirmButton = {
            Button({
                close()
                vm.requestStart(tags = tags, goal = goal)
            }) { Text(if (access.exact) "Start & set alarm" else "Check alarm access") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
private fun GoalWarnings(goal: GoalAlarm, end: EndRule, start: Long, clock: ClockState, access: AlarmAccess) {
    val deadline = goal.deadline(start)
    val other = clock.planned
    if (other != null && other.at <= deadline) {
        Hint("Another alarm is set for ${wakeTime(other.at)}. Both alarms stay on.", color = palette.tertiary)
        Gap()
    }
    if (end.limitMin > 0 && start + end.limitMin * MINUTE < deadline) {
        Hint("Tracking will end after ${minutesText(end.limitMin)}, before the alarm.", color = palette.tertiary)
        Gap()
    }
    val alarm = goal.defaults
    val task = if (alarm.challenge == Challenge.NONE && !alarm.options.hold) "" else " · ${alarm.taskLabel}"
    Text("${alarm.soundLabel}$task", style = face.titleMedium)
    Hint("This one-time alarm counts from your start. Ending tracking keeps the alarm. Cancel it in Alarms.")
    access.warning(alarm.copy(enabled = true))?.let { Gap(); Hint(it.message, color = palette.tertiary) }
}
