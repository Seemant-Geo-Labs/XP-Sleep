package com.seemantgeolabs.xpsleep

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.service.notification.StatusBarNotification
import com.seemantgeolabs.xpsleep.platform.notifications
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** NotificationManager publishes updates in another process, after the app's main thread is idle. */
internal suspend fun Context.awaitNotice(
    id: Int, timestamp: Long? = null, scheduledDelayMs: Long = 0, matches: (Notification) -> Boolean = { true },
): Notification {
    var last = emptyArray<StatusBarNotification>()
    var reads = 0
    fun find(): Notification? {
        last = notifications().activeNotifications
        reads++
        return last.singleOrNull { it.id == id }?.notification
    }
    val limit = scheduledDelayMs + 5000
    return withTimeoutOrNull(limit) {
        var notice = find()
        while (notice == null || timestamp != null && notice.`when` != timestamp || !matches(notice)) {
            delay(20)
            notice = find()
        }
        notice
    } ?: throw AssertionError("Notification $id at $timestamp missing after $limit ms and $reads reads. " +
        "Last active notifications: ${last.map { it.describe() }}")
}

/** Exclude notification titles and content, which can include journal or alarm text. */
private fun StatusBarNotification.describe() =
    "id=$id, posted=$postTime, when=${notification.`when`}, actions=${notification.actions.orEmpty().map { it.title }}"

internal suspend fun Context.awaitRemoval(id: Int) = withTimeout(5000) {
    while (notifications().activeNotifications.any { it.id == id }) delay(20)
}

internal fun Context.awaitAction(id: Int, label: String): PendingIntent = runBlocking {
    val notice = awaitNotice(id) { it.actions?.any { action -> action.title == label } == true }
    notice.actions.single { it.title == label }.actionIntent
}
