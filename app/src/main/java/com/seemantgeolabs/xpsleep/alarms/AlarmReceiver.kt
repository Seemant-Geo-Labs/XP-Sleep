package com.seemantgeolabs.xpsleep.alarms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.seemantgeolabs.xpsleep.core.now
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.channels()
        val clock = AlarmClock.get(context)
        when (intent.action) {
            AlarmClock.FIRE -> clock.fire(intent.getStringExtra("id").orEmpty(), intent.getLongExtra("at", 0), smart = false)
            AlarmClock.RESTORE, AlarmClock.GUARD ->
                intent.getStringExtra(AlarmClock.RETRY)?.let { clock.resumeRinging(it) }
            AlarmClock.CONFIRM -> clock.confirm(intent.getStringExtra("id").orEmpty(), intent.getLongExtra("at", 0))
            AlarmClock.CHECK_READY -> clock.refreshChecks()
            AlarmClock.WINDOW, AlarmClock.ROUTINE -> early(context, clock, intent)
            AlarmClock.REMIND, AlarmClock.AUTO -> bedtime(context, clock, intent)
            Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_BOOT_COMPLETED -> restore(context, clock)
            else -> clock.reschedule(intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED)
        }
    }

    /** Older schedules omit charging and screen-off rules. Reconcile them only after unlock. */
    private fun restore(context: Context, clock: AlarmClock) {
        clock.reschedule()
        if (!clock.book.autoTrack || !context.unlocked()) return
        val app = context.applicationContext
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SleepStore.get(app).syncBedtime()
            } catch (_: RuntimeException) {
                Log.w("XP-Sleep", "Could not refresh the automatic tracking schedule.")
            } finally {
                result.finish()
            }
        }
    }

    private fun bedtime(context: Context, clock: AlarmClock, intent: Intent) {
        clock.reminders()
        val live = TrackingService.live.value
        if (!context.unlocked() || live.running != null || live.waiting != null || live.starting) return
        val automatic = intent.action == AlarmClock.AUTO
        val book = clock.book
        val at = intent.getLongExtra("at", 0)
        if (!book.acceptsBedtime(at, now(), automatic)) return
        if (automatic && requestStart(context, ScheduledStart.Bedtime(at, book.startPlan()))) return
        bedtimeNotification(context)
    }

    private fun requestStart(context: Context, request: ScheduledStart) =
        runCatching { TrackingService.start(context, scheduled = request) }.isSuccess

    private fun early(context: Context, clock: AlarmClock, intent: Intent) {
        val id = intent.getStringExtra("id")
        val at = intent.getLongExtra("at", 0)
        val window = intent.action == AlarmClock.WINDOW
        clock.alarmReminders()
        if (!context.unlocked() || TrackingService.live.value.running != null) return
        val book = clock.book
        val alarm = book.alarmForReminder(id, at, now(), window) ?: return
        if (window && requestStart(context, ScheduledStart.Smart(at, alarm))) return
        val name = if (book.privacyScreen || alarm.title.isBlank()) "Your alarm" else alarm.label
        val message = if (window) "Open the app to track your smart wake-up window."
        else "$name is coming up. Get ready for bed."
        bedtimeNotification(context, message)
    }
}

fun bedtimeNotification(context: Context, text: String = "Open XP-Sleep to start tracking.") {
    context.post(BED_ID, context.notice(BED, "Time to wind down", text)
        .setAutoCancel(true).setContentIntent(context.openApp()).build())
}
