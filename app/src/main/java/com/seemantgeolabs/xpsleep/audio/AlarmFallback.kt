package com.seemantgeolabs.xpsleep.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** The last resort after PCM output fails. Android can block while resolving its default alarm. */
internal class AlarmFallback(scope: CoroutineScope, initial: Float, open: () -> Ringtone?) : Closeable {
    private val levels = Channel<Float>(Channel.CONFLATED)
    private val playback = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
        var tone: Ringtone? = null
        try {
            tone = open() ?: return@launch
            ensureActive()
            tone.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            if (Build.VERSION.SDK_INT >= 28) tone.isLooping = true
            for (level in levels) {
                if (Build.VERSION.SDK_INT >= 28) tone.volume = level
                // Android 8 has no looping control. The service sends a level at least once a second.
                if (!tone.isPlaying) {
                    ensureActive()
                    tone.play()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            // A failed audio service must leave dismissal, vibration and later attempts available.
        } finally {
            runCatching { tone?.stop() }
        }
    }

    init { gain(initial) }

    /** Each ring owns one job. A late or repeated failure cannot restart it after dismissal. */
    fun play() {
        playback.start()
    }

    fun gain(level: Float) {
        levels.trySend(level.coerceIn(0f, 1f))
    }

    override fun close() {
        playback.cancel()
        levels.cancel()
    }
}

internal fun Context.defaultAlarmTone(): Ringtone? =
    RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
