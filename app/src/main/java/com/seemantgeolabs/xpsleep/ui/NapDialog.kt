package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.sensorAccess

@Composable
fun NapDialog(vm: SleepModel, tags: List<String> = emptyList(), close: () -> Unit) {
    val prefs = LocalPrefs.current
    val defaults = prefs.napDefaults
    var duration by rememberSaveable { mutableIntStateOf(defaults.duration) }
    var power by rememberSaveable { mutableStateOf(defaults.waitForRest) }
    var smart by rememberSaveable { mutableIntStateOf(defaults.smartMin) }
    var custom by rememberSaveable { mutableStateOf(defaults.useDefaults) }
    val nap = NapSettings(duration, power, smart, custom)
    val start = tick(MINUTE)
    val plan = nap.forSession(prefs)
    val alarm = remember(plan, prefs, start) { plan.toAlarm(start, prefs) }
    val latest = requireNotNull(alarm.fixed)
    val clock by vm.clock.state.collectAsStateWithLifecycle()
    val access = rememberAlarmAccess()
    AlertDialog(onDismissRequest = close, title = { Text("Nap timer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SliderRow("Duration", duration, 5..180, 5, minutesText(duration), ::minutesText) { duration = it }
                Choices(listOf(10, 20, 30, 60, 90), duration, { "$it min" }) { duration = it }
                NapWindow(prefs, plan, { power = it }, { smart = it })
                Toggle("Use alarm defaults", custom, "Include your sound, snooze and dismissal task.") { custom = it }
                val label = if (plan.waitForRest || plan.smartMin > 0) "Alarm by" else "Alarm at"
                Text("$label ${scheduledTime(latest)}", style = face.titleMedium, color = palette.primary)
                if (plan.waitForRest || plan.smartMin > 0) CountdownAccessHint(prefs, scheduledTime(plan.durationEnd(start)))
                val prior = clock.planned
                if (prior != null && prior.at <= latest) Hint("Another alarm is set for ${scheduledTime(prior.at)}.", color = palette.tertiary)
                ReviewAlarmPlayback(alarm, access)
            }
        },
        confirmButton = {
            Button({ close(); vm.requestStart(nap, tags) }) { Text(if (access.exact) "Start nap" else "Check alarm access") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
internal fun CountdownAccessHint(prefs: Preferences, fixedTime: String) {
    val context = LocalContext.current
    var access by remember(context, prefs) { mutableStateOf(context.sensorAccess(prefs)) }
    ObserveAudioSettings(sensors = true) { access = context.sensorAccess(prefs) }
    val battery = currentBattery()
    if (access.copy(bluetooth = false).supportsActivity(prefs, battery)) return
    if (access.supportsActivity(prefs, battery)) {
        Hint("With pulse alone, XP-Sleep may count time awake as rest.", color = palette.tertiary)
        return
    }
    val reason = when {
        battery?.conserve(prefs.batteryReserve, false) == true -> " Battery reserve is on."
        prefs.sonar && access.microphone && !access.speaker -> " For sonar, disconnect headphones and check media volume."
        else -> ""
    }
    Hint("Without sensor access, the alarm will ring at $fixedTime.$reason", color = palette.tertiary)
}

@Composable
private fun NapWindow(prefs: Preferences, plan: NapSettings, setWait: (Boolean) -> Unit, setWindow: (Int) -> Unit) {
    when {
        prefs.timerOnly -> Hint("Timer only. Your nap alarm uses the duration above.")
        !prefs.hasActivitySensor -> Hint("Your nap ends after the selected duration. To wait for rest or use smart wake-up, turn on motion, sonar or a heart rate sensor.")
        else -> {
            Toggle("Wait for rest", plan.waitForRest, "Allow up to 15 extra minutes to settle in.", onChange = setWait)
            Text("Power nap", style = face.titleMedium)
            Hint("Allow extra time after your nap for renewed activity to trigger the alarm.")
            Choices(listOf(0, 5, 10, 15, 30, 60), plan.smartMin, { if (it == 0) "Off" else "$it min" }, setWindow)
        }
    }
}
