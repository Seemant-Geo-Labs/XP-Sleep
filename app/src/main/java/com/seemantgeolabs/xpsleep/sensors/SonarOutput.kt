package com.seemantgeolabs.xpsleep.sensors

import android.media.AudioDeviceInfo
import android.media.AudioManager

/** Allow only known internal endpoints alongside the speaker. A new output type needs review. */
internal fun externalOutput(type: Int) = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_TELEPHONY -> false
    else -> true
}

private fun Array<AudioDeviceInfo>.hasExternalOutput() = any { externalOutput(it.type) }

internal fun AudioManager.hasExternalOutput() = getDevices(AudioManager.GET_DEVICES_OUTPUTS).hasExternalOutput()

/** Check the same output route before promising a wake window and before starting the tone. */
internal fun AudioManager.sonarSpeaker(): AudioDeviceInfo? {
    if (getStreamVolume(AudioManager.STREAM_MUSIC) == 0 || isStreamMute(AudioManager.STREAM_MUSIC)) return null
    val outputs = getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    if (outputs.hasExternalOutput()) return null
    return outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
}
