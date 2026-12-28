package com.seemantgeolabs.xpsleep.ui

import android.os.VibrationEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.vibrator
import com.seemantgeolabs.xpsleep.core.*

/** A shortened ring can leave a delay like 2 min 50 s. Keep the seconds in alarm controls. */
internal fun alarmSeconds(seconds: Int) = if (seconds < 60 || seconds % 60 == 0) secondsText(seconds)
    else "${minutesText(seconds / 60)} ${seconds % 60} s"

internal val Alarm.soundDelayLabel: String?
    get() = delaySound.takeIf { it > 0L }?.let { "Sound after ${alarmSeconds((it / 1000).toInt())}" }

@Composable
internal fun AlarmSignal(alarm: Alarm) {
    val label = if (alarm.tone == Tone.SILENT) alarm.tone.label else alarm.soundDelayLabel ?: return
    Hint(label, color = palette.tertiary)
}

@Composable
internal fun PlaybackTime(title: String, seconds: Int, allowOff: Boolean = false, change: (Int) -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    fun label(time: Int) = if (time == 0) "Off" else alarmSeconds(time)
    Box {
        ListRow(null, title, null, tail = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label(seconds), style = face.titleMedium, color = palette.primary)
                Icon(Icons.Rounded.ArrowDropDown, null, tint = palette.primary)
            }
        }) { open = true }
        DropdownMenu(open, { open = false }) {
            val times = sortedSetOf(10, 30, seconds)
            if (allowOff) times += 0
            times.addAll(60..MAX_WAKE_SECONDS step 60)
            for (time in times) {
                DropdownMenuItem(
                    text = { Text(label(time)) },
                    modifier = Modifier.semantics { selected = time == seconds },
                    trailingIcon = { if (time == seconds) Icon(Icons.Rounded.Check, null) },
                    onClick = { open = false; change(time) },
                )
            }
        }
    }
}

@Composable
internal fun WakeTones(alarm: Alarm, change: (Alarm) -> Unit) {
    val selected = alarm.options.beat
    Gap()
    Text("Binaural tones", style = face.titleMedium)
    Choices(WakeBeat.entries, selected, { if (it == WakeBeat.OFF) "No beat" else "${it.hz} Hz" }) {
        change(alarm.copy(options = alarm.options.copy(beat = it)))
    }
    if (selected != WakeBeat.OFF) {
        Hint("Adds quiet 180 and ${180 + selected.hz} Hz tones under your alarm. The effect needs separate left and right channels. Test the alarm on your phone.")
    }
}

@Composable
fun VibrationSettings(alarm: Alarm, change: (Alarm) -> Unit) {
    val context = LocalContext.current
    val motor = remember(context) { context.vibrator() }
    val options = alarm.options
    Text("Vibration pattern", style = face.titleMedium)
    Choices(VibrationPattern.entries, options.vibration, VibrationPattern::label) { pattern ->
        change(alarm.copy(options = options.copy(vibration = pattern)))
    }
    if (motor.hasVibrator()) {
        var failed by remember { mutableStateOf(false) }
        Secondary("Try vibration", Icons.Rounded.Vibration) {
            failed = runCatching {
                check(AlarmClock.get(context).book.ringing.isEmpty())
                motor.vibrate(VibrationEffect.createWaveform(options.vibration.waveform(), -1))
            }.isFailure
        }
        if (failed) Hint("Couldn’t vibrate. Check for an active alarm and try again.", color = palette.error)
    } else {
        val warning = if (alarm.delaySound > 0) AlarmIssue.DELAY.message
            else "This device has no vibrator. Choose a sound so you can hear your alarm."
        Banner(warning, warn = true)
    }
    Gap()
    if (alarm.tone != Tone.SILENT) StaggeredStart(options) { change(alarm.copy(options = it)) }
}

@Composable
fun RingLength(alarm: Alarm, change: (Alarm) -> Unit) {
    val options = alarm.options
    Gap()
    if (options.backupAfterMin == 0) {
        Text("Stop ringing after", style = face.titleMedium)
        Choices(listOf(1, 2, 3, 5, 10, 15, 20, 30), options.ringMin, { "$it min" }) { time ->
            change(alarm.copy(options = options.copy(ringMin = time)))
        }
        Hint("An unanswered alarm stops after this interval and leaves a missed alarm notification.")
    } else {
        Hint("A backup takes over after ${minutesText(options.backupAfterMin)}. Change the interval under Backup alarm.")
    }
    PlaybackSummary(alarm)
}

@Composable
internal fun ReviewAlarmPlayback(alarm: Alarm, access: AlarmAccess) {
    val task = if (alarm.challenge == Challenge.NONE && !alarm.options.hold) "" else " · ${alarm.taskLabel}"
    Text("${alarm.soundLabel}$task", style = face.titleMedium)
    PlaybackSummary(alarm)
    access.warning(alarm.copy(enabled = true))?.let { Gap(); Hint(it.message, color = palette.tertiary) }
}

@Composable
internal fun PlaybackSummary(alarm: Alarm) {
    if (alarm.tone == Tone.SILENT) return
    val delay = alarm.delaySound
    val vibration = alarm.delayVibration
    val shortened = alarm.shortenedPlayback
    if (delay == 0L && vibration == 0L && !shortened && alarm.fadeSec < 60) return
    Gap(8)
    if (shortened) Hint("XP-Sleep shortened the delay or fade to fit the ringing time.", color = palette.tertiary)
    if (vibration > 0) Hint("Vibration starts after ${alarmSeconds((vibration / 1000).toInt())}.")
    val reaches = alarmSeconds(((delay + alarm.fadeMillis) / 1000).toInt())
    if (delay > 0) {
        val fade = if (alarm.fadeSec == 0) "" else " It reaches the chosen volume after $reaches."
        Hint("Sound starts after ${alarmSeconds((delay / 1000).toInt())}.$fade", color = palette.tertiary)
    } else if (alarm.fadeSec > 0) {
        Hint("Sound reaches the chosen volume after $reaches.")
    }
}
