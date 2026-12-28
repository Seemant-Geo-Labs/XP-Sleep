package com.seemantgeolabs.xpsleep.ui

import android.os.VibrationEffect
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.vibrator
import com.seemantgeolabs.xpsleep.core.*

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
        Banner("This device has no vibrator. Choose a sound so you can hear your alarm.", warn = true)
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
    val shortDelay = alarm.vibrate && maxOf(options.soundDelaySec, options.vibrationDelaySec) * 1000L >
        maxOf(alarm.delaySound, alarm.delayVibration)
    if (alarm.tone != Tone.SILENT && (shortDelay || alarm.fadeMillis < alarm.fadeSec * 1000L)) {
        Gap()
        val reaches = secondsText(((alarm.delaySound + alarm.fadeMillis) / 1000).toInt())
        val signal = if (alarm.delayVibration > 0) " Vibration starts after ${alarm.delayVibration / 1000} s." else ""
        Hint("To fit the ringing interval, sound reaches the chosen volume after $reaches.$signal", color = palette.tertiary)
    }
}
