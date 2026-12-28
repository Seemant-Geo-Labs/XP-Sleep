package com.seemantgeolabs.xpsleep

import android.app.Notification
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmReceiver
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.TRACK_ID
import com.seemantgeolabs.xpsleep.platform.notifications
import com.seemantgeolabs.xpsleep.sensors.Signals
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BedtimeFlowTest : TrackingFixture() {
    private val live get() = TrackingService.live.value
    private val scheduled = now() / MINUTE * MINUTE
    private val delayed = Preferences(autoTrack = true, chargeOnly = false, screenOffMin = 1,
        bedtime = scheduled.local().toLocalTime().minutes())

    private fun plan(chosen: Preferences = delayed): BedtimeWindow {
        clock.setBedtime(store.configure { chosen })
        context.sendBroadcast(Intent(context, AlarmReceiver::class.java).setAction(AlarmClock.AUTO).putExtra("at", scheduled))
        waitFor("Skip tonight")
        assertNull(store.checkpoint())
        assertNull(live.running)
        assertEquals(Signals(), live.signals)
        return requireNotNull(live.waiting)
    }

    private fun notice(): Notification? =
        context.notifications().activeNotifications.firstOrNull { it.id == TRACK_ID }?.notification

    @Test fun screenDelayCanBeSelectedAndCanceledWithoutTouchingTheJournalOrAlarm() {
        ui.onNodeWithContentDescription("Settings").performClick()
        tap("Sleep schedule")
        ui.onNodeWithText("Wait for screen off").assertDoesNotExist()
        tap("Start at bedtime")
        ui.onNodeWithText("Enable").performClick()
        waitFor("Wait for screen off")
        tap("1 min")
        tap("Only while charging")
        ui.waitUntil(5000) { store.state.value.prefs == delayed.copy(bedtime = Preferences().bedtime) }
        back()
        back()
        val wake = Alarm(days = 127, minute = (now() + HOUR).local().toLocalTime().minutes())
        clock.schedule(wake)
        val due = requireNotNull(clock.book.planned)
        val window = plan()
        assertNull(window.offSince)
        assertEquals("Waiting for screen off", widgetLabel())
        ui.activityRule.scenario.recreate()
        waitFor("Skip tonight")
        assertEquals(window, live.waiting)
        tap("Skip tonight")
        ui.waitUntil(5000) { live.waiting == null && notice() == null }
        assertEquals("Start sleep tracking", widgetLabel())
        assertNull(store.checkpoint())
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
        assertEquals(due, clock.book.planned)
        assertTrue(clock.book.autoTrack)
    }

    @Test fun changingTheStartRuleCancelsAPendingWaitAndAStaleSkipCannotStopTracking() {
        val first = plan()
        store.configure { it.copy(autoTrack = false) }
        ui.waitUntil(5000) { live.waiting == null && notice() == null }
        assertNull(store.checkpoint())
        val second = plan(delayed.copy(timerOnly = true))
        assertNotEquals(first.id, second.id)
        ui.waitUntil(5000) { notice()?.actions?.any { it.title == "Skip tonight" } == true }
        val cancel = requireNotNull(notice()).actions.single().actionIntent
        TrackingService.skipWait(context, first.id)
        tap("Start sleep timer")
        waitFor("Pause")
        val run = requireNotNull(live.running)
        assertFalse(run.auto)
        assertEquals("View sleep timer", widgetLabel())
        assertNull(live.waiting)
        cancel.send()
        tap("Pause")
        waitFor("Resume")
        assertEquals("Sleep timer paused", widgetLabel())
        assertEquals(run.id, live.running?.id)
        assertEquals(run.id, store.checkpoint()?.run?.id)
    }

    @Test fun notificationCancelsOnlyTonightsWaitAndSmartWindowCanStartEarlier() {
        plan()
        ui.waitUntil(5000) { notice()?.actions?.any { it.title == "Skip tonight" } == true }
        requireNotNull(notice()).actions.single().actionIntent.send()
        ui.waitUntil(5000) { live.waiting == null && notice() == null }
        assertNull(store.checkpoint())
        assertEquals(delayed, store.state.value.prefs)
        plan(delayed.copy(delayMin = 20, noise = true, sonar = true))
        val alarm = Alarm(days = 127, minute = (scheduled + 65 * MINUTE).local().toLocalTime().minutes(),
            smartMin = 20, options = WakeOptions(smartStart = true))
        clock.schedule(alarm)
        context.sendBroadcast(Intent(context, AlarmReceiver::class.java).setAction(AlarmClock.WINDOW)
            .putExtra("id", alarm.id).putExtra("at", scheduled))
        waitFor("Pause")
        val run = requireNotNull(live.running)
        assertTrue(run.auto)
        assertEquals(run.start, run.delayUntil)
        assertFalse(run.prefs.usesMic)
        assertNull(live.waiting)
        assertEquals(Due(alarm, scheduled + 65 * MINUTE), clock.book.planned)
    }

    @Test fun aChangeInTheAlarmScheduleAloneEndsTheScreenOffWait() {
        val pending = plan()
        clock.setBedtime(delayed.copy(autoTrack = false))
        ui.waitUntil(5000) { live.waiting == null && notice() == null }
        assertEquals(delayed, store.state.value.prefs)
        assertNull(store.checkpoint())
        assertNull(live.running)
        assertFalse(shell("dumpsys alarm").contains(pending.id))
    }

    private fun wake() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
    }

    private fun trackingLockHeld(): Boolean {
        val info = shell("dumpsys power")
        require("Wake Locks:" in info && "Suspend Blockers:" in info)
        val active = info.substringAfter("Wake Locks:").substringBefore("Suspend Blockers:")
        return "XP-Sleep:tracking" in active
    }

    @Test fun unpluggingCancelsChargingOnlyWaitWithoutStartingATracker() {
        require(shell("getprop ro.kernel.qemu").trim() == "1") { "Run on a disposable emulator." }
        require(shell("dumpsys battery").contains("AC powered: true"))
        val chosen = delayed.copy(chargeOnly = true)
        val pending = plan(chosen)
        try {
            shell("dumpsys battery unplug")
            ui.waitUntil(8000) { live.waiting == null && notice() == null }
            assertNull(live.running)
            assertNull(store.checkpoint())
            assertEquals(chosen, store.state.value.prefs)
            assertFalse(shell("dumpsys alarm").contains(pending.id))
            assertTrue(clock.book.autoTrack)
        } finally { shell("dumpsys battery reset") }
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun wakingAlarmEndsTheWaitEvenWhenItRingsBeforeTheDeadline() {
        plan()
        val due = now() + 5 * MINUTE
        val wake = Alarm(kind = AlarmKind.NAP, fixed = due, tone = Tone.SILENT, smartMin = 10)
        clock.schedule(wake)
        try {
            assertTrue(clock.fire(wake.id, due, smart = true))
            ui.waitUntil(8000) { live.waiting == null && notice() == null && AlarmService.active.value?.due?.alarm == wake }
            assertNull(live.running)
            assertNull(store.checkpoint())
            assertEquals(wake.id, clock.book.ringing.single().due.alarm.id)
        } finally { clock.book.ringing.firstOrNull()?.let { AlarmService.respond(context, it, false) } }
        ui.waitUntil(8000) { clock.book.ringing.isEmpty() && AlarmService.active.value == null }
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun actualScreenOffStartsOnceAfterAnUninterruptedMinuteWithNoUsageAccessNeeded() {
        require(shell("getprop ro.kernel.qemu").trim() == "1") { "Run on a disposable emulator." }
        val pending = plan(delayed.copy(noise = true, clips = true, sonar = true, bleAddress = "10:20:30:40:50:60"))
        val power = context.getSystemService(PowerManager::class.java)
        try {
            shell("input keyevent KEYCODE_SLEEP")
            ui.waitUntil(5000) { live.waiting?.offSince != null }
            val first = requireNotNull(live.waiting?.offSince)
            assertFalse(power.isInteractive)
            assertFalse(trackingLockHeld())
            assertNull(store.checkpoint())
            wake()
            ui.waitUntil(5000) { live.waiting == pending }
            shell("input keyevent KEYCODE_SLEEP")
            ui.waitUntil(5000) { live.waiting?.offSince != null }
            val off = requireNotNull(live.waiting?.offSince)
            assertTrue(off > first)
            assertNull(store.checkpoint())
            ui.waitUntil(90_000) { live.running != null }
            val run = requireNotNull(live.running)
            assertTrue(SystemClock.elapsedRealtime() >= off + MINUTE)
            assertTrue(run.start >= requireNotNull(run.clock).at(off + MINUTE) - 1000)
            assertTrue(run.auto && run.prefs.motion)
            assertFalse(run.prefs.usesMic || run.prefs.usesBluetooth || run.prefs.clips)
            assertTrue(trackingLockHeld())
            assertNull(live.waiting)
            assertEquals(1, store.checkpoint()?.events?.count { it.type == EventType.START })
        } finally { wake() }
        waitFor("Pause")
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }
}
