package com.seemantgeolabs.xpsleep.ui

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.seemantgeolabs.xpsleep.Page
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.alarms.ClockState
import com.seemantgeolabs.xpsleep.core.AlarmAccess
import com.seemantgeolabs.xpsleep.core.AlarmIssue
import com.seemantgeolabs.xpsleep.core.Due
import com.seemantgeolabs.xpsleep.core.minutesUntil
import com.seemantgeolabs.xpsleep.platform.alarmAccess

@Composable
internal fun rememberAlarmAccess(): AlarmAccess {
    val context = LocalContext.current
    var access by remember(context) { mutableStateOf(context.alarmAccess()) }
    ObserveAudioSettings { access = context.alarmAccess() }
    return access
}

/** Refresh the review when the system volume panel, audio route or interruption settings change. */
@Composable
internal fun ObserveAudioSettings(sensors: Boolean = false, onChange: () -> Unit) {
    val context = LocalContext.current
    val refresh by rememberUpdatedState(onChange)
    LifecycleResumeEffect(context, sensors) {
        refresh()
        val main = Handler(Looper.getMainLooper())
        val audio = context.getSystemService(AudioManager::class.java)
        val devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) = refresh()
        }
        val volume = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
        val changes = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refresh()
        }
        val filter = IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        if (sensors) {
            audio.registerAudioDeviceCallback(devices, main)
            filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= 28) filter.addAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED)
        }
        context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volume)
        ContextCompat.registerReceiver(context, changes, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onPauseOrDispose {
            if (sensors) audio.unregisterAudioDeviceCallback(devices)
            context.contentResolver.unregisterContentObserver(volume)
            context.unregisterReceiver(changes)
        }
    }
}

@Composable
internal fun AlarmWarning(vm: SleepModel, clock: ClockState) {
    val issue = clock.planned?.let { rememberAlarmAccess().warning(it.alarm) }
    val message = if (issue == AlarmIssue.SCHEDULING) issue.message else clock.problem?.message ?: issue?.message ?: return
    Banner(message, Icons.Rounded.Alarm, warn = true, action = "Review settings") { vm.go(Page.HEALTH) }
    Gap()
}

internal fun Due.countdown(now: Long, label: String = "Alarm"): String {
    val minutes = minutesUntil(now)
    if (minutes == 0) return "$label due now"
    val days = minutes / 1440
    val rest = minutes % 1440
    val time = when {
        days == 0 -> minutesText(rest)
        rest == 0 -> quantity(days, "day")
        else -> "${quantity(days, "day")} ${minutesText(rest)}"
    }
    return "$label in $time"
}
