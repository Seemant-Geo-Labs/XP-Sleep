package com.seemantgeolabs.xpsleep

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import com.seemantgeolabs.xpsleep.platform.notifications
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** NotificationManager publishes updates in another process, after the app's main thread is idle. */
internal suspend fun Context.awaitNotice(
    id: Int, timestamp: Long? = null, scheduledDelayMs: Long = 0, matches: (Notification) -> Boolean = { true },
): Notification = withTimeout(scheduledDelayMs + 5000) {
    fun find() = notifications().activeNotifications.singleOrNull { it.id == id }?.notification
    var notice = find()
    while (notice == null || timestamp != null && notice.`when` != timestamp || !matches(notice)) {
        delay(20)
        notice = find()
    }
    notice
}

internal suspend fun Context.awaitRemoval(id: Int) = withTimeout(5000) {
    while (notifications().activeNotifications.any { it.id == id }) delay(20)
}

internal fun Context.awaitAction(id: Int, label: String): PendingIntent = runBlocking {
    val notice = awaitNotice(id) { it.actions?.any { action -> action.title == label } == true }
    notice.actions.single { it.title == label }.actionIntent
}
