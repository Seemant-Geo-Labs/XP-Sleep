package com.seemantgeolabs.xpsleep.platform

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.data.SleepStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Serialize launcher updates. A cold process only reads preferences and the active session. */
abstract class HomeWidget : AppWidgetProvider() {
    protected abstract fun render(context: Context, library: Library?): RemoteViews

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != REFRESH) return super.onReceive(context, intent)
        val manager = AppWidgetManager.getInstance(context)
        onUpdate(context, manager, manager.getAppWidgetIds(ComponentName(context, javaClass)))
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (!context.unlocked() || ids.isEmpty()) return
        val result = goAsync()
        CoroutineScope(worker).launch {
            try {
                val snapshot = runCatching { SleepStore.get(context).trackingState() }.getOrNull()
                runCatching { manager.updateAppWidget(ids, render(context, snapshot)) }
            } finally {
                result.finish()
            }
        }
    }

    companion object {
        internal const val REFRESH = "xp.widget_refresh"
        private val worker = Dispatchers.IO.limitedParallelism(1)

        /** Never read the journal while the alarm scheduler holds its lock. */
        fun refresh(context: Context) = runCatching {
            if (!context.unlocked()) return@runCatching
            val manager = AppWidgetManager.getInstance(context) ?: return@runCatching
            for (widget in listOf(SleepWidget::class.java, BedtimeWidget::class.java)) {
                val provider = ComponentName(context, widget)
                if (manager.getAppWidgetIds(provider).isNotEmpty()) context.sendBroadcast(Intent(REFRESH).setComponent(provider))
            }
        }.getOrNull()
    }
}

internal fun Context.pinWidget(provider: Class<out HomeWidget>, feedback: (String) -> Unit) {
    val sent = try {
        val manager = AppWidgetManager.getInstance(this)
        manager?.isRequestPinAppWidgetSupported == true && manager.requestPinAppWidget(ComponentName(this, provider), null, null)
    } catch (_: RuntimeException) {
        false
    }
    if (!sent) feedback("Touch and hold the home screen, choose Widgets and find XP-Sleep.")
}
