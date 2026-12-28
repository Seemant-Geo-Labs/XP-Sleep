package com.seemantgeolabs.xpsleep.sensors

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.*
import android.os.Build
import androidx.annotation.RequiresApi
import com.seemantgeolabs.xpsleep.core.Preferences
import com.seemantgeolabs.xpsleep.core.Sonar
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Android can silence this client even when the permission and global mute checks both pass. */
internal class MicrophoneInput private constructor(val record: AudioRecord) : Closeable {
    @Volatile var silenced = false
        private set
    private var unregister: (() -> Unit)? = null

    @RequiresApi(29)
    private fun observe(): CountDownLatch {
        val ready = CountDownLatch(1)
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                // An AudioRecord listener receives changes for this recorder alone.
                val current = configs.firstOrNull() ?: return
                if (current.isClientSilenced) silenced = true
                ready.countDown()
            }
        }
        record.registerAudioRecordingCallback({ it.run() }, callback)
        unregister = { record.unregisterAudioRecordingCallback(callback) }
        return ready
    }

    private fun start(audio: AudioManager) {
        check(record.state == AudioRecord.STATE_INITIALIZED)
        audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ?.let { record.setPreferredDevice(it) }
        val ready = if (Build.VERSION.SDK_INT >= 29) observe() else null
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        if (Build.VERSION.SDK_INT >= 29) {
            // The initial configuration may arrive after startRecording returns. Never wait indefinitely for it.
            val current = record.activeRecordingConfiguration ?: run {
                ready?.await(300, TimeUnit.MILLISECONDS)
                record.activeRecordingConfiguration
            }
            // A timeout alone does not establish that Android will supply microphone input.
            check(current != null || ready?.count == 0L)
            if (current?.isClientSilenced == true) silenced = true
        }
        if (audio.isMicrophoneMute) silenced = true
    }

    override fun close() {
        try { unregister?.invoke() } finally { record.release() }
    }

    companion object {
        fun open(context: Context, rate: Int, basic: Boolean = false): MicrophoneInput {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Microphone permission needed")
            }
            val audio = context.getSystemService(AudioManager::class.java)
            val source = when {
                basic -> MediaRecorder.AudioSource.MIC
                audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true" ->
                    MediaRecorder.AudioSource.UNPROCESSED
                else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            }
            val channel = AudioFormat.CHANNEL_IN_MONO
            val format = AudioFormat.ENCODING_PCM_16BIT
            val min = AudioRecord.getMinBufferSize(rate, channel, format)
            require(min > 0)
            val input = MicrophoneInput(AudioRecord(source, rate, channel, format, maxOf(rate, min) * 2))
            try {
                check(input.record.sampleRate == rate)
                input.start(audio)
                return input
            } catch (failure: Throwable) {
                input.close()
                throw failure
            }
        }
    }
}

/** The tracking service owns the input until the first sensor connection accepts it. */
internal class SessionSensors(private val context: Context) : SensorFactory {
    private var pending: MicrophoneInput? = null

    /** Only called after confirmation. No sound is read or transmitted while arming the alarm. */
    fun checkSonar(): Boolean {
        pending?.let { return !it.silenced }
        val input = runCatching { MicrophoneInput.open(context, Sonar.RATE) }.getOrNull() ?: return false
        pending = input
        return !input.silenced
    }

    fun takeInput() = pending.also { pending = null }

    override fun create(prefs: Preferences, time: () -> Long, detection: SoundDetection) =
        SensorHub(context, prefs, time, session = this, event = detection)
}
