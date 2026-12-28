package com.seemantgeolabs.xpsleep.audio

import android.content.Context
import android.media.*
import android.os.Process
import android.provider.Settings
import androidx.core.net.toUri
import com.seemantgeolabs.xpsleep.core.Alarm
import com.seemantgeolabs.xpsleep.core.Tone
import com.seemantgeolabs.xpsleep.core.WakeBeat
import com.seemantgeolabs.xpsleep.platform.readableAudio
import java.io.Closeable
import kotlin.concurrent.thread
import kotlin.math.max

/** Holds audio focus for one consumer. Volume never changes a system stream setting. */
class Player(
    private val context: Context,
    private val alarm: Alarm? = null,
    private val onLost: () -> Unit = {},
) : Closeable {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(if (alarm == null) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(
        if (alarm == null) AudioManager.AUDIOFOCUS_GAIN else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
    ).setAudioAttributes(attributes).setOnAudioFocusChangeListener {
        if (alarm == null && it < 0) onLost()
    }.build()
    private val synth = Synthesis(alarm?.tone, alarm?.options?.beat ?: WakeBeat.OFF)
    @Volatile private var playing = false
    private var worker: Thread? = null
    private var media: AudioFile? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var volume: Float = 1f
    fun gain(value: Float) {
        volume = value.coerceIn(0f, 1f)
        runCatching { track?.setVolume(volume) }
        media?.gain(volume)
    }
    fun adjust(mix: Map<String, Int>) = synth.mix(mix)

    fun play() {
        if (playing || alarm?.tone == Tone.SILENT) return
        if (!acquireFocus()) return
        if (alarm != null && alarm.tone in listOf(Tone.SYSTEM, Tone.LOCAL)) playUri(alarm)
        else startSynth()
    }

    private fun acquireFocus(): Boolean {
        val granted = manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        playing = granted || alarm != null
        if (!playing) onLost()
        return playing
    }

    /** Keep media focus across files. An unavailable lullaby must never trigger alarm audio. */
    internal fun playTrack(file: String, completed: () -> Unit, failed: () -> Unit) {
        check(alarm == null && worker == null)
        if (!playing && !acquireFocus()) return
        media?.close()
        media = AudioFile(attributes, volume, { it.openDocument(file) }, failed).also { it.play(completed) }
    }

    private fun MediaPlayer.openDocument(file: String) {
        val resolver = context.contentResolver
        require(file in resolver.readableAudio())
        resolver.openAssetFileDescriptor(file.toUri(), "r").use { setDataSource(requireNotNull(it)) }
    }

    private fun playUri(alarm: Alarm) {
        media = AudioFile(attributes, volume, {
            if (alarm.tone == Tone.LOCAL) it.openDocument(alarm.audioUri)
            else it.setDataSource(context, Settings.System.DEFAULT_ALARM_ALERT_URI)
        }) {
            media = null
            if (playing) startSynth()
        }.also { it.play() }
    }

    private fun startSynth() {
        worker = thread(name = "XP audio", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            var local: AudioTrack? = null
            try {
                val minBytes = AudioTrack.getMinBufferSize(Synthesis.RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
                val pcm = AudioFormat.Builder().setSampleRate(Synthesis.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                local = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(pcm)
                    .setBufferSizeInBytes(max(12_000, minBytes * 2)).build()
                track = local
                local.setVolume(volume)
                local.play()
                val buffer = ShortArray(2400)
                while (playing) {
                    synth.render(buffer)
                    if (local.write(buffer, 0, buffer.size) < 0) error("Audio output interrupted")
                }
            } catch (_: Exception) {
                if (playing) onLost()
            } finally {
                runCatching { local?.release() }
                track = null
            }
        }
    }

    override fun close() {
        playing = false
        runCatching { manager.abandonAudioFocusRequest(focus) }
        media?.close()
        media = null
        runCatching { track?.pause() }
        worker?.interrupt()
    }
}
