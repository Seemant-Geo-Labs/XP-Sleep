package com.seemantgeolabs.xpsleep.ui

import android.app.NotificationManager
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.CHECK_CHANNEL
import com.seemantgeolabs.xpsleep.platform.notifications

@Composable
fun SmartSettings(a: Alarm, defaults: Boolean, change: (Alarm) -> Unit) {
    if (LocalPrefs.current.timerOnly) {
        Hint("Timer only is on. Your smart wake-up settings will apply when you switch back to sensors in Tracking setup.", color = palette.tertiary)
        Gap()
    }
    Hint("Start looking for movement this many minutes before the alarm.")
    Choices(listOf(0, 5, 10, 15, 20, 30, 45, 60), a.smartMin, { if (it == 0) "Off" else "$it min" }) {
        change(a.copy(smartMin = it, options = a.options.copy(smartStart = it != 0 && a.options.smartStart,
            goalFirst = it != 0 && a.options.goalFirst)))
    }
    if (a.smartMin == 0) return
    if (!defaults) Hint("Usual wake window: ${clockLabel(a.minute - a.smartMin)} – ${clockLabel(a.minute)}")
    Toggle("Wait for sleep goal", a.options.goalFirst,
        "Wake early only after reaching your sleep goal. The alarm still rings at the scheduled time.") {
        change(a.copy(options = a.options.copy(goalFirst = it, smartStart = !it && a.options.smartStart)))
    }
    Toggle("Track before the alarm", a.options.smartStart,
        "If tracking is off, start phone motion 45 minutes before the window, even on battery. This records only the last part of your sleep.") {
        change(a.copy(options = a.options.copy(smartStart = it, goalFirst = !it && a.options.goalFirst)))
    }
}

@Composable
fun BackupSettings(options: WakeOptions, change: (WakeOptions) -> Unit) {
    Hint("If you don’t respond, switch to a pulsing tone and vibration. The backup uses your phone’s full alarm volume.")
    Gap()
    Text("Switch after", style = face.titleMedium)
    Choices(listOf(0, 1, 3, 5, 10, 15), options.backupAfterMin, { if (it == 0) "Off" else "$it min" }) {
        change(options.copy(backupAfterMin = it))
    }
    if (options.backupAfterMin == 0) return
    Hint("Backup duration")
    Choices(listOf(1, 2, 5, 10), options.backupLengthMin, { "$it min" }) {
        change(options.copy(backupLengthMin = it))
    }
    Hint("Number of attempts")
    Choices(listOf(1, 2, 3), options.backupCount, Int::toString) { change(options.copy(backupCount = it)) }
    if (options.backupCount > 1) Hint("Attempts are separated by your snooze interval or 10 minutes, whichever is longer.")
}

@Composable
fun SnoozeRules(a: Alarm, change: (Alarm) -> Unit) {
    val rules = a.options.snooze
    fun update(new: SnoozeRule) = change(a.copy(options = a.options.copy(snooze = new)))
    Hint("Snooze length")
    Choices(listOf("Fixed", "Subtract 1 min", "Halve"), when {
        rules.halve -> "Halve"
        a.shorten -> "Subtract 1 min"
        else -> "Fixed"
    }, { it }) {
        change(a.copy(shorten = it == "Subtract 1 min", options = a.options.copy(snooze = rules.copy(halve = it == "Halve"))))
    }
    Hint("Total snooze time")
    Choices(listOf(0, 5, 10, 15, 20, 30, 45, 60), rules.budgetMin, { if (it == 0) "No cap" else "$it min" }) {
        update(rules.copy(budgetMin = it))
    }
    Toggle("Adjust while ringing", rules.editable, "Choose a different snooze length on the alarm screen.") {
        update(rules.copy(editable = it))
    }
    Toggle("Snooze past alarm time", rules.pastDeadline, "Turn off to snooze only during an early wake-up window.") {
        update(rules.copy(pastDeadline = it))
    }
}

@Composable
internal fun WakeCheckSettings(alarm: Alarm, change: (Alarm) -> Unit) {
    val rule = alarm.options.check
    fun update(check: WakeCheck) = change(alarm.copy(options = alarm.options.copy(check = check)))
    Section("Wake-up check")
    Hint("After dismissal, tap I’m up in the notification or the alarm will ring again.")
    Gap()
    Text("Time to confirm", style = face.titleMedium)
    Choices(listOf(0, 1, 2, 5, 10, 15, 30), alarm.checkMin, { if (it == 0) "Off" else "$it min" }) {
        change(alarm.copy(checkMin = it))
    }
    if (alarm.checkMin == 0) return
    Hint("Ask after dismissal")
    Choices(listOf(0, 1, 2, 5, 10, 15, 30), rule.afterMin, { if (it == 0) "Immediately" else "After $it min" }) {
        update(rule.copy(afterMin = it))
    }
    Hint("Maximum checks")
    Choices(listOf(1, 2, 3), rule.attempts, { quantity(it, "check") }) { update(rule.copy(attempts = it)) }
    Hint("If you don’t confirm, the alarm rings ${minutesText(alarm.checkMin + rule.afterMin)} after dismissal.")
    if (rule.attempts > 1) Hint("Dismissing a follow-up starts another check until you confirm or reach the limit.")
    CheckNotifications()
}

@Composable
private fun CheckNotifications() {
    val context = LocalContext.current
    val enabled = remember(context, LocalClockRevision.current) {
        val manager = context.notifications()
        manager.areNotificationsEnabled() && manager.getNotificationChannel(CHECK_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }
    if (!enabled) Hint("Check notifications are off. Open Alarms to confirm you’re awake.", color = palette.tertiary)
    TextButton({ context.notificationSettings(CHECK_CHANNEL) }) { Text("Wake-up check notifications") }
}

@Composable
internal fun WakeCheckAction(vm: SleepModel, alarm: Alarm, at: Long) {
    val deadline = requireNotNull(alarm.fixed)
    var cancel by rememberSaveable(alarm.id, deadline) { mutableStateOf(false) }
    if (alarm.canConfirm(at)) {
        TextButton({ vm.work(job = { vm.clock.confirm(alarm.id, deadline) }) }) { Text("I’m up") }
    } else if (deadline > at) {
        TextButton({ cancel = true }) { Text("Cancel") }
        if (cancel) Confirm("Cancel wake-up check?", "Remove the follow-up alarm for ${wakeTime(deadline)}?",
            "Cancel check", { cancel = false }, true, "Keep check") {
            cancel = false
            vm.deleteAlarm(alarm)
        }
    }
}

@Composable
fun StaggeredStart(o: WakeOptions, change: (WakeOptions) -> Unit) {
    val first = when {
        o.soundDelaySec > 0 -> "Vibrate first"
        o.vibrationDelaySec > 0 -> "Sound first"
        else -> "Together"
    }
    Choices(listOf("Together", "Sound first", "Vibrate first"), first, { it }) {
        if (it != first) {
            change(o.copy(vibrationDelaySec = if (it == "Sound first") 10 else 0, soundDelaySec = if (it == "Vibrate first") 10 else 0))
        }
    }
    if (first == "Together") return
    val soundFirst = o.vibrationDelaySec > 0
    val label = if (soundFirst) "Add vibration after" else "Add sound after"
    PlaybackTime(label, maxOf(o.vibrationDelaySec, o.soundDelaySec)) {
        change(if (soundFirst) o.copy(vibrationDelaySec = it) else o.copy(soundDelaySec = it))
    }
}
