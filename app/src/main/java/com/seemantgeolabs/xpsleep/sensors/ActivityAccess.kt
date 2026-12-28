package com.seemantgeolabs.xpsleep.sensors

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioManager
import com.seemantgeolabs.xpsleep.core.Preferences
import com.seemantgeolabs.xpsleep.core.SensorAccess

private fun Context.microphoneAvailable() = granted(Manifest.permission.RECORD_AUDIO) &&
    packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) &&
    runCatching { !getSystemService(AudioManager::class.java).isMicrophoneMute }.getOrDefault(false)

private fun Context.bluetoothAvailable() = canConnect() && packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&
    runCatching { getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)

/** Preview access without opening a sensor. The service checks again after the permission prompt. */
internal fun Context.sensorAccess(prefs: Preferences) = SensorAccess(
    motion = !prefs.timerOnly && prefs.motion && runCatching {
        getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }.getOrDefault(false),
    microphone = prefs.usesMic && microphoneAvailable(),
    speaker = !prefs.timerOnly && prefs.sonar &&
        runCatching { getSystemService(AudioManager::class.java).sonarSpeaker() != null }.getOrDefault(false),
    bluetooth = prefs.usesBluetooth && bluetoothAvailable(),
)
