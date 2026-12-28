package com.seemantgeolabs.xpsleep.platform

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.widget.RemoteViews
import com.seemantgeolabs.xpsleep.R
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.core.local
import com.seemantgeolabs.xpsleep.core.now
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.ui.stamp

/** The next scheduled bedtime and two shortcuts that always open a review. */
class BedtimeWidget : HomeWidget() {
    override fun onDisabled(context: Context) = rollover(context, null)

    override fun render(context: Context, library: Library?): RemoteViews {
        val bedtime = nextBedtime(context, library, now())
        // Keep a dated time even if Android defers a non-waking update while the phone sleeps.
        runCatching { rollover(context, bedtime) }
        val use24 = library?.prefs?.use24h ?: DateFormat.is24HourFormat(context)
        return views(context, bedtime, use24)
    }

    private fun rollover(context: Context, at: Long?) {
        val alarm = context.getSystemService(AlarmManager::class.java)
        val action = PendingIntent.getBroadcast(context, 0, Intent(context, javaClass).setAction(HomeWidget.REFRESH), PI_FLAGS)
        if (at == null) alarm.cancel(action) else alarm.set(AlarmManager.RTC, at, action)
    }

    companion object {
        internal fun nextBedtime(context: Context, library: Library?, at: Long): Long? {
            val prefs = library?.prefs ?: return null
            if (prefs.privacyScreen || AlarmClock.get(context).book.privacyScreen) return null
            return prefs.schedule.next(at, prefs.bedtime)
        }

        internal fun views(context: Context, at: Long?, use24: Boolean): RemoteViews {
            val date = at?.local()
            val title = date?.let { context.getString(R.string.widget_bedtime, it.format(stamp("EEE, MMM d"))) }
                ?: context.getString(R.string.app_name)
            val time = date?.format(stamp(if (use24) "HH:mm" else "h:mm a")) ?: context.getString(R.string.tile_open)
            return RemoteViews(context.packageName, R.layout.bedtime_widget).apply {
                setTextViewText(R.id.widget_label, title)
                setTextViewText(R.id.widget_when, time)
                setOnClickPendingIntent(R.id.widget_bedtime, context.openApp(if (date == null) "sleep" else "bedtime"))
                setOnClickPendingIntent(R.id.widget_goal, context.openApp("goal_alarm"))
                setOnClickPendingIntent(R.id.widget_nap, context.openApp("nap"))
            }
        }
    }
}
