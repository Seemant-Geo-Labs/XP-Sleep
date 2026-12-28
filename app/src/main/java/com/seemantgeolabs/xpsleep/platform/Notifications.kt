package com.seemantgeolabs.xpsleep.platform

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import androidx.core.app.NotificationCompat
import com.seemantgeolabs.xpsleep.MainActivity
import com.seemantgeolabs.xpsleep.R
import com.seemantgeolabs.xpsleep.alarms.AlarmActivity
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.core.Ring
import com.seemantgeolabs.xpsleep.core.Tone
import com.seemantgeolabs.xpsleep.core.delaySound
import com.seemantgeolabs.xpsleep.core.delayVibration

const val TRACK = "tracking"
const val WAKE = "alarms"
const val BED = "bedtime"
const val MUSIC = "sleep_audio"
const val INFO = "updates"
const val CHECK_CHANNEL = "wake_checks"
const val TRACK_ID = 201
const val RING_ID = 202
const val MUSIC_ID = 203
const val BED_ID = 204
const val CHECK_ID = 205
const val RESULT_ID = 206
const val BLOCKED_ID = 208
const val SCHEDULE_ID = 209
internal const val ALARM_STATUS_ID = 210
const val PI_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

fun Context.unlocked() = getSystemService(UserManager::class.java).isUserUnlocked
fun Context.notifications() = getSystemService(NotificationManager::class.java)
fun Context.fullScreenAllowed() = Build.VERSION.SDK_INT < 34 || notifications().canUseFullScreenIntent()

fun Context.channels() {
    notifications().createNotificationChannels(listOf(
        NotificationChannel(WAKE, "Wake-up alarms", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shows the alarm on your lock screen. XP-Sleep plays your chosen alarm sound."
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        },
        NotificationChannel(TRACK, "Sleep tracking", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        NotificationChannel(MUSIC, "Wind-down audio", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        NotificationChannel(BED, "Bedtime reminders", NotificationManager.IMPORTANCE_DEFAULT),
        NotificationChannel(INFO, "Sleep reports and updates", NotificationManager.IMPORTANCE_DEFAULT),
        NotificationChannel(CHECK_CHANNEL, "Wake-up checks", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Asks you to confirm you’re awake before a follow-up alarm rings."
        },
    ))
}

fun Context.notice(channel: String, title: String, text: String): NotificationCompat.Builder =
    NotificationCompat.Builder(this, channel).setSmallIcon(R.drawable.ic_status)
        .setContentTitle(title).setContentText(text).setOnlyAlertOnce(true)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

fun Context.openApp(page: String = "sleep", id: String? = null): PendingIntent =
    PendingIntent.getActivity(this, page.hashCode(), Intent(this, MainActivity::class.java)
        .putExtra("page", page).putExtra("id", id)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PI_FLAGS)

/** Open the alarm controls even before first unlock, without opening the private journal. */
internal fun Context.openRing(ring: Ring): PendingIntent =
    PendingIntent.getActivity(this, 1, Intent(this, AlarmActivity::class.java)
        .addCategory(ring.occurrence).putExtra(AlarmClock.RETRY, ring.occurrence)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PI_FLAGS)

fun Context.post(id: Int, note: Notification) {
    if (notifications().areNotificationsEnabled()) runCatching { notifications().notify(id, note) }
}

/** Android keeps each channel's original sound and vibration settings across later notifications. */
internal fun Ring.blockedChannel(age: Long): NotificationChannel {
    val alarm = due.alarm
    val sound = alarm.tone != Tone.SILENT && age >= alarm.delaySound
    val vibrate = alarm.vibrate && age >= alarm.delayVibration
    val (id, name) = when {
        !sound -> "alarm_errors_vibrate" to "Blocked alarms · vibration"
        !vibrate -> "alarm_errors_sound" to "Blocked alarms · sound"
        else -> "alarm_errors" to "Blocked alarms"
    }
    return NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
        val tone = if (sound) RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) else null
        setSound(tone, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        enableVibration(vibrate)
    }
}

internal fun Context.alarmBlocked(ring: Ring) {
    val age = (SystemClock.elapsedRealtime() - ring.startElapsed(timebase())).coerceAtLeast(0)
    val remaining = ring.due.alarm.ringDuration - age
    if (remaining <= 0) return
    val channel = ring.blockedChannel(age)
    notifications().createNotificationChannel(channel)
    post(BLOCKED_ID, notice(channel.id, "Time to wake up", "Android stopped alarm playback. Tap to open your alarm.")
        .setTimeoutAfter(remaining)
        .setCategory(NotificationCompat.CATEGORY_ALARM).setContentIntent(openRing(ring)).setAutoCancel(true).build())
}
