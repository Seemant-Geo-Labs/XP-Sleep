package com.seemantgeolabs.xpsleep.sensors

import android.Manifest
import android.content.Context
import android.media.*
import android.os.Process
import android.os.SystemClock
import com.seemantgeolabs.xpsleep.audio.SoundClassifier
import com.seemantgeolabs.xpsleep.core.*
import java.io.Closeable
import kotlin.concurrent.thread

/** One recording stream serves both optional features. Sonar alone never starts the clip buffer. */
internal class Microphone(
    private val context: Context, private val prefs: Preferences,
    private val window: SensorWindow, private val time: () -> Long, private val event: SoundDetection,
) : Closeable {
    private val audio = context.getSystemService(AudioManager::class.java)
    @Volatile private var active = false
    @Volatile private var recorder: MicrophoneInput? = null
    @Volatile private var probe: AudioTrack? = null
    private var worker: Thread? = null

    private fun transmit(sonar: Sonar): AudioTrack {
        val speaker = requireNotNull(audio.sonarSpeaker())
        val tone = sonar.probe()
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(Sonar.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(tone.size * 2).build()
        try {
            require(track.setPreferredDevice(speaker))
            require(track.write(tone, 0, tone.size) == tone.size)
            require(track.setLoopPoints(0, tone.size, -1) == AudioTrack.SUCCESS)
            track.setVolume(0.22f)
            track.play()
            return track
        } catch (failure: Exception) {
            track.release()
            throw failure
        }
    }

    fun start(session: SessionSensors? = null) {
        if (!context.granted(Manifest.permission.RECORD_AUDIO)) {
            window.micStatus = "Microphone permission needed"
            return
        }
        recorder = session?.takeInput()
        active = true
        try {
            worker = thread(name = "XP microphone", isDaemon = true, block = ::run)
        } catch (failure: Throwable) {
            recorder?.close()
            throw failure
        }
    }

    private fun run() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE)
            if (active) listen()
        } catch (_: Exception) {
            if (active) window.loseMicrophone("Microphone unavailable · close other recording apps", prefs.sonar)
        } finally {
            stopProbe()
            runCatching { recorder?.close() }
            recorder = null
        }
    }

    private fun openInput(sonar: Boolean): MicrophoneInput? {
        recorder?.let { return it }
        val input = runCatching {
            MicrophoneInput.open(context, if (sonar) Sonar.RATE else 16_000)
        }.getOrElse {
            if (sonar) window.echoStatus = "48 kHz recording unavailable"
            if (!prefs.noise) return null
            MicrophoneInput.open(context, 16_000, basic = true)
        }
        recorder = input
        return input
    }

    @Synchronized private fun startProbe(): Sonar? {
        if (!active) return null
        val sonar = Sonar(prefs.carrierHz)
        probe = runCatching { transmit(sonar) }.getOrNull()
        if (probe == null) { window.echoStatus = "Sonar off · check media volume and speaker"; return null }
        window.echoStatus = "Checking echo…"
        return sonar
    }

    private fun listen() {
        val permitted = prefs.sonar && audio.sonarSpeaker() != null
        if (prefs.sonar && !permitted) window.echoStatus = if (audio.hasExternalOutput())
            "Disconnect external audio devices for sonar" else "Sonar off · check media volume and speaker"
        if (!permitted && !prefs.noise) return
        val input = openInput(permitted) ?: return
        if (!active || blocked(input)) return
        window.micStatus = "Listening"
        val rate = input.record.sampleRate
        val sonar = if (permitted && rate == Sonar.RATE) startProbe() else null
        if (sonar == null && !prefs.noise) return
        AcousticFrames(window, rate, sonar).use { frames ->
            if (prefs.noise) frames.listen({ SoundClassifier(context) }, prefs, time, event)
            process(input, frames)
        }
    }

    private fun blocked(input: MicrophoneInput): Boolean {
        if (!input.silenced && !audio.isMicrophoneMute) return false
        stopProbe()
        window.loseMicrophone("Android silenced the microphone. Check microphone access.", prefs.sonar)
        return true
    }

    private fun read(input: AudioRecord, block: ShortArray): Boolean {
        var count = 0
        while (count < block.size && active) {
            val amount = input.read(block, count, block.size - count, AudioRecord.READ_BLOCKING)
            if (amount <= 0) error("Input stopped")
            count += amount
        }
        return active
    }

    private fun lostOutput(): Boolean {
        val route = probe?.routedDevice
        return audio.sonarSpeaker() == null || (route != null && route.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }

    private fun process(input: MicrophoneInput, frames: AcousticFrames) {
        var ticks = 0
        frames.capture(SystemClock::elapsedRealtime) { block ->
            if (!read(input.record, block)) return@capture false
            ++ticks
            if ((input.silenced || ticks % Sonar.FPS == 0) && blocked(input)) return@capture false
            if (frames.probing && ticks % 5 == 0 && lostOutput()) {
                stopProbe()
                window.echoStatus = "Sonar stopped · audio output changed"
                frames.stopSonar()
                return@capture prefs.noise
            }
            true
        }
    }

    @Synchronized private fun stopProbe() {
        val track = probe
        probe = null
        runCatching { track?.stop() }
        runCatching { track?.release() }
    }

    override fun close() {
        active = false
        stopProbe()
        runCatching { recorder?.record?.stop() }
        worker?.interrupt()
    }
}
