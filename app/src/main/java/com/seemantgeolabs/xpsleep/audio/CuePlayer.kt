package com.seemantgeolabs.xpsleep.audio

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.vibrator
import com.seemantgeolabs.xpsleep.core.Cue
import com.seemantgeolabs.xpsleep.core.CueMode
import kotlinx.coroutines.delay

/** A cue never changes the system volume or cancels an alarm's vibration. */
suspend fun playCue(context: Context, cue: Cue): Boolean {
    cue.checked()
    val alarms = AlarmClock.get(context)
    if (alarms.book.ringing.isNotEmpty()) return false
    val audible = context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC) > 0
    val tone = if (cue.mode == CueMode.VIBRATE || !audible) null else runCatching {
        ToneGenerator(AudioManager.STREAM_MUSIC, cue.volume)
    }.getOrNull()
    val vibrator = context.vibrator().takeIf { cue.mode != CueMode.BEEP && it.hasVibrator() }
    if (tone == null && vibrator == null) return false
    var sent = false
    try {
        repeat(cue.pulses) {
            if (alarms.book.ringing.isNotEmpty()) return sent
            if (runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 110) }.getOrNull() == true) sent = true
            if (vibrator != null) {
                val effect = VibrationEffect.createOneShot(cue.vibrationMs.toLong(), 70)
                if (runCatching { vibrator.vibrate(effect) }.isSuccess) sent = true
            }
            delay(850)
        }
    } finally {
        tone?.release()
    }
    return sent
}
