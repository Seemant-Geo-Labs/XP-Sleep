package com.seemantgeolabs.xpsleep

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmReceiver
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.alarms.ClockState
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.RING_ID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlarmRestartTest {
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val system get() = context.getSystemService(AlarmManager::class.java)
    private val clock get() = AlarmClock.get(context)
    private val later = Alarm(kind = AlarmKind.NAP, fixed = now() + 10 * MINUTE, smartMin = 0, tone = Tone.SILENT)
    private val first = later.copy(id = newId(), snoozeMin = 3)
    private val second = later.copy(id = newId(), snoozeMin = 7)
    private var started = false

    @Before fun setUp() {
        require(clock.book.alarms.isEmpty() && clock.book.ringing.isEmpty() && clock.exact && !clock.book.autoTrack)
        if (Build.VERSION.SDK_INT >= 33) {
            instrument.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        started = true
        clock.schedule(later)
    }

    @After fun clean() = runBlocking {
        if (!started) return@runBlocking
        clock.book.ringing.forEach { AlarmService.respond(context, it, false) }
        withTimeout(10_000) {
            clock.state.first { it.ringing.isEmpty() }
            AlarmService.active.first { it == null }
        }
        for (alarm in listOf(first, second, later)) clock.remove(alarm.id)
        assertNull(system.nextAlarmClock)
    }

    /** Reboot clears AlarmManager registrations, leaving only the device-protected schedule. */
    private fun loseRegistration() {
        val action = AlarmClock.FIRE
        val request = Intent(context, AlarmReceiver::class.java).setAction(action)
        val flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        val operation = PendingIntent.getBroadcast(context, action.hashCode(), request, flags)
        system.cancel(requireNotNull(operation))
        assertNull(system.nextAlarmClock)
        assertEquals(clock.book, AlarmClock(context).book)
    }

    private fun receive(action: String): ClockState {
        lateinit var result: ClockState
        instrument.runOnMainSync {
            AlarmReceiver().onReceive(context, Intent(action))
            result = clock.book
        }
        return result
    }

    private suspend fun missed(vararg alarms: Alarm): List<Alarm> {
        val deadline = now() + 3000
        val pending = alarms.map { it.copy(fixed = deadline) }
        pending.forEach { clock.schedule(it) }
        assertEquals(deadline, system.nextAlarmClock?.triggerTime)
        loseRegistration()
        delay(deadline - now() + 1)
        assertTrue(now() >= deadline)
        assertTrue(clock.book.ringing.isEmpty())
        return pending
    }

    /** Boot receivers rearm the overdue deadline. Android delivers it in a separate wake broadcast. */
    private suspend fun restoredAfter(action: String, expected: List<Alarm>): ClockState {
        val firstDue = expected.first()
        val deadline = requireNotNull(firstDue.fixed)
        val pending = receive(action)
        assertTrue(pending.ringing.isEmpty())
        assertEquals(Due(firstDue, deadline), pending.armed)
        val restored = withTimeout(10_000) { clock.state.first { it.ringing.isNotEmpty() } }
        assertEquals(expected.map { Due(it, deadline) }, restored.ringing.map { it.due })
        assertEquals(listOf(later), restored.alarms)
        assertEquals(Due(later, requireNotNull(later.fixed)), restored.armed)
        playing(restored.ringing.first())
        return restored
    }

    private suspend fun playing(ring: Ring) {
        withTimeout(10_000) { AlarmService.active.first { it == ring } }
        val notice = context.awaitNotice(RING_ID, ring.started)
        val minutes = ring.due.alarm.snoozeMin
        assertTrue(notice.actions.any { it.title == "Snooze $minutes min" })
        assertFalse(ring.smart)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
        assertEquals(clock.book, AlarmClock(context).book)
    }

    @Test fun lockedBootRearmsBothOverdueAlarmsAndUnlockCannotRepeatThem() = runBlocking {
        val restored = restoredAfter(Intent.ACTION_LOCKED_BOOT_COMPLETED, missed(first, second))
        val ring = restored.ringing.first()
        assertEquals(restored.ringing, receive(Intent.ACTION_BOOT_COMPLETED).ringing)
        assertFalse(clock.fire(first.id, ring.due.at, smart = false))
        AlarmService.respond(context, ring, false)
        val next = withTimeout(10_000) { clock.state.first { it.ringing.size == 1 } }.ringing.single()
        assertEquals(restored.ringing.last().occurrence, next.occurrence)
        playing(next)
    }

    @Test fun unlockedBootCatchesUpWhenNoLockedBootBroadcastHasArrived() = runBlocking {
        val restored = restoredAfter(Intent.ACTION_BOOT_COMPLETED, missed(first))
        assertEquals(restored.ringing, receive(Intent.ACTION_BOOT_COMPLETED).ringing)
    }

    @Test fun updatingAcrossADeadlineDeliversExactlyOneOccurrence() = runBlocking {
        val restored = restoredAfter(Intent.ACTION_MY_PACKAGE_REPLACED, missed(second))
        assertEquals(restored.ringing, receive(Intent.ACTION_MY_PACKAGE_REPLACED).ringing)
    }

    @Test fun restoringAFutureAlarmRegistersTheOriginalDeadlineAndLeavesThePhoneQuiet() {
        for (action in listOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_MY_PACKAGE_REPLACED)) {
            loseRegistration()
            val state = receive(action)
            assertEquals(Due(later, requireNotNull(later.fixed)), state.armed)
            assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
            assertTrue(state.ringing.isEmpty())
            assertNull(AlarmService.active.value)
        }
    }
}
