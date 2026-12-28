package com.seemantgeolabs.xpsleep

import android.app.AlarmManager
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmReceiver
import com.seemantgeolabs.xpsleep.audio.SoundService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoutineDeliveryFlowTest : TrackingFixture() {
    private val at = now() / MINUTE * MINUTE - MINUTE
    private val routine = Preferences(bedtime = at.local().toLocalTime().minutes(), remindMin = 0)
    private val wake = Alarm(kind = AlarmKind.GOAL, fixed = at + 7 * HOUR, smartMin = 0)
    private val windDown = WindDown(volume = 6, fadeOnRest = true, minimumMin = 10)
    private var prepared = false

    private fun schedule(settings: Preferences) {
        require(SoundService.current.value == null)
        prepared = true
        clock.setBedtime(store.configure { settings })
        clock.schedule(wake)
        clearNotice()
    }

    private fun send(action: String, target: Context = context) {
        val intent = Intent(target, AlarmReceiver::class.java).setAction(action).putExtra("at", at)
        ui.runOnUiThread { AlarmReceiver().onReceive(target, intent) }
    }

    private fun prompt(message: String = "Open XP-Sleep to start tracking.") {
        val notice = runBlocking { context.awaitNotice(BED_ID) }
        assertEquals("Time to wind down", notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(message, notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(context.openApp(), notice.contentIntent)
        assertTrue(notice.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertNull(TrackingService.live.value.running)
        assertNull(store.checkpoint())
        assertNull(SoundService.current.value)
        assertEquals(previous, store.open().history.map { it.id }.toSet())
        assertEquals(Due(wake, requireNotNull(wake.fixed)), clock.book.armed)
        assertEquals(wake.fixed, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
    }

    private fun clearNotice() {
        context.notifications().cancel(BED_ID)
        runBlocking { context.awaitRemoval(BED_ID) }
    }

    @After fun cleanupPlayback() {
        if (!prepared) return
        SoundService.stop()
        ui.waitUntil(10_000) { SoundService.current.value == null }
        clearNotice()
    }

    @Test fun aReminderOpensSleepAndCancellingTonightPreventsAnotherPrompt() {
        schedule(routine)
        send(AlarmClock.REMIND)
        prompt()
        clearNotice()
        val day = at.local().toLocalDate().toEpochDay()
        clock.setBedtime(store.configure { it.copy(schedule = BedSchedule(skipDay = day)) })
        send(AlarmClock.REMIND)
        assertTrue(context.notifications().activeNotifications.none { it.id == BED_ID })
        assertNotNull(clock.book.armed)
    }

    @Test fun aRefusedAutomaticStartOffersManualTrackingAndKeepsTheGoalAlarm() {
        schedule(routine.copy(autoTrack = true, chargeOnly = false))
        var attempts = 0
        val denied = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName {
                assertEquals(TrackingService::class.java.name, service.component?.className)
                attempts++
                throw SecurityException("Foreground start unavailable")
            }
        }
        send(AlarmClock.REMIND, denied)
        assertEquals(0, attempts)
        assertTrue(context.notifications().activeNotifications.none { it.id == BED_ID })
        send(AlarmClock.AUTO, denied)
        assertEquals(1, attempts)
        prompt()
    }

    @Test fun aChargingOnlyScheduleExplainsWhyItSkippedAnUnpluggedStart() {
        require(shell("getprop ro.kernel.qemu").trim() == "1")
        val before = shell("dumpsys battery")
        require("AC powered: true" in before && "Updates stopped" !in before)
        fun charging() = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.battery()?.charging
        require(charging() == true)
        schedule(routine.copy(autoTrack = true, chargeOnly = true, autoSound = true, windDown = windDown))
        try {
            shell("dumpsys battery unplug")
            ui.waitUntil(8000) { charging() == false }
            send(AlarmClock.AUTO)
            prompt("Auto-start skipped because the phone isn’t charging.")
            assertTrue(clock.book.autoTrack)
        } finally {
            shell("dumpsys battery reset")
            ui.waitUntil(8000) { charging() == true }
            val restored = shell("dumpsys battery")
            assertTrue("Updates stopped" !in restored && "AC powered: true" in restored)
        }
    }

    @Test fun startingManuallyClearsTheReminderAndRunsTheSelectedMixOnlyUntilTrackingEnds() {
        schedule(routine.copy(autoSound = true, windDown = windDown))
        send(AlarmClock.REMIND)
        prompt()
        tap("Start sleep tracking")
        waitFor("Pause")
        ui.waitUntil(10_000) { SoundService.current.value != null }
        val timer = requireNotNull(SoundService.current.value)
        assertEquals(windDown.level, timer.level)
        assertEquals(windDown.minimumMin, timer.minimumMin)
        assertTrue(timer.fadeOnRest)
        assertNull(timer.playlist)
        runBlocking { context.awaitRemoval(BED_ID) }
        TrackingService.command(context, TrackingService.DISCARD)
        waitFor("Start sleep tracking")
        ui.waitUntil(10_000) { SoundService.current.value == null }
        assertNull(store.checkpoint())
        assertEquals(wake, clock.book.armed?.alarm)
    }
}
