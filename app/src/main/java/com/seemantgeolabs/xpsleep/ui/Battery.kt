package com.seemantgeolabs.xpsleep.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.BatteryMonitor

@Composable
fun BatterySettings(vm: SleepModel, reserve: Int) {
    val summary = if (reserve == 0) "Off" else "At $reserve% when unplugged"
    Fold(Icons.Rounded.BatterySaver, "Battery reserve", summary) {
        Hint("To save power for alarms, pause sensors and stop wind-down sounds at this level. The timer and alarms stay on.")
        Choices(listOf(0, 5, 10, 15, 20, 30), reserve, { if (it == 0) "Off" else "$it%" }) { percent ->
            vm.settings { it.copy(batteryReserve = percent) }
        }
        if (reserve > 0) Hint("Sensors can resume when charging or at ${reserve + 5}%. Time without readings stays unmeasured.")
        Gap()
    }
}

@Composable
fun currentBattery(): Battery? {
    val context = LocalContext.current
    var reading by remember { mutableStateOf<Battery?>(null) }
    LifecycleResumeEffect(context) {
        val monitor = BatteryMonitor(context) { reading = it }
        reading = monitor.current
        onPauseOrDispose { monitor.close() }
    }
    return reading
}

@Composable
fun LowBatteryHint(vm: SleepModel, p: Preferences) {
    val battery = currentBattery() ?: return
    if (battery.charging || battery.percent > maxOf(20, p.batteryReserve)) return
    val reserve = battery.conserve(p.batteryReserve, false) && !p.timerOnly
    val message = if (reserve) "Charge your phone to start the sensors. Battery reserve is on."
        else "Charge your phone before bed. Alarms need the phone to stay on."
    Banner("${battery.percent}% left. $message", Icons.Rounded.BatteryAlert, warn = true,
        action = "Battery settings") { vm.go(Page.SENSORS) }
    Gap()
}

@Composable
fun BatteryReading(run: Running, reading: Battery?) {
    if (run.savingPower) {
        val action = if (run.prefs.timerOnly) "The timer continues." else "Charge your phone to resume sensors."
        Banner("Battery reserve is on. $action Scheduled alarms stay on.", Icons.Rounded.BatteryAlert, warn = true)
    }
    if (reading != null) StatLine("Battery", reading.label())
}

@Composable
fun BatterySummary(events: List<Event>) {
    val start = events.firstOrNull { it.type == EventType.START }?.battery
    val end = events.lastOrNull { it.type == EventType.STOP }?.battery
    if (start != null && end != null) StatLine("Phone battery", "${start.percent}% → ${end.percent}%")
    if (events.any { it.type == EventType.POWER }) {
        Hint("Battery reserve changed during this session. See Events for times and charge levels.", color = palette.tertiary)
    }
}

fun Battery.label() = if (charging) "$percent% · charging" else "$percent%"
