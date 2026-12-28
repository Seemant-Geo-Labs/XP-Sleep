package com.seemantgeolabs.xpsleep.ui

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*

@Composable
fun AlarmBedtime(vm: SleepModel, alarm: Alarm, defaults: Boolean, change: (Alarm) -> Unit) {
    val prefs = LocalPrefs.current
    val options = alarm.options
    fun apply(value: WakeOptions) = change(alarm.copy(options = value))
    Toggle("Separate bedtime reminder", options.hasReminder,
        "Count back from this alarm. Your regular bedtime and automatic start stay the same.") { on ->
        apply(options.copy(durationMin = 0, extraRestMin = 0, bedtimeRule = if (on) BedtimeRule.GOAL else BedtimeRule.CUSTOM))
    }
    val plan = alarm.bedtimePlan(prefs.bedtimeInputs()) ?: return
    Choices(BedtimeRule.entries, options.bedtimeRule, BedtimeRule::label) { rule ->
        if (rule != options.bedtimeRule) {
            val duration = if (rule == BedtimeRule.CUSTOM) prefs.goalMin else 0
            apply(options.copy(bedtimeRule = rule, durationMin = duration, extraRestMin = 0))
        }
    }
    Gap()
    when (options.bedtimeRule) {
        BedtimeRule.CUSTOM -> SliderRow("Time in bed", plan.goal, 10..960, 5, minutesText(plan.goal), ::minutesText) {
            apply(options.copy(durationMin = it))
        }
        BedtimeRule.GOAL -> Hint("Follows your nightly goal, currently ${minutesText(plan.goal)}.")
        BedtimeRule.SMART -> SmartBedtime(vm, plan) { apply(options.copy(extraRestMin = it)) }
    }
    Gap()
    Text("Remind me before this bedtime", style = face.titleMedium)
    Choices(listOf(0, 10, 15, 30, 45, 60), options.reminderMin, { if (it == 0) "At bedtime" else "$it min" }) {
        apply(options.copy(reminderMin = it))
    }
    if (!defaults) ReminderPreview(alarm, plan)
}

@Composable
private fun SmartBedtime(vm: SleepModel, plan: BedtimePlan, update: (Int) -> Unit) {
    val prefs = LocalPrefs.current
    val data by vm.library.collectAsStateWithLifecycle()
    val cutoff = prefs.reports.sleepDay
    val day = cutoff.dateAt(tick(MINUTE))
    val suggested = remember(data.history, cutoff, day, plan.goal) {
        JournalDays(data.history, cutoff).suggestRest(day, plan.goal)
    }
    StatLine("Nightly goal", minutesText(plan.goal))
    if (prefs.timerOnly) Hint("Timer only skips settling time and the smart wake-up window.")
    else {
        StatLine("Time to settle in", minutesText(plan.settling))
        StatLine("Smart wake-up window", minutesText(plan.window))
    }
    SliderRow("Extra rest", plan.extra, 0..45, 5, minutesText(plan.extra), ::minutesText, update)
    if (suggested != null && suggested.extraMin > 0) {
        Hint("Based on shortfalls on ${suggested.days} recorded days in the last five, you could allow ${minutesText(suggested.extraMin)} more. This choice stays fixed until you change it.")
        if (suggested.extraMin != plan.extra) {
            TextButton({ update(suggested.extraMin) }) { Text("Use ${minutesText(suggested.extraMin)} extra") }
        }
    } else Hint("Allow more time before bed if you need it. The wake-up time stays fixed.")
    StatLine("Total time in bed", minutesText(plan.inBed), palette.primary)
}

@Composable
private fun ReminderPreview(alarm: Alarm, plan: BedtimePlan) {
    val at = tick(MINUTE)
    val wake = alarm.next(at) ?: return
    val notice = wake - plan.lead
    val bed = plan.bedtime(wake)
    val date = stamp("EEE, MMM d")
    Gap()
    Hint("Bedtime: ${bed.local().format(date)} at ${scheduledTime(bed)}")
    if (notice > at) Hint("Reminder: ${notice.local().format(date)} at ${scheduledTime(notice)}")
    else Hint("The reminder time for this occurrence has passed.", color = palette.tertiary)
}
