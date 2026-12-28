package com.seemantgeolabs.xpsleep.platform

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import com.seemantgeolabs.xpsleep.MainActivity
import com.seemantgeolabs.xpsleep.R
import com.seemantgeolabs.xpsleep.data.Library
import com.seemantgeolabs.xpsleep.tracking.Live

internal enum class TimerReview { NAP, GOAL }

internal enum class TrackingShortcut(@param:StringRes val label: Int, val starts: Boolean = false, val active: Boolean = false) {
    OPEN(R.string.tile_open),
    TRACK(R.string.widget_track, starts = true),
    TIMER(R.string.widget_timer, starts = true),
    STARTING(R.string.widget_starting, active = true),
    WAITING(R.string.widget_waiting),
    RECOVER(R.string.widget_recover),
    VIEW(R.string.widget_active, active = true),
    PAUSED(R.string.widget_paused, active = true),
    VIEW_TIMER(R.string.widget_timer_active, active = true),
    TIMER_PAUSED(R.string.widget_timer_paused, active = true);

    /** A shortcut always brings the app to the foreground for permission and session checks. */
    fun intent(context: Context): Intent {
        // Android ignores extras when matching pending intents. A timer must keep its own identity.
        val launch = if (starts) Intent().setClassName(context, SleepWidget.START_ALIAS)
            .addCategory("com.seemantgeolabs.xpsleep.$name").putExtra("timerOnly", this == TIMER)
        else Intent(context, MainActivity::class.java).putExtra("page", "sleep")
        return launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

internal fun trackingShortcut(library: Library, live: Live): TrackingShortcut {
    val run = live.running
    return when {
        library.prefs.privacyScreen -> TrackingShortcut.OPEN
        live.starting -> TrackingShortcut.STARTING
        live.waiting != null -> TrackingShortcut.WAITING
        run?.prefs?.timerOnly == true -> if (run.paused) TrackingShortcut.TIMER_PAUSED else TrackingShortcut.VIEW_TIMER
        run?.paused == true -> TrackingShortcut.PAUSED
        run != null -> TrackingShortcut.VIEW
        library.active != null -> TrackingShortcut.RECOVER
        library.prefs.timerOnly -> TrackingShortcut.TIMER
        else -> TrackingShortcut.TRACK
    }
}
