package com.seemantgeolabs.xpsleep.platform

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.vibrator
import com.seemantgeolabs.xpsleep.core.AlarmAccess
import com.seemantgeolabs.xpsleep.core.AlarmInterruption

internal fun Context.alarmAccess(): AlarmAccess {
    val audio = getSystemService(AudioManager::class.java)
    val manager = notifications()
    val importance = manager.getNotificationChannel(WAKE)?.importance ?: NotificationManager.IMPORTANCE_NONE
    val interruption = when (manager.currentInterruptionFilter) {
        NotificationManager.INTERRUPTION_FILTER_ALL, NotificationManager.INTERRUPTION_FILTER_ALARMS -> AlarmInterruption.ALLOWED
        NotificationManager.INTERRUPTION_FILTER_NONE -> AlarmInterruption.SILENCED
        else -> AlarmInterruption.CHECK_PRIORITY
    }
    return AlarmAccess(
        exact = AlarmClock.get(this).exact,
        notifications = manager.areNotificationsEnabled() && importance >= NotificationManager.IMPORTANCE_HIGH,
        fullScreen = fullScreenAllowed(),
        volume = if (audio.isStreamMute(AudioManager.STREAM_ALARM)) 0 else audio.getStreamVolume(AudioManager.STREAM_ALARM),
        maximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM),
        vibrator = vibrator().hasVibrator(),
        interruption = interruption,
        files = runCatching { contentResolver.readableAudio() }.getOrDefault(emptySet()),
    )
}
