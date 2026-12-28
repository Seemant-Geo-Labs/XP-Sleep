package com.seemantgeolabs.xpsleep.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.os.Build
import android.os.Process
import com.seemantgeolabs.xpsleep.audio.Downsample
import com.seemantgeolabs.xpsleep.audio.SoundWindow
import com.seemantgeolabs.xpsleep.core.*
import java.io.Closeable
import kotlin.concurrent.thread

/** One recording stream serves both optional features. Sonar alone never starts the clip buffer. */
class Microphone(
    private val context: Context, private val prefs: Preferences,
    private val window: SensorWindow, private val time: () -> Long, private val event: (Event, ShortArray?) -> Unit,
) : Closeable {
    private val audio = context.getSystemService(AudioManager::class.java)
    @Volatile private var active = false
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var probe: AudioTrack? = null
    private var worker: Thread? = null

    private val external = buildSet {
        add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        add(AudioDeviceInfo.TYPE_USB_HEADSET)
        add(AudioDeviceInfo.TYPE_USB_DEVICE)
        if (Build.VERSION.SDK_INT >= 28) add(AudioDeviceInfo.TYPE_HEARING_AID)
        if (Build.VERSION.SDK_INT >= 31) {
            add(AudioDeviceInfo.TYPE_BLE_HEADSET)
            add(AudioDeviceInfo.TYPE_BLE_SPEAKER)
        }
    }
    private fun externalOutput() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in external }

    private fun transmit(sonar: Sonar): AudioTrack {
        val speaker = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).first { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        require(!externalOutput() && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0)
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

    fun start() {
        if (!context.granted(Manifest.permission.RECORD_AUDIO)) {
            window.micStatus = "Microphone permission needed"
            return
        }
        active = true
        worker = thread(name = "XP microphone", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE)
            try { listen() }
            catch (_: Exception) {
                if (active) window.micStatus = "Microphone unavailable · close other recording apps"
            } finally {
                stopProbe()
                runCatching { recorder?.release() }
                recorder = null
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun input(hz: Int, source: Int): AudioRecord {
        val min = AudioRecord.getMinBufferSize(hz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        require(min > 0)
        return AudioRecord(source, hz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(hz * 2, min * 2))
            .also { if (it.state != AudioRecord.STATE_INITIALIZED) { it.release(); error("Unsupported input") } }
    }

    private fun openInput(sonar: Boolean): AudioRecord? {
        val raw = audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val rate = if (sonar) Sonar.RATE else 16_000
        val input = runCatching {
            input(rate, if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION)
        }.getOrElse {
            if (sonar) window.echoStatus = "48 kHz recording unavailable"
            if (!prefs.noise) return null
            input(16_000, MediaRecorder.AudioSource.MIC)
        }
        recorder = input
        audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ?.let { input.setPreferredDevice(it) }
        input.startRecording()
        check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        window.micStatus = "Listening"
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
        val permitted = prefs.sonar && !externalOutput()
        if (prefs.sonar && !permitted) window.echoStatus = "Disconnect headphones or Bluetooth audio for sonar"
        if (!permitted && !prefs.noise) return
        val input = openInput(permitted) ?: return
        val sonar = if (permitted && input.sampleRate == Sonar.RATE) startProbe() else null
        if (sonar == null && !prefs.noise) return
        val sounds = if (prefs.noise) SoundWindow(context, prefs.clips, event, window::noise,
            { window.micStatus = it }, prefs.soundDetection, time) else null
        sounds.use { process(input, sonar, it) }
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

    private fun routedAway(): Boolean {
        val route = probe?.routedDevice
        return externalOutput() || (route != null && route.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
    }

    private fun process(input: AudioRecord, initial: Sonar?, sounds: SoundWindow?) {
        var sonar = initial
        val rate = input.sampleRate
        val block = ShortArray(rate / Sonar.FPS)
        val down = Downsample()
        val speech = ShortArray(640)
        var ticks = 0
        try {
            while (read(input, block)) {
                if (sonar != null && ++ticks % 5 == 0 && routedAway()) {
                    stopProbe()
                    window.echoStatus = "Sonar stopped · audio output changed"
                    sonar = null
                    if (!prefs.noise) break
                }
                sonar?.let {
                    val elapsed = android.os.SystemClock.elapsedRealtime()
                    window.echo(it.process(block, elapsed), elapsed)
                }
                if (sounds == null) continue
                if (rate == Sonar.RATE) { down.apply(block, speech); sounds.feed(speech) }
                else sounds.feed(block)
            }
        } finally {
            block.fill(0)
            speech.fill(0)
            down.reset()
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
        runCatching { recorder?.stop() }
        worker?.interrupt()
    }
}
