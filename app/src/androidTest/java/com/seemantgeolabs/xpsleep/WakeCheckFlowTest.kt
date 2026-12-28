package com.seemantgeolabs.xpsleep

import android.app.Activity
import android.app.AlarmManager
import android.app.Instrumentation
import android.content.IntentFilter
import android.provider.Settings
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WakeCheckFlowTest : TrackingFixture() {
    private val original = Alarm(tone = Tone.SILENT, checkMin = 1, options = WakeOptions(check = WakeCheck(1, 2)))

    @Test fun delayedPromptUsesItsOwnChannelWithoutReplacingTheAndroidAlarm() = runBlocking {
        // Android imposes a five-second minimum on a new allow-while-idle trigger.
        val check = requireNotNull(original.followUp(now() - MINUTE + 7000, false))
        val opensAt = requireNotNull(check.checkOpensAt)
        val deadline = requireNotNull(check.fixed)
        clock.schedule(check)
        clock.confirm(check.id, deadline)
        clock.refreshChecks()
        val system = context.getSystemService(AlarmManager::class.java)
        assertEquals(deadline, system.nextAlarmClock.triggerTime)
        assertFalse(context.notifications().activeNotifications.any { it.id == CHECK_ID })
        val notice = context.awaitNotice(CHECK_ID, deadline, scheduledDelayMs = opensAt - now())
        val published = context.notifications().activeNotifications.single { it.id == CHECK_ID }.postTime
        assertTrue("Check scheduled at $opensAt, published at $published", published in opensAt..opensAt + 5000)
        assertTrue(now() < deadline)
        assertEquals(CHECK_CHANNEL, notice.channelId)
        assertEquals(deadline, system.nextAlarmClock.triggerTime)
        assertEquals(check, clock.book.alarms.single())
        notice.actions.single { it.title == "I’m up" }.actionIntent.send()
        withTimeout(5000) { clock.state.first { it.alarms.isEmpty() } }
        context.awaitRemoval(CHECK_ID)
        clock.refreshChecks()
        assertNull(clock.book.planned)
        assertTrue(clock.book.ringing.isEmpty())
    }

    @Test fun missingACheckAndDismissingTheRingStartsTheNextCycle() = runBlocking {
        val first = requireNotNull(original.followUp(now() - 2 * MINUTE + 6000, false))
        clock.schedule(first)
        val old = context.awaitNotice(CHECK_ID, requireNotNull(first.fixed)).actions.single().actionIntent
        val ring = withTimeout(15_000) { AlarmService.active.first { it != null } }
        assertEquals(first, requireNotNull(ring).due.alarm)
        val at = now()
        AlarmService.respond(context, ring, false)
        withTimeout(10_000) { AlarmService.active.first { it == null } }
        val second = clock.book.alarms.single()
        assertEquals(2, second.checkNumber)
        assertEquals(first.parent, second.parent)
        assertTrue(requireNotNull(second.fixed) in at + 2 * MINUTE..now() + 2 * MINUTE)
        old.send()
        instrument.waitForIdleSync()
        assertEquals(second, clock.book.planned?.alarm)
        assertNull(second.followUp(requireNotNull(second.fixed), false))
        context.awaitRemoval(CHECK_ID)
    }

    @Test fun cancellationBeforeThePromptNeedsConfirmationAndNeverCancelsAnotherCheck() {
        val later = requireNotNull(original.followUp(now(), false))
        val ready = requireNotNull(original.copy(options = WakeOptions()).followUp(now(), false))
        clock.schedule(later)
        clock.schedule(ready)
        ui.onNodeWithText("Alarms").performClick()
        waitFor("I’m up")
        ui.onNodeWithText("Confirm from", substring = true).assertExists()
        tap("Cancel")
        waitFor("Cancel wake-up check?")
        ui.activityRule.scenario.recreate()
        waitFor("Keep check")
        ui.onNodeWithText("Keep check").performClick()
        assertEquals(2, clock.book.alarms.size)
        tap("Cancel")
        ui.onNodeWithText("Cancel check").performClick()
        ui.waitUntil(5000) { clock.book.alarms == listOf(ready) }
        tap("I’m up")
        ui.waitUntil(5000) { clock.book.alarms.isEmpty() }
        assertNull(clock.book.planned)
    }

    @Test fun editorExplainsTheCombinedDelayAndSavesTheLimitAfterRotation() {
        shortcut("add_alarm")
        waitFor("Snooze and wake-up check")
        tap("Snooze and wake-up check")
        ui.onAllNodes(hasText("5 min") and isSelectable()).onLast().performScrollTo().performClick()
        tap("After 10 min")
        tap("3 checks")
        ui.activityRule.scenario.recreate()
        waitFor("If you don’t confirm, the alarm rings 15 min after dismissal.")
        ui.onNodeWithText("3 checks").assertIsSelected()
        ui.onNodeWithText("After 10 min").assertIsSelected()
        val filter = IntentFilter(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        val monitor = instrument.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try {
            tap("Wake-up check notifications")
            ui.waitUntil(5000) { monitor.hits == 1 }
        } finally { instrument.removeMonitor(monitor) }
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.planned != null }
        val saved = clock.book.alarms.single()
        assertEquals(5, saved.checkMin)
        assertEquals(WakeCheck(10, 3), saved.options.check)
        assertEquals(0, saved.checkNumber)
    }
}
