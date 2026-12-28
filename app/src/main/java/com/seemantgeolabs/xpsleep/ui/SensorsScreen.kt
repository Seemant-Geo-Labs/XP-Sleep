package com.seemantgeolabs.xpsleep.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.sensors.*

@Composable
fun SensorsScreen(vm: SleepModel, active: Boolean) {
    val p = LocalPrefs.current
    Body {
        if (active) Banner("Changes apply to your next session. See live readings on Sleep.")
        Toggle("Timer only", p.timerOnly,
            "Record start, end and markers without sensors. Confirm sleep time yourself in the morning.",
            Icons.Rounded.Timer) { on -> vm.settings { it.copy(timerOnly = on) } }
        BatterySettings(vm, p.batteryReserve)
        Gap()
        if (p.timerOnly) {
            Hint("Your sensor choices are saved. Smart wake-up and automatic rest detection are off. Alarms still ring at the scheduled time.")
            LocalSearchTarget.current?.takeUnless { it == "Timer only" || it == "Battery reserve" }?.let {
                Gap()
                Hint("Turn off Timer only to see $it.", color = palette.tertiary)
            }
            return@Body
        }
        if (!active) key(p) { SensorTest(vm, p) }
        Section("Phone sensors")
        Toggle("Phone motion", p.motion, "Place the phone on the mattress near you. Keep it clear of pillows and blankets.",
            Icons.Rounded.Vibration) { value -> vm.settings { it.copy(motion = value) } }
        Toggle("Flip to pause", p.motion && p.flipPause, if (p.motion)
            "Turn the phone over and leave it flat to pause tracking for 5 minutes. Alarms still ring."
            else "Turn on Phone motion to use this gesture.", Icons.Rounded.ScreenRotation, enabled = p.motion) { on ->
            vm.settings { it.copy(flipPause = on) }
        }
        Toggle("Room light", p.light, "Record ambient brightness in lux when available.",
            Icons.Rounded.LightMode) { value -> vm.settings { it.copy(light = value) } }
        Toggle("Notice unlocks", p.detectUnlock, "Mark phone unlocks as awake during tracking.",
            Icons.Rounded.LockOpen) { value -> vm.settings { it.copy(detectUnlock = value) } }
        MicSettings(vm, p)
        BluetoothSettings(vm, p)
        Section("Detection")
        SliderRow("Motion sensitivity", p.sensitivity, 1..100, 1, "${p.sensitivity}%") { value ->
            vm.settings { it.copy(sensitivity = value) }
        }
        Hint("Raise sensitivity for a firm mattress, or lower it if movement nearby appears as time awake.")
        Gap()
        AwakeOptions(vm, p.awake)
        if (!p.hasActivitySensor) {
            Gap()
            Banner("Turn on motion, sonar or heart rate for sleep estimates. Use Timer only to log sleep by hand.", warn = true)
        }
    }
}

@Composable
private fun MicSettings(vm: SleepModel, p: Preferences) {
    val context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf("") }
    var consent by rememberSaveable { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) vm.show("Microphone access is off. You can still use motion tracking.")
        else if (pending.isNotEmpty()) enableMic(vm, pending)
        pending = ""
    }
    fun enable(feature: String) {
        if (context.granted(Manifest.permission.RECORD_AUDIO)) enableMic(vm, feature)
        else { pending = feature; permission.launch(Manifest.permission.RECORD_AUDIO) }
    }
    Section("Contactless tracking")
    Toggle("Sonar", p.sonar, "Estimate nearby movement from high-frequency echoes. Experimental.",
        Icons.Rounded.Radar) { checked ->
        if (checked) consent = "sonar" else vm.settings { it.copy(sonar = false) }
    }
    if (p.sonar) SonarOptions(vm, p)
    Section("Night sounds")
    Toggle("Analyze sounds", p.noise, "Estimate room noise and flag likely snoring, speech, coughs and other sounds on this phone.",
        Icons.Rounded.GraphicEq) { checked ->
        if (checked) consent = "noise" else vm.settings { it.copy(noise = false, clips = false, nudge = false) }
    }
    if (p.noise) RecordingOptions(vm, p) { consent = "clips" }
    vm.needsRefresh
    if (p.usesMic && !context.granted(Manifest.permission.RECORD_AUDIO)) {
        Banner("Microphone access is off.", warn = true, action = "App permissions") { context.appSettings() }
    }
    if (consent.isNotBlank()) {
        val (title, message) = when (consent) {
            "sonar" -> "Use sonar?" to "XP-Sleep plays a quiet high-frequency tone and uses the microphone to track echoes. Some people and animals can hear it. Stop if uncomfortable. Sonar by itself saves no audio."
            "clips" -> "Save audio clips?" to "Recordings may include private conversations. Obtain permission from everyone nearby before using this feature. You can delete clips in Your data."
            else -> "Analyze room audio?" to "The microphone listens during tracking. The phone analyzes sound locally and saves event labels and levels. Ask everyone nearby first. Audio clips stay off unless you enable them."
        }
        Confirm(title, message, "Enable", { consent = "" }) { enable(consent); consent = "" }
    }
}

@Composable
private fun SonarOptions(vm: SleepModel, p: Preferences) {
    Hint("Set your phone on a bedside table, speaker toward your torso. Disconnect headphones. Start with low media volume.")
    if (p.motion) {
        Gap(8)
        Hint("On a table, phone motion can make you look asleep even if the echo drops out.", color = palette.tertiary)
        TextButton({ vm.settings { it.copy(motion = false) } }, contentPadding = PaddingValues(0.dp)) {
            Text("Turn off phone motion")
        }
    }
    Gap(8)
    Choices(sonarFrequencies, p.carrierHz, { "${it / 1000} kHz" }) { hz ->
        vm.settings { it.copy(carrierHz = hz) }
    }
    Hint("Compare frequencies at the top of this screen. A partner, fan or other movement can affect the echo.")
}

@Composable
private fun RecordingOptions(vm: SleepModel, p: Preferences, consent: () -> Unit) {
    SoundSensitivity(vm, p.soundDetection)
    Toggle("Save short clips", p.clips, "Up to 60 clips per night, about 6 seconds each. Audio stays in app storage.",
        Icons.Rounded.Mic) { value ->
        if (value) consent() else vm.settings { it.copy(clips = false) }
    }
    if (p.clips) {
        val db = p.soundDetection.clipDb
        SliderRow("Minimum clip level", db, -75..-10, 5, "$db dBFS") { value ->
            vm.settings { it.copy(soundDetection = it.soundDetection.copy(clipDb = value)) }
        }
        Hint("Only sounds at or above this level can save a clip. Choose a lower number to include quieter sounds.")
        Gap()
        Hint("Keep unstarred clips after recording or importing them for:")
        Choices(listOf(1, 7, 14, 30, 90), p.clipDays, { quantity(it, "day") }) { days ->
            vm.settings { it.copy(clipDays = days) }
        }
        Hint("A shorter period removes older clips immediately. Starred clips stay until you delete them.")
    }
    if (p.soundDetection.snoreEnabled) SnoreOptions(vm, p)
}

@Composable
private fun SoundSensitivity(vm: SleepModel, options: SoundSettings) {
    val count = SoundCategory.entries.count { options.level(it) != Sensitivity.OFF }
    Fold(Icons.Rounded.Equalizer, "Sound sensitivity", "${quantity(count, "category", "categories")} on") {
        Hint("High sensitivity catches more sounds and can give more false alarms. Turn a category off to skip its labels.")
        var category by rememberSaveable { mutableStateOf(SoundCategory.SNORE) }
        var open by remember { mutableStateOf(false) }
        Box {
            TextButton({ open = true }) {
                Text(category.label, style = face.titleMedium)
                Icon(Icons.Rounded.ArrowDropDown, "Choose sound category")
            }
            DropdownMenu(open, { open = false }) {
                for (item in SoundCategory.entries) DropdownMenuItem(
                    text = { Text("${item.label} · ${options.level(item).label}") },
                    onClick = { category = item; open = false })
            }
        }
        Choices(Sensitivity.entries, options.level(category), { it.label }) { level ->
            val selected = category
            vm.settings { old ->
                val adjusted = old.soundDetection.adjust(selected, level)
                old.copy(soundDetection = adjusted, nudge = old.nudge && adjusted.snoreEnabled)
            }
        }
        Toggle("Loud sounds", options.loudEvents,
            "Flag sudden changes in volume even when no category matches. These can also trigger clips.") { on ->
            vm.settings { it.copy(soundDetection = it.soundDetection.copy(loudEvents = on)) }
        }
        if (options.loudEvents) SliderRow("Loud sound threshold", options.loudDb, -60..-10, 5,
            "${options.loudDb} dBFS") { db -> vm.settings { it.copy(soundDetection = it.soundDetection.copy(loudDb = db)) } }
        Hint("dBFS is relative to your microphone’s maximum level. A value closer to zero means louder sound.")
    }
}

private fun enableMic(vm: SleepModel, feature: String) {
    vm.settings {
        when (feature) {
            "sonar" -> it.copy(sonar = true)
            "clips" -> it.copy(noise = true, clips = true)
            else -> it.copy(noise = true)
        }
    }
}

@Composable
fun SensorReadings(s: Signals, prefs: Preferences) {
    fun number(v: Int?, unit: String = "") = v?.let { "$it$unit" } ?: "—"
    if (prefs.motion) {
        StatLine("Phone motion", number(s.movement, " / 100"))
        if (s.movement == null && s.motionStatus.isNotEmpty()) Hint(s.motionStatus)
    }
    if (prefs.light) {
        StatLine("Room light", number(s.lux, " lx"))
        if (s.lux == null && s.lightStatus.isNotEmpty()) Hint(s.lightStatus)
    }
    if (prefs.sonar) EchoReadings(s)
    if (prefs.noise) StatLine("Microphone level", number(s.db, " dBFS"))
    if (prefs.usesMic && s.micStatus.isNotEmpty() && s.micStatus != "Listening") Hint(s.micStatus, color = palette.tertiary)
    if (prefs.usesBluetooth) BluetoothReadings(s, prefs)
}

@Composable
private fun BluetoothReadings(s: Signals, prefs: Preferences) {
    if (prefs.bleAddress.isNotEmpty()) {
        StatLine("Heart rate", s.bpm?.let { "$it bpm" } ?: "—")
        if (s.rmssd != null) StatLine("HRV · RMSSD", "${s.rmssd} ms")
        if (prefs.oximeter == null && s.oxygen != null) StatLine("Oxygen", "${s.oxygen}%")
        Hint("${prefs.bleName.ifBlank { "Primary sensor" }} · ${s.btStatus}")
        s.sensorBattery?.let { AccessoryBattery("Sensor", it) }
    }
    prefs.oximeter?.let {
        StatLine("Oxygen", s.oxygen?.let { level -> "$level%" } ?: "—")
        Hint("${it.name.ifBlank { "Oximeter" }} · ${s.oxygenStatus}")
        s.oximeterBattery?.let { level -> AccessoryBattery("Oximeter", level) }
    }
}

@Composable
private fun AccessoryBattery(name: String, percent: Int) {
    val low = percent <= 15
    val label = "$name battery · $percent%" + if (low) " · Low" else ""
    Hint(label, color = if (low) palette.tertiary else palette.onSurfaceVariant)
}

@Composable
private fun EchoReadings(s: Signals) {
    StatLine("Sonar movement", s.echo?.let { "$it / 100" } ?: "—")
    if (s.echoStatus.isNotEmpty()) Hint(s.echoStatus + (s.snr?.let { " · $it dB SNR" } ?: ""))
    StatLine("Breath estimate", s.breaths?.let { "$it / min" } ?: "—")
    if (s.breaths == null) Hint("Needs a stable, repeating echo for at least 30 seconds.")
}
