package com.seemantgeolabs.xpsleep.alarms

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.os.*
import androidx.annotation.MainThread
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.seemantgeolabs.xpsleep.audio.AlarmFallback
import com.seemantgeolabs.xpsleep.audio.Player
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.audio.defaultAlarmTone
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Suppress("DEPRECATION")
fun Context.vibrator(): Vibrator = if (Build.VERSION.SDK_INT >= 31)
    getSystemService(VibratorManager::class.java).defaultVibrator else getSystemService(Vibrator::class.java)

class AlarmService : Service() {
    companion object {
        internal const val SMART_NOTICE = "Smart wake-up · activity detected"
        private const val SNOOZE = "snooze"
        private const val DISMISS = "dismiss"
        private val current = MutableStateFlow<Ring?>(null)
        val active = current.asStateFlow()
        private val lowered = MutableStateFlow<TaskVolume?>(null)
        internal val taskVolume = lowered.asStateFlow()

        @MainThread
        internal fun lowerSound(ring: Ring, clock: Timebase) {
            if (ring != current.value || lowered.value != null) return
            lowered.value = ring.lowerForTask(clock, SystemClock.elapsedRealtime())
        }

        // Android ignores extras when comparing pending intents. Even the same alarm and
        // deadline can ring again, so each action also has a distinct occurrence category.
        private fun response(context: Context, ring: Ring, action: String) =
            Intent(context, AlarmService::class.java).setAction(action).addCategory(ring.occurrence)
                .putExtra("occurrence", ring.occurrence).putExtra("deadline", ring.due.at)

        fun respond(context: Context, ring: Ring, snooze: Boolean, minutes: Int? = null) {
            val intent = response(context, ring, if (snooze) SNOOZE else DISMISS)
            context.startService(intent.putExtra("minutes", minutes ?: 0))
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val clock by lazy { AlarmClock.get(this) }
    // A dismissal or timeout can run while Android is already delivering a newer start.
    private var lastStartId = 0
    private var task: Job? = null
    private var music: Player? = null
    private var backup: AlarmFallback? = null
    private var flip: FlipListener? = null
    private var ringing: Ring?
        get() = current.value
        set(value) { current.value = value }
    private var lock: PowerManager.WakeLock? = null

    override fun onCreate() { super.onCreate(); channels() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent == null) clock.recoverPlayback()
        if (intent?.action == SNOOZE || intent?.action == DISMISS) {
            resolve(intent)
        }
        val early = intent?.getStringExtra(AlarmClock.EARLY)
        if (early == null) next(intent?.getStringExtra(AlarmClock.RETRY))
        else clock.acceptEarly(early, ::promote)?.let { next(promoted = it) }
        if (ringing != null) return START_STICKY
        // Android still requires foreground mode when a cancellation beats service delivery.
        // Only playback requests use startForegroundService. Dismiss and snooze use startService.
        if (early != null || intent?.hasExtra(AlarmClock.RETRY) == true) promote(null)
        stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun next(retry: String? = null, promoted: Ring? = null) {
        val ring = clock.book.ringing.firstOrNull()
        if (ring == null) return silence()
        if (ringing?.occurrence == ring.occurrence) return
        silence()
        if (ring != promoted && !promote(ring)) {
            clock.playbackBlocked(ring, retry)
            return
        }
        ringing = ring
        clock.playbackStarted(ring)
        lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XP-Sleep:alarm")
            .apply { acquire(31 * MINUTE) }
        if (unlocked()) {
            SoundService.stop()
            record(ring, EventType.ALARM)
        }
        watch(ring)
    }

    // Android 15+ can still attribute the first alarm after boot to BOOT_COMPLETED.
    // The exact-alarm service type also covers vibration-only alarms.
    private fun promote(ring: Ring?): Boolean {
        return try {
            val type = when {
                Build.VERSION.SDK_INT >= 34 && clock.exact -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
                Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                else -> 0
            }
            if (ring == null) {
                // A separate ID keeps a following real alarm eligible for its full-screen alert.
                val status = notice(WAKE, "XP-Sleep", "Checking alarm status").setSilent(true)
                    .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED).build()
                ServiceCompat.startForeground(this, ALARM_STATUS_ID, status, type)
            } else ServiceCompat.startForeground(this, RING_ID, alarmNotification(ring, openRing(ring)), type)
            true
        } catch (_: RuntimeException) {
            // Android can reject the service type, notification or permission at promotion time.
            false
        }
    }

    private fun alarmNotification(ring: Ring, show: PendingIntent): Notification {
        val due = ring.deadlineAt(timebase())
        val alarm = due.alarm
        fun action(name: String) = PendingIntent.getService(this, name.hashCode(), response(this, ring, name), PI_FLAGS)
        val label = when {
            ring.smart -> SMART_NOTICE
            alarm.challenge != Challenge.NONE -> "Tap to complete the wake-up task"
            else -> "Time to wake up"
        }
        val name = if (clock.book.privacyScreen) "XP-Sleep alarm" else alarm.label
        val note = notice(WAKE, name, label).setOngoing(true).setAutoCancel(false).setWhen(ring.started).setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MAX).setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(show).setFullScreenIntent(show, true).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val minutes = minOf(alarm.snoozeLimit(now(), due.at), alarm.snoozeLength)
        if (minutes > 0 && clock.exact) note.addAction(0, "Snooze $minutes min", action(SNOOZE))
        if ((alarm.challenge == Challenge.NONE && !alarm.options.hold) || alarm.kind == AlarmKind.TEST)
            note.addAction(0, "Dismiss", action(DISMISS))
        else note.addAction(0, "Open task", show)
        return note.build()
    }

    private fun play(alarm: Alarm, level: Float) {
        val fallback = AlarmFallback(scope, level, applicationContext::defaultAlarmTone)
        backup = fallback
        try {
            val audio = Player(this, alarm, fallback::play)
            music = audio
            audio.gain(level)
            audio.play()
        } catch (_: RuntimeException) {
            // Audio setup itself can fail before the player starts its worker.
            fallback.play()
        }
    }

    private suspend fun vibrate(alarm: Alarm, elapsed: Long) {
        delay(alarm.delayVibration - elapsed)
        val effect = VibrationEffect.createWaveform(alarm.options.vibration.waveform(), 0)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                val attributes = VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_ALARM).build()
                vibrator().vibrate(effect, attributes)
            } else {
                val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                vibrator().vibrate(effect, attributes)
            }
        }
    }

    private fun watch(ring: Ring) {
        val current = timebase()
        val due = ring.deadlineAt(current)
        val alarm = due.alarm
        if (alarm.options.flip && alarm.snoozeLimit(now(), due.at) > 0 && clock.exact)
            flip = runCatching { FlipListener(this) { respond(this, ring, true) } }.getOrNull()
        val elapsed = (SystemClock.elapsedRealtime() - ring.startElapsed(current)).coerceIn(0, alarm.ringDuration - 1000)
        val start = SystemClock.elapsedRealtime() - elapsed
        task = scope.launch {
            if (alarm.vibrate) launch { vibrate(alarm, elapsed) }
            delay(alarm.delaySound - elapsed)
            ringUntilTimeout(ring, start)
            if (isActive) {
                val result = clock.timeout(ring)
                if (result != RingTimeout.STALE) record(ring, EventType.TIMEOUT)
                val label = if (clock.book.privacyScreen) "Open XP-Sleep for details." else alarm.label
                if (result == RingTimeout.MISSED && alarm.kind != AlarmKind.TEST) post(207, notice(INFO, "Missed alarm", label)
                    .setContentIntent(openApp("alarms")).setAutoCancel(true).build())
                next()
                if (ringing == null) stopSelf(lastStartId)
            }
        }
    }

    private suspend fun ringUntilTimeout(ring: Ring, start: Long) {
        val alarm = ring.due.alarm.copy(tone = ring.playbackTone())
        if (alarm.tone == Tone.SILENT) return delay(start + alarm.ringDuration - SystemClock.elapsedRealtime())
        while (currentCoroutineContext().isActive && SystemClock.elapsedRealtime() - start < alarm.ringDuration) {
            val elapsed = SystemClock.elapsedRealtime()
            val age = elapsed - start
            val remaining = lowered.value?.remaining(ring, elapsed) ?: 0L
            val level = alarm.taskGain(age, remaining)
            val fallback = backup
            if (fallback == null) play(alarm, level) else {
                music?.gain(level)
                fallback.gain(level)
            }
            val interval = if (age < alarm.delaySound + alarm.fadeMillis) 200L else 1000L
            val next = if (remaining > 0) minOf(interval, remaining) else interval
            delay(minOf(next, alarm.ringDuration - age))
        }
    }

    private fun resolve(intent: Intent) {
        val snooze = intent.action == SNOOZE
        val minutes = intent.getIntExtra("minutes", 0).takeIf { it in 1..60 }
        val occurrence = intent.getStringExtra("occurrence") ?: return
        val response = clock.resolve(occurrence, intent.getLongExtra("deadline", 0), snooze, minutes) ?: return
        record(response.ring, if (snooze) EventType.SNOOZE else EventType.DISMISS, response.snoozeMinutes)
    }

    private fun record(ring: Ring, type: EventType, minutes: Int? = null) {
        if (ring.due.alarm.kind == AlarmKind.TEST || !unlocked()) return
        // A stopped tracking service must never interrupt ringing or dismissal.
        runCatching { TrackingService.record(this, type, ring.wakeMark(type, minutes), ring.due.alarm.options.stopOnDismiss) }
    }

    private fun silence() {
        lowered.value = null
        runCatching { flip?.close() }
        flip = null
        task?.cancel()
        backup?.close()
        backup = null
        music?.close()
        music = null
        runCatching { vibrator().cancel() }
        if (lock?.isHeld == true) lock?.release()
        lock = null
        ringing = null
    }

    override fun onDestroy() { silence(); scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
