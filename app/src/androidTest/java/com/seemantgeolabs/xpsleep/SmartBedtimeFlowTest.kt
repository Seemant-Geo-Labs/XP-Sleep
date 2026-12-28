package com.seemantgeolabs.xpsleep

import android.app.Notification
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmReceiver
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.BED_ID
import com.seemantgeolabs.xpsleep.platform.notifications
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmartBedtimeFlowTest : TrackingFixture() {
    @Test fun bedtimeFollowsTheGoalButDoesNotMoveTheAlarmOrStartRecording() {
        clock.setBedtime(store.configure { it.copy(goalMin = 450, delayMin = 10) })
        val alarm = Alarm(days = 127, title = "Coast", minute = (now() + 12 * HOUR).local().toLocalTime().minutes())
        clock.schedule(alarm)
        val wake = requireNotNull(clock.book.armed).at
        shortcut("alarms")
        waitFor("Coast · Every day")
        tap("Coast · Every day")
        tap("Bedtime reminder")
        tap("Separate bedtime reminder")
        waitFor("Follows your nightly goal, currently 7 h 30 min.")
        tap("Custom")
        waitFor("Time in bed")
        tap("Smart bedtime")
        waitFor("Total time in bed")
        ui.onNodeWithText("8 h").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Reminder:", substring = true).performScrollTo().assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        waitFor("Total time in bed")
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.alarms.single().options.bedtimeRule == BedtimeRule.SMART }
        assertEquals(wake, clock.book.armed?.at)
        val changed = clock.book.alarms.single()
        assertEquals(alarm.copy(options = alarm.options.copy(bedtimeRule = BedtimeRule.SMART)), changed)
        fun reminder() = changed.nextReminder(now(), false, inputs = clock.book.bedtimeInputs)?.at
        assertEquals(wake - 495 * MINUTE, reminder())
        shortcut("sleep")
        waitFor("Smart bedtime")
        tap("Smart bedtime")
        waitFor("Total time in bed")
        ui.onNodeWithText("Bedtime reminder").assertIsDisplayed()
        back()
        clock.setBedtime(store.configure { it.copy(goalMin = 420, timerOnly = true) })
        assertEquals(wake - 435 * MINUTE, reminder())
        tap("Smart bedtime")
        waitFor("Timer only skips settling time and the smart wake-up window.")
        tap("Separate bedtime reminder")
        ui.onNodeWithText("Total time in bed").assertDoesNotExist()
        ui.onNodeWithText("Save alarm").performClick()
        ui.waitUntil(5000) { clock.book.alarms.single() == alarm }
        assertEquals(wake, clock.book.armed?.at)
        assertFalse(clock.book.autoTrack)
        assertNull(TrackingService.live.value.running)
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    private fun notice() = context.notifications().activeNotifications.firstOrNull { it.id == BED_ID }

    @Test fun aLateBroadcastUsesTheLatestPlanAndRespectsAlarmPrivacy() {
        val settings = Preferences(privacyScreen = true, delayMin = 10)
        clock.setBedtime(store.configure { settings })
        val time = now() / MINUTE * MINUTE
        val alarm = Alarm(days = 127, title = "Private alarm", minute = (time + 540 * MINUTE).local().toLocalTime().minutes(),
            options = WakeOptions(bedtimeRule = BedtimeRule.SMART, extraRestMin = 15))
        clock.schedule(alarm)
        val intent = Intent(context, AlarmReceiver::class.java).setAction(AlarmClock.ROUTINE)
            .putExtra("id", alarm.id).putExtra("at", time)
        fun send() = ui.runOnIdle { AlarmReceiver().onReceive(context, intent) }
        context.notifications().cancel(BED_ID)
        try {
            clock.setBedtime(store.configure { it.copy(delayMin = 30) })
            send()
            assertNull(notice())
            clock.setBedtime(store.configure { settings })
            send()
            ui.waitUntil(5000) { notice() != null }
            val body = requireNotNull(notice()).notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
            assertTrue(body.contains("Your alarm"))
            assertFalse(body.contains(alarm.title))
            assertNull(TrackingService.live.value.running)
            assertEquals(time + 540 * MINUTE, clock.book.armed?.at)
        } finally { context.notifications().cancel(BED_ID) }
    }
}
