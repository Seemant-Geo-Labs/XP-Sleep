package com.seemantgeolabs.xpsleep.tracking

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.ClockState
import com.seemantgeolabs.xpsleep.alarms.ScheduledStart
import com.seemantgeolabs.xpsleep.alarms.allows
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.Closeable

/** A visible, cancellable wait. No sensor, wake lock or journal entry until the actual start. */
internal class BedtimeWatch(
    private val context: Context,
    scope: CoroutineScope,
    planned: BedtimeStart,
    private val onChange: (id: String, screenOn: Boolean, cancel: Boolean) -> Unit,
) : Closeable {
    companion object {
        const val CHECK = "xp.wait.check"
        const val CANCEL = "xp.wait.cancel"
    }

    private val timer = context.getSystemService(AlarmManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val clock = AlarmClock.get(context)
    private val library = SleepStore.get(context).state
    val request = ScheduledStart.ScreenOff(planned)
    var window = BedtimeWindow(SystemClock.elapsedRealtime(), planned.screenOffMin)
        private set
    private val id = window.id
    private fun command(action: String) = PendingIntent.getService(context, action.hashCode(),
        Intent(context, TrackingService::class.java).setAction(action).addCategory(id).putExtra("id", id), PI_FLAGS)
    private val check = command(CHECK)
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            onChange(id, intent.action == Intent.ACTION_SCREEN_ON, false)
        }
    }

    init {
        ContextCompat.registerReceiver(context, screen, IntentFilter(Intent.ACTION_SCREEN_ON).apply {
            addAction(Intent.ACTION_SCREEN_OFF)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private val changes = scope.launch {
        combine(library, clock.state) { data, alarms -> obsolete(data, alarms) }.first { it }
        onChange(id, false, true)
    }

    private fun obsolete(data: Library, alarms: ClockState) =
        data.active != null || !alarms.allows(request, data.prefs, now())

    fun check(screenOn: Boolean, charging: Boolean): BedtimeDecision {
        if (obsolete(library.value, clock.book) || request.plan.chargeOnly && !charging) return BedtimeDecision.SKIP
        val elapsed = SystemClock.elapsedRealtime()
        if (screenOn) window = window.screen(elapsed, true)
        window = window.screen(elapsed, power.isInteractive)
        val decision = window.decide(elapsed)
        if (decision == BedtimeDecision.WAIT) arm()
        return decision
    }

    private fun arm() {
        val kind = AlarmManager.ELAPSED_REALTIME_WAKEUP
        if (clock.exact) timer.setExactAndAllowWhileIdle(kind, window.nextCheck, check)
        else timer.setAndAllowWhileIdle(kind, window.nextCheck, check)
    }

    fun notification() = context.notice(TRACK, "Waiting for screen off",
        "Tracking starts after ${window.minutes} min with the screen off.")
        .setContentIntent(context.openApp()).setOngoing(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .addAction(0, "Skip tonight", command(CANCEL)).build()

    override fun close() {
        changes.cancel()
        context.unregisterReceiver(screen)
        timer.cancel(check)
    }
}
