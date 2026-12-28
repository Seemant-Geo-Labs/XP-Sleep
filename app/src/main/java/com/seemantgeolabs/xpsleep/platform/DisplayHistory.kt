package com.seemantgeolabs.xpsleep.platform

import android.app.AppOpsManager
import android.app.usage.UsageEvents.Event
import android.app.usage.UsageEventsQuery
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import com.seemantgeolabs.xpsleep.core.DAY
import com.seemantgeolabs.xpsleep.core.DisplayChange
import com.seemantgeolabs.xpsleep.core.DisplayEvent
import com.seemantgeolabs.xpsleep.core.Night
import com.seemantgeolabs.xpsleep.core.ScreenGap
import com.seemantgeolabs.xpsleep.core.ScreenGaps
import com.seemantgeolabs.xpsleep.core.now

@RequiresApi(29)
fun Context.canReadScreenTimes(): Boolean = runCatching {
    getSystemService(AppOpsManager::class.java).checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName,
    ) == AppOpsManager.MODE_ALLOWED
}.getOrDefault(false)

/** Query only when requested in the manual editor. Read event types and timestamps, never app names. */
@RequiresApi(29)
fun Context.screenGaps(days: Int, history: List<Night>): List<ScreenGap> {
    require(days in 1..7 && canReadScreenTimes())
    val end = now()
    val start = end - days * DAY
    val manager = getSystemService(UsageStatsManager::class.java)
    val events = checkNotNull(if (Build.VERSION.SDK_INT >= 35) {
        manager.queryEvents(UsageEventsQuery.Builder(start, end).setEventTypes(
            Event.SCREEN_INTERACTIVE, Event.SCREEN_NON_INTERACTIVE, Event.DEVICE_SHUTDOWN, Event.DEVICE_STARTUP,
        ).build())
    } else manager.queryEvents(start, end))
    val gaps = ScreenGaps(start, end)
    val event = Event()
    while (events.getNextEvent(event)) {
        val change = when (event.eventType) {
            Event.SCREEN_INTERACTIVE -> DisplayChange.ON
            Event.SCREEN_NON_INTERACTIVE -> DisplayChange.OFF
            Event.DEVICE_SHUTDOWN, Event.DEVICE_STARTUP -> DisplayChange.RESTART
            else -> continue
        }
        gaps.add(DisplayEvent(event.timeStamp, change))
    }
    return gaps.suggestions(history)
}
