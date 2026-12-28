package com.seemantgeolabs.xpsleep

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmReceiver
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.alarms.ScheduleProblem
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BlockedAlarmTest {
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val clock get() = AlarmClock.get(context)
    private val system get() = context.getSystemService(AlarmManager::class.java)
    private val alarm = Alarm(kind = AlarmKind.NAP, fixed = now() + 5 * MINUTE, tone = Tone.SILENT)
    private val later = alarm.copy(id = newId(), fixed = now() + 15 * MINUTE)
    private val requests = mutableListOf<String?>()
    private val retries = mutableListOf<PendingIntent>()
    private var started = false

    private fun blocked(denied: Boolean, rejectRetry: Boolean = false) = AlarmClock(object : ContextWrapper(context) {
        override fun startForegroundService(service: Intent): ComponentName? {
            assertEquals(AlarmService::class.java.name, service.component?.className)
            requests += service.getStringExtra(AlarmClock.RETRY)
            if (denied) throw SecurityException("Android refused foreground playback")
            return null
        }
    }) { info, operation ->
        retries += operation
        if (rejectRetry) throw SecurityException("Android refused the recovery alarm")
        system.setAlarmClock(info, operation)
    }

    @Before fun setUp() {
        require(clock.book.alarms.isEmpty() && clock.book.ringing.isEmpty() && clock.exact)
        if (Build.VERSION.SDK_INT >= 33) {
            instrument.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        context.channels()
        started = true
    }

    @After fun clean() {
        if (!started) return
        runBlocking {
            clock.book.ringing.forEach { AlarmService.respond(context, it, false) }
            withTimeout(10_000) {
                clock.state.first { it.ringing.isEmpty() }
                AlarmService.active.first { it == null }
            }
        }
        for (id in listOf(alarm.id, later.id)) clock.remove(id)
        context.notifications().cancel(BLOCKED_ID)
        assertNull(system.nextAlarmClock)
    }

    private suspend fun interrupted(): Ring {
        clock.schedule(later)
        clock.schedule(alarm)
        assertTrue(clock.fire(alarm.id, requireNotNull(alarm.fixed), smart = true))
        withTimeout(10_000) { clock.state.first { it.ringing.isNotEmpty() } }
        val active = clock.book.ringing.single()
        assertEquals(alarm, active.due.alarm)
        assertTrue(active.smart)
        withTimeout(10_000) { AlarmService.active.first { it == active } }
        assertTrue(context.stopService(Intent(context, AlarmService::class.java)))
        withTimeout(10_000) { AlarmService.active.first { it == null } }
        context.awaitRemoval(RING_ID)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
        return active
    }

    @Test fun refusingAnEarlyLaunchLeavesTheExactDeadlineAndLaterAlarmsInPlace() {
        clock.schedule(later)
        clock.schedule(alarm)
        val before = clock.book
        for (denied in listOf(true, false)) {
            val blocked = blocked(denied)
            assertFalse(blocked.fire(alarm.id, requireNotNull(alarm.fixed), smart = true))
            assertEquals(before, blocked.book)
            assertEquals(before, AlarmClock(context).book)
            assertEquals(alarm.fixed, system.nextAlarmClock?.triggerTime)
            assertTrue(context.notifications().activeNotifications.none { it.id == BLOCKED_ID })
            assertNull(AlarmService.active.value)
        }
        assertEquals(2, requests.size)
        assertTrue(retries.isEmpty())
    }

    @Test fun aDismissalCannotStopAnEarlyStartAlreadyQueuedBehindIt() = runBlocking {
        clock.test(Alarm(tone = Tone.SILENT))
        val test = clock.book.ringing.single()
        withTimeout(10_000) { AlarmService.active.first { it == test } }
        clock.schedule(alarm)
        // Keep both commands pending until Android has assigned the second start ID.
        instrument.runOnMainSync {
            AlarmService.respond(context, test, false)
            assertTrue(clock.fire(alarm.id, requireNotNull(alarm.fixed), smart = true))
        }
        val current = withTimeout(10_000) { AlarmService.active.first { it?.due?.alarm == alarm } }
        instrument.waitForIdleSync()
        assertEquals(current, AlarmService.active.value)
        assertEquals(current, clock.book.ringing.single())
        assertTrue(requireNotNull(current).smart)
        assertEquals(context.openRing(current), context.awaitNotice(RING_ID, current.started).contentIntent)
        assertNull(system.nextAlarmClock)
    }

    @Test fun cancelingAnEarlyRequestBeforeServiceDeliveryLeavesNoPlaybackOrNotification() = runBlocking {
        clock.schedule(alarm)
        instrument.runOnMainSync {
            assertTrue(clock.fire(alarm.id, requireNotNull(alarm.fixed), smart = true))
            clock.remove(alarm.id)
        }
        assertStopped()
    }

    @Test fun aQueuedDismissalCanBeatRecoveryWithoutRestartingTheDismissedAlarm() = runBlocking {
        val ring = interrupted()
        clock.remove(later.id)
        instrument.runOnMainSync {
            AlarmService.respond(context, ring, false)
            clock.resumeRinging(ring.occurrence)
        }
        assertStopped()
    }

    private suspend fun assertStopped() {
        instrument.waitForIdleSync()
        assertNull(withTimeoutOrNull(1500) { AlarmService.active.first { it != null } })
        assertTrue(clock.book.ringing.isEmpty())
        val ids = setOf(RING_ID, BLOCKED_ID, ALARM_STATUS_ID)
        assertTrue(context.notifications().activeNotifications.none { it.id in ids })
        assertNull(system.nextAlarmClock)
        assertEquals(clock.book, AlarmClock(context).book)
    }

    @Test fun aFailedForegroundPromotionStillRingsOnceAtTheScheduledTime() = runBlocking {
        val soon = alarm.copy(fixed = now() + 6000)
        clock.schedule(later)
        clock.schedule(soon)
        val before = clock.book
        val intercepted = AlarmClock(object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName {
                requests += requireNotNull(service.getStringExtra(AlarmClock.EARLY))
                return requireNotNull(service.component)
            }
        })
        assertTrue(intercepted.fire(soon.id, requireNotNull(soon.fixed), smart = true))
        val id = requireNotNull(requests.single())
        assertNull(intercepted.acceptEarly("other") { fail("Stale request promoted"); true })
        var promotions = 0
        assertNull(intercepted.acceptEarly(id) { ring ->
            promotions++
            assertEquals(id, ring.occurrence)
            assertTrue(ring.smart)
            assertEquals(soon, ring.due.alarm)
            assertEquals(soon.fixed, system.nextAlarmClock?.triggerTime)
            false
        })
        assertEquals(1, promotions)
        assertNull(intercepted.acceptEarly(id) { fail("Repeated request promoted"); true })
        assertEquals(before, intercepted.book)
        assertEquals(before, AlarmClock(context).book)
        assertEquals(soon.fixed, system.nextAlarmClock?.triggerTime)
        val delivered = withTimeout(20_000) { AlarmService.active.first { it != null } }
        val ring = clock.book.ringing.single()
        assertEquals(delivered, ring)
        assertEquals(soon, ring.due.alarm)
        assertNotEquals(id, ring.occurrence)
        assertFalse(ring.smart)
        assertFalse(clock.fire(soon.id, requireNotNull(soon.fixed), smart = false))
        assertEquals(listOf(later), clock.book.alarms)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
    }

    @Test fun aRefusedStartUsesOneExactAlarmToRestartTheSameOccurrence() = runBlocking {
        val ring = interrupted()
        val denied = blocked(true)
        val before = now()
        denied.resumeRinging()
        assertEquals(listOf<String?>(null), requests)
        val retry = requireNotNull(system.nextAlarmClock)
        assertTrue(retry.triggerTime in before + 2000..now() + 2000)
        assertEquals(later.fixed, denied.book.armed?.at)
        assertEquals(ring, denied.book.ringing.single())
        assertEquals(clock.book, AlarmClock(context).book)
        val notice = context.awaitNotice(BLOCKED_ID)
        val channel = requireNotNull(context.notifications().getNotificationChannel(notice.channelId))
        assertNull(channel.sound)
        assertTrue(channel.shouldVibrate())
        assertEquals(Notification.CATEGORY_ALARM, notice.category)
        assertTrue(notice.timeoutAfter in 1..alarm.ringDuration)
        assertEquals(context.openRing(ring), notice.contentIntent)
        assertNotEquals(context.openRing(ring.copy(occurrence = "previous")), notice.contentIntent)
        withTimeout(10_000) { AlarmService.active.first { it == ring } }
        context.awaitRemoval(BLOCKED_ID)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
        assertEquals(ring, clock.book.ringing.single())
        denied.playbackBlocked(ring, null)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
        assertTrue(context.notifications().activeNotifications.none { it.id == BLOCKED_ID })
        assertEquals(1, retries.size)
    }

    @Test fun aMissingServiceCannotCreateARetryLoopOrReviveADismissedAlarm() = runBlocking {
        val ring = interrupted()
        val missing = blocked(false)
        missing.resumeRinging("old")
        missing.playbackBlocked(ring.copy(occurrence = "old"), null)
        assertTrue(requests.isEmpty())
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
        assertTrue(context.notifications().activeNotifications.none { it.id == BLOCKED_ID })
        missing.resumeRinging(ring.occurrence)
        assertEquals(listOf(ring.occurrence), requests)
        assertTrue(retries.isEmpty())
        context.awaitNotice(BLOCKED_ID)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
        assertNotNull(clock.resolve(ring.occurrence, ring.due.at, false))
        context.awaitRemoval(BLOCKED_ID)
        clock.resumeRinging(ring.occurrence)
        assertNull(AlarmService.active.value)
        assertEquals(listOf(later), clock.book.alarms)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
    }

    @Test fun staleOrUnidentifiedRecoveryBroadcastsCannotRestartAnotherAlarm() = runBlocking {
        val ring = interrupted()
        val receiver = AlarmReceiver()
        for (action in listOf(AlarmClock.RESTORE, AlarmClock.GUARD)) {
            for (old in listOf(null, "old")) {
                val intent = Intent(context, AlarmReceiver::class.java).setAction(action)
                if (old != null) intent.putExtra(AlarmClock.RETRY, old)
                instrument.runOnMainSync { receiver.onReceive(context, intent) }
                instrument.waitForIdleSync()
                assertNull(AlarmService.active.value)
                assertEquals(ring, clock.book.ringing.single())
                assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
            }
        }
        val valid = Intent(AlarmClock.RESTORE).putExtra(AlarmClock.RETRY, ring.occurrence)
        instrument.runOnMainSync { receiver.onReceive(context, valid) }
        withTimeout(10_000) { AlarmService.active.first { it == ring } }
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
    }

    @Test fun refusedRecoveryStillLeavesTheNotificationAndTheLaterAlarmAvailable() = runBlocking {
        val ring = interrupted()
        val clockWithFailure = blocked(true, rejectRetry = true)
        clockWithFailure.resumeRinging()
        assertEquals(ScheduleProblem.RECOVERY, clockWithFailure.book.problem)
        assertEquals(later.fixed, clockWithFailure.book.armed?.at)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
        assertEquals(1, retries.size)
        val notice = context.awaitNotice(BLOCKED_ID)
        assertEquals(context.openRing(ring), notice.contentIntent)
        clock.playbackStarted(ring.copy(occurrence = "previous"))
        assertEquals(notice.contentIntent, context.awaitNotice(BLOCKED_ID).contentIntent)
        assertEquals(ring, clock.book.ringing.single())
        assertEquals(clock.book, AlarmClock(context).book)
    }

    @Test fun immediateRecoveryClearsTheRetryAndNewRingsGetDistinctRestartIntents() = runBlocking {
        val ring = interrupted()
        blocked(false).resumeRinging()
        context.awaitNotice(BLOCKED_ID)
        clock.resumeRinging(ring.occurrence)
        withTimeout(10_000) { AlarmService.active.first { it == ring } }
        context.awaitRemoval(BLOCKED_ID)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
        AlarmService.respond(context, ring, false)
        withTimeout(10_000) { AlarmService.active.first { it == null } }
        val next = interrupted()
        assertEquals(ring.due, next.due)
        assertNotEquals(ring.occurrence, next.occurrence)
        blocked(false).resumeRinging()
        assertEquals(2, retries.size)
        assertNotEquals(retries.first(), retries.last())
        clock.resumeRinging(ring.occurrence)
        assertNull(AlarmService.active.value)
        assertEquals(next, clock.book.ringing.single())
        assertNotNull(clock.resolve(next.occurrence, next.due.at, false))
        context.awaitRemoval(BLOCKED_ID)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
    }

    @Test fun dismissalCancelsThePendingRetryWhilePreservingTheNextAlarm() = runBlocking {
        val ring = interrupted()
        blocked(false).resumeRinging()
        assertTrue(requireNotNull(system.nextAlarmClock).triggerTime < requireNotNull(later.fixed))
        assertNotNull(clock.resolve(ring.occurrence, ring.due.at, false))
        context.awaitRemoval(BLOCKED_ID)
        assertEquals(later.fixed, system.nextAlarmClock?.triggerTime)
        assertTrue(clock.book.ringing.isEmpty())
        clock.resumeRinging(ring.occurrence)
        assertNull(AlarmService.active.value)
    }

    @Test fun blockedAlarmChannelsRespectSoundVibrationAndTheFirstSignalDelay() {
        val ids = mutableMapOf<Pair<Boolean, Boolean>, String>()
        fun verify(alarm: Alarm, age: Long, sound: Boolean, vibration: Boolean) {
            val channel = Ring(Due(alarm.checked(), 0), 0).blockedChannel(age)
            assertEquals(vibration, channel.shouldVibrate())
            if (sound) {
                assertEquals(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), channel.sound)
                assertEquals(AudioAttributes.USAGE_ALARM, channel.audioAttributes.usage)
            } else assertNull(channel.sound)
            assertEquals(ids.getOrPut(sound to vibration) { channel.id }, channel.id)
        }
        verify(alarm, 0, false, true)
        verify(alarm, 90_000, false, true)
        val both = alarm.withSound(Tone.CHIME)
        verify(both.copy(vibrate = false), 0, true, false)
        verify(both, 0, true, true)
        val bell = both.copy(options = WakeOptions(vibrationDelaySec = 10))
        val buzz = both.copy(options = WakeOptions(soundDelaySec = 10))
        verify(bell, 9999, true, false)
        verify(buzz, 9999, false, true)
        for (signal in listOf(bell, buzz)) verify(signal, 10_000, true, true)
        assertEquals(3, ids.values.distinct().size)
        context.alarmBlocked(Ring(Due(alarm, 0), 0))
        assertTrue(context.notifications().activeNotifications.none { it.id == BLOCKED_ID })
    }
}
