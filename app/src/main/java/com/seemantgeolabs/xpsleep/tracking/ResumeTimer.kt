package com.seemantgeolabs.xpsleep.tracking

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.core.Running
import com.seemantgeolabs.xpsleep.core.pauseCheckElapsed
import com.seemantgeolabs.xpsleep.platform.PI_FLAGS
import java.io.Closeable

/** A timed pause releases the tracking wake lock. This check never changes Android's next wake-up alarm. */
internal class ResumeTimer(private val context: Context) : Closeable {
    companion object {
        const val CHECK = "xp.pause_end"
    }

    private val system = context.getSystemService(AlarmManager::class.java)
    private var pending: PendingIntent? = null

    @Synchronized fun set(run: Running) {
        close()
        val at = run.pauseCheckElapsed ?: return
        val intent = Intent(context, TrackingService::class.java).setAction(CHECK)
            .addCategory("${run.id}:${run.pauseRevision}")
            .putExtra("id", run.id).putExtra("revision", run.pauseRevision)
        val check = PendingIntent.getService(context, CHECK.hashCode(), intent, PI_FLAGS)
        val kind = AlarmManager.ELAPSED_REALTIME_WAKEUP
        pending = check
        try {
            if (AlarmClock.get(context).exact) system.setExactAndAllowWhileIdle(kind, at, check)
            else system.setAndAllowWhileIdle(kind, at, check)
        } catch (_: RuntimeException) {
            // A running service also checks the deadline on its next tick or battery update.
            close()
        }
    }

    @Synchronized override fun close() {
        pending?.let { runCatching { system.cancel(it) } }
        pending = null
    }
}
