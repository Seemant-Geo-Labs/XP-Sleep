package com.seemantgeolabs.xpsleep.platform

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.text.format.DateFormat
import android.widget.RemoteViews
import com.seemantgeolabs.xpsleep.R
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.core.local
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import com.seemantgeolabs.xpsleep.ui.stamp
import java.time.LocalDate
import kotlin.concurrent.thread

/** The launcher receives only schedule and tracking state, never journal or sensor data. */
class SleepWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (!context.unlocked()) return
        val result = goAsync()
        thread(name = "XP widget") {
            try {
                val snapshot = runCatching { SleepStore.get(context).trackingState() }.getOrNull()
                manager.updateAppWidget(ids, views(context, snapshot))
            } finally { result.finish() }
        }
    }

    companion object {
        const val START_ALIAS = "com.seemantgeolabs.xpsleep.WidgetTracking"

        fun refresh(context: Context) {
            if (!context.unlocked()) return
            runCatching {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, SleepWidget::class.java))
                if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
            }
        }

        fun views(context: Context): RemoteViews =
            views(context, SleepStore.get(context).state.value.takeIf { it.ready })

        private fun views(context: Context, library: Library?): RemoteViews {
            val clock = AlarmClock.get(context)
            val state = clock.book
            val hide = state.privacyScreen || library?.prefs?.privacyScreen != false
            val use24 = state.use24h ?: DateFormat.is24HourFormat(context)
            val planned = state.planned
            val text = when {
                hide -> context.getString(R.string.app_name)
                planned == null -> context.getString(R.string.widget_set_alarm)
                !clock.exact || state.armed == null -> context.getString(R.string.widget_denied)
                else -> {
                    val date = planned.at.local()
                    val day = if (date.toLocalDate() >= LocalDate.now().plusDays(7)) "MMM d" else "EEE"
                    date.format(stamp(if (use24) "$day HH:mm" else "$day h:mm a"))
                }
            }
            val button = if (hide) TrackingShortcut.OPEN
            else trackingShortcut(requireNotNull(library), TrackingService.live.value)
            val action = if (button.starts) PendingIntent.getActivity(context, 612, button.intent(context), PI_FLAGS)
            else context.openApp()
            return RemoteViews(context.packageName, R.layout.sleep_widget).apply {
                setTextViewText(R.id.widget_when, text)
                setTextViewText(R.id.widget_tracking, context.getString(button.label))
                setOnClickPendingIntent(R.id.widget_alarm, context.openApp(if (!hide && planned == null) "add_alarm" else "alarms"))
                setOnClickPendingIntent(R.id.widget_tracking, action)
            }
        }
    }
}
