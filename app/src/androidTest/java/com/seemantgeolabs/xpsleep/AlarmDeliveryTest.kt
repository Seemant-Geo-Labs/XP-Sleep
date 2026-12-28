package com.seemantgeolabs.xpsleep

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.alarms.RingTimeout
import com.seemantgeolabs.xpsleep.audio.AudioFile
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class AlarmDeliveryTest {
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val clock get() = AlarmClock.get(context)

    @Before fun setUp() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrument.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        context.channels()
        require(clock.book.alarms.isEmpty() && clock.book.ringing.isEmpty())
        assertTrue(clock.exact)
    }

    @Test @LargeTest fun systemDeliversAnAlarmSnoozeAndWakeCheck() = runBlocking {
        val nap = Alarm(title = "Device test", kind = AlarmKind.NAP, fixed = now() + 6000,
            smartMin = 0, snoozeMin = 1, snoozes = 1, checkMin = 2, tone = Tone.SILENT)
        try {
            clock.schedule(nap)
            assertEquals(nap.fixed, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
            assertFalse(clock.fire(nap.id, nap.fixed!! + 10, smart = false))
            assertFalse(clock.fire(nap.id, nap.fixed!!, smart = true))
            awaitRing(nap.id, 20_000)
            assertTrue(now() >= nap.fixed!!)
            val notification = alarmNotice()
            assertEquals(Notification.CATEGORY_ALARM, notification.category)
            assertNotNull(notification.fullScreenIntent)
            notification.actions.single { it.title == "Snooze 1 min" }.actionIntent.send()
            val snooze = withTimeout(10_000) { clock.state.first { it.planned?.alarm?.kind == AlarmKind.SNOOZE } }.planned!!
            assertEquals(1, snooze.alarm.count)
            assertTrue(snooze.at - now() in 45_000..MINUTE)
            awaitRing(snooze.alarm.id, 80_000)
            assertFalse(snooze.alarm.canSnooze)
            alarmNotice().actions.single { it.title == "Dismiss" }.actionIntent.send()
            val check = withTimeout(10_000) { clock.state.first { it.planned?.alarm?.kind == AlarmKind.CHECK } }
            assertEquals(nap.id, check.alarms.single().parent)
            withTimeout(10_000) { AlarmService.active.first { it == null } }
            checkAction(check.alarms.single()).send()
            withTimeout(5000) { clock.state.first { it.alarms.isEmpty() } }
            assertNull(clock.book.planned)
            assertTrue(clock.book.ringing.isEmpty())
        } finally {
            dismissRings()
            clock.remove(nap.id)
        }
    }

    @Test fun wakeCheckNotificationMatchesOnlyItsOwnOccurrence() = runBlocking {
        val first = Alarm(kind = AlarmKind.CHECK, fixed = now() + 2 * MINUTE)
        val second = first.copy(id = newId(), fixed = now() + 3 * MINUTE)
        val moved = first.copy(fixed = now() + MINUTE)
        val nap = first.copy(id = newId(), kind = AlarmKind.NAP, fixed = now() + 4 * MINUTE)
        try {
            clock.schedule(nap)
            clock.schedule(second)
            val later = checkAction(second)
            clock.schedule(first)
            val original = checkAction(first)
            assertNotEquals(later, original)
            clock.schedule(moved)
            val earlier = checkAction(moved)
            assertNotEquals(original, earlier)
            clock.confirm(nap.id, requireNotNull(nap.fixed))
            clock.confirm(first.id, requireNotNull(first.fixed))
            assertEquals(listOf(nap, second, moved), clock.book.alarms)
            original.send()
            earlier.send()
            withTimeout(5000) { clock.state.first { it.planned?.alarm == second } }
            assertEquals(listOf(nap, second), clock.book.alarms)
            assertEquals(later, checkAction(second))
            earlier.send()
            later.send()
            withTimeout(5000) { clock.state.first { it.planned?.alarm == nap } }
            assertEquals(listOf(nap), clock.book.alarms)
            context.awaitRemoval(CHECK_ID)
            assertFalse(context.notifications().activeNotifications.any { it.id == CHECK_ID })
        } finally {
            for (alarm in listOf(first, second, nap)) clock.remove(alarm.id)
        }
    }

    private suspend fun checkAction(expected: Alarm): android.app.PendingIntent {
        val check = context.awaitNotice(CHECK_ID, requireNotNull(expected.fixed))
        assertTrue(check.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(check.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        return check.actions.single { it.title == "I’m up" }.actionIntent
    }

    @Test fun sameTimeAlarmsQueueAndOnlyTheCurrentOneResponds() = runBlocking {
        val at = now() + 4500
        val first = Alarm(kind = AlarmKind.NAP, fixed = at, tone = Tone.SILENT, smartMin = 0, challenge = Challenge.MATH)
        val second = first.copy(id = newId(), challenge = Challenge.NONE, title = "Second")
        try {
            clock.schedule(first)
            clock.schedule(second)
            withTimeout(20_000) { AlarmService.active.first { it?.due?.alarm == first } }
            assertEquals(listOf(first, second), clock.book.ringing.map { it.due.alarm })
            val queued = clock.book.ringing.last()
            assertNull(clock.resolve(queued.occurrence, queued.due.at, false))
            assertFalse(clock.fire(first.id, at, false))
            assertTrue(alarmNotice().actions.none { it.title == "Dismiss" })
            AlarmService.respond(context, clock.book.ringing.first(), false)
            awaitRing(second.id, 10_000)
            assertTrue(alarmNotice().actions.any { it.title == "Dismiss" })
            AlarmService.respond(context, clock.book.ringing.single(), false)
            awaitSilent()
        } finally {
            dismissRings()
            clock.remove(first.id)
            clock.remove(second.id)
        }
    }

    @Test fun observedScheduleMatchesAndroidOnCommitAndCancellation() = runBlocking {
        val manager = context.getSystemService(AlarmManager::class.java)
        val alarm = Alarm(kind = AlarmKind.NAP, fixed = now() + 5 * MINUTE)
        fun observed(scheduled: Boolean) = async(Dispatchers.Unconfined) {
            withTimeout(5000) { clock.state.first { (it.planned != null) == scheduled } }
            manager.nextAlarmClock?.triggerTime
        }
        try {
            val armed = observed(true)
            clock.schedule(alarm)
            assertEquals(alarm.fixed, manager.nextAlarmClock?.triggerTime)
            assertEquals(alarm.fixed, armed.await())
            val cancelled = observed(false)
            clock.remove(alarm.id)
            assertNull(manager.nextAlarmClock)
            assertNull(cancelled.await())
        } finally {
            clock.remove(alarm.id)
        }
    }

    @Test fun notificationForPreviousOccurrenceCannotDismissANewerOne() = runBlocking {
        val alarm = Alarm(kind = AlarmKind.NAP, fixed = now() + 5000, smartMin = 10, tone = Tone.SILENT)
        try {
            clock.schedule(alarm)
            assertTrue(clock.fire(alarm.id, requireNotNull(alarm.fixed), smart = true))
            awaitRing(alarm.id, 10_000)
            val stale = alarmNotice().actions.single { it.title == "Dismiss" }.actionIntent
            stale.send()
            awaitSilent()
            val next = alarm.copy(fixed = now() + 5 * MINUTE)
            clock.schedule(next)
            assertTrue(clock.fire(next.id, requireNotNull(next.fixed), smart = true))
            awaitRing(next.id, 10_000)
            val current = alarmNotice().actions.single { it.title == "Dismiss" }.actionIntent
            assertNotEquals(stale, current)
            stale.send()
            instrument.waitForIdleSync()
            assertEquals(next, clock.book.ringing.single().due.alarm)
            current.send()
            awaitSilent()
        } finally {
            dismissRings()
            clock.remove(alarm.id)
        }
    }

    @Test fun repeatingTheSameDeadlineDoesNotGiveAnOldNotificationControlOfTheNewRing() = runBlocking {
        val at = now() + 5 * MINUTE
        val alarm = Alarm(kind = AlarmKind.NAP, fixed = at, smartMin = 10, tone = Tone.SILENT)
        suspend fun play(): Notification {
            clock.schedule(alarm)
            assertTrue(clock.fire(alarm.id, at, smart = true))
            awaitRing(alarm.id, 10_000)
            return alarmNotice()
        }
        try {
            val before = play()
            val previous = clock.book.ringing.single()
            val dismiss = before.actions.single { it.title == "Dismiss" }.actionIntent
            val snooze = before.actions.single { it.title == "Snooze 5 min" }.actionIntent
            dismiss.send()
            awaitSilent()
            val after = play()
            val current = clock.book.ringing.single()
            assertEquals(previous.due, current.due)
            assertNotEquals(previous.occurrence, current.occurrence)
            val latest = after.actions.single { it.title == "Dismiss" }.actionIntent
            assertNotEquals(dismiss, latest)
            assertNotEquals(snooze, after.actions.single { it.title == "Snooze 5 min" }.actionIntent)
            assertEquals(RingTimeout.STALE, clock.timeout(previous))
            assertNull(clock.resolve(previous.occurrence, at, true))
            snooze.send()
            dismiss.send()
            instrument.waitForIdleSync()
            assertEquals(current, clock.book.ringing.single())
            latest.send()
            awaitSilent()
        } finally {
            dismissRings()
            clock.remove(alarm.id)
        }
    }

    @Test fun queuedOccurrenceWithTheSameAlarmIdGetsItsOwnPlaybackAndActions() = runBlocking {
        val at = now() + 5 * MINUTE
        val first = Alarm(kind = AlarmKind.NAP, fixed = at, smartMin = 10, tone = Tone.SILENT)
        try {
            clock.schedule(first)
            assertTrue(clock.fire(first.id, at, smart = true))
            awaitRing(first.id, 10_000)
            val previous = clock.book.ringing.single()
            val dismiss = alarmNotice().actions.single { it.title == "Dismiss" }.actionIntent
            val second = first.copy(fixed = now() + 4000, smartMin = 0, snoozeMin = 3)
            clock.schedule(second)
            val queued = withTimeout(15_000) { clock.state.first { it.ringing.size == 2 } }.ringing.last()
            assertEquals(second, queued.due.alarm)
            assertEquals(previous, AlarmService.active.value)
            dismiss.send()
            val active = withTimeout(10_000) { AlarmService.active.first { it?.occurrence == queued.occurrence } }
            assertEquals(clock.book.ringing.single(), active)
            assertTrue(requireNotNull(active).started >= queued.started)
            val actions = alarmNotice().actions
            assertTrue(actions.any { it.title == "Snooze 3 min" })
            val current = actions.single { it.title == "Dismiss" }.actionIntent
            assertNotEquals(dismiss, current)
            assertEquals(RingTimeout.STALE, clock.timeout(previous))
            assertNull(clock.resolve(previous.occurrence, at, false))
            current.send()
            awaitSilent()
        } finally {
            dismissRings()
            clock.remove(first.id)
        }
    }

    @Test fun finishingANapKeepsTheWakeCheckAndDiscardCancelsSnoozesOnlyForThatNap() {
        val nap = NapSettings().toAlarm(now(), Preferences()).copy(checkMin = 5)
        val check = requireNotNull(nap.followUp(now(), false))
        val snooze = requireNotNull(nap.followUp(now(), true))
        val other = snooze.copy(id = newId(), parent = newId())
        try {
            clock.schedule(check)
            clock.schedule(snooze)
            clock.schedule(other)
            clock.finishNap(nap.id, discard = false)
            assertEquals(listOf(check, snooze, other), clock.book.alarms)
            clock.finishNap(nap.id, discard = true)
            assertEquals(listOf(check, other), clock.book.alarms)
        } finally {
            clock.remove(nap.id)
            clock.remove(other.id)
        }
    }

    @Test fun immediateTestIgnoresSnoozeAndStopsWithoutWritingAJournalEntry() = runBlocking {
        val store = SleepStore.get(context)
        val initial = store.open()
        val held = Alarm(options = WakeOptions(hold = true), tone = Tone.SILENT)
        try {
            clock.test(held)
            val ring = clock.book.ringing.single()
            awaitRing(ring.due.alarm.id, 10_000)
            assertNull("A vibration-only alarm started audio", withTimeoutOrNull(1500) { alarmAudio().first { it } })
            assertEquals(AlarmKind.TEST, clock.book.ringing.single().due.alarm.kind)
            assertNull(clock.resolve(ring.occurrence, ring.due.at, true))
            assertNull(clock.resolve("unrelated", ring.due.at, false))
            assertThrows(IllegalArgumentException::class.java) { clock.test(held) }
            AlarmService.respond(context, ring, false)
            awaitSilent()
            assertNull(TrackingService.live.value.running)
            assertEquals(initial, store.state.value)
        } finally {
            dismissRings()
        }
    }

    @Test fun stoppingATestAlarmStopsPlaybackAndLeavesTheSystemVolumeAlone() = runBlocking {
        val manager = context.getSystemService(AudioManager::class.java)
        val volume = manager.getStreamVolume(AudioManager.STREAM_ALARM)
        for (tone in listOf(Tone.SYSTEM, Tone.HARP, Tone.LOCAL)) {
            val alarm = Alarm(tone = tone, audioUri = if (tone == Tone.LOCAL) "content://unavailable/absent" else "",
                volume = 5, vibrate = false, fadeSec = 0)
            try {
                clock.test(alarm)
                val ring = clock.book.ringing.single()
                awaitRing(ring.due.alarm.id, 10_000)
                awaitAudio()
                assertEquals(volume, manager.getStreamVolume(AudioManager.STREAM_ALARM))
                AlarmService.respond(context, ring, false)
                awaitSilent()
                withTimeout(5000) { alarmAudio().first { !it } }
                assertEquals(volume, manager.getStreamVolume(AudioManager.STREAM_ALARM))
            } finally { dismissRings() }
        }
    }

    @Test @LargeTest fun ignoredAlarmEscalatesAndFallbackPlaysForMissingFile() = runBlocking {
        val first = Alarm(kind = AlarmKind.NAP, fixed = now() + 4500, smartMin = 0, tone = Tone.LOCAL,
            audioUri = "content://com.seemantgeolabs.xpsleep.unavailable/absent", volume = 5,
            options = WakeOptions(backupAfterMin = 1, backupCount = 1))
        try {
            clock.schedule(first)
            awaitRing(first.id, 20_000)
            awaitAudio()
            withTimeout(75_000) { AlarmService.active.first { it != null && it.due.alarm.id != first.id } }
            val backup = clock.book.ringing.single().due.alarm
            assertEquals(AlarmKind.BACKUP, backup.kind)
            assertEquals(first.id, backup.parent)
            assertEquals(Tone.PULSE, backup.tone)
            assertFalse(backup.canSnooze)
            assertEquals(100, backup.volume)
            AlarmService.respond(context, clock.book.ringing.single(), false)
            awaitSilent()
        } finally {
            dismissRings()
            clock.remove(first.id)
        }
    }

    @Test @LargeTest fun lostPlaybackStillEscalatesAndArmsTheNextAttemptOnce() = runBlocking {
        val due = now() + 5 * MINUTE
        val options = WakeOptions(backupAfterMin = 1, backupLengthMin = 1, backupCount = 2)
        val original = Alarm(kind = AlarmKind.NAP, fixed = due, smartMin = 10, tone = Tone.SILENT, options = options)
        try {
            clock.schedule(original)
            assertTrue(clock.fire(original.id, due, smart = true))
            awaitRing(original.id, 10_000)
            interruptPlayback()
            val active = withTimeout(85_000) { AlarmService.active.first { it != null } }
            val first = clock.book.ringing.single()
            assertEquals(active, first)
            assertEquals(1, first.due.alarm.backupTurn)
            assertEquals(original.id, first.due.alarm.parent)
            assertEquals(Tone.PULSE, first.due.alarm.tone)
            interruptPlayback()
            val next = withTimeout(85_000) { clock.state.first { it.planned?.alarm?.backupTurn == 2 } }
            assertTrue(next.ringing.isEmpty())
            val second = next.alarms.single()
            assertEquals(AlarmKind.BACKUP, second.kind)
            assertEquals(original.id, second.parent)
            val deadline = requireNotNull(second.fixed)
            assertTrue(kotlin.math.abs(deadline - (first.started + 11 * MINUTE)) < 1000)
            assertEquals(deadline, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
            clock.resumeRinging()
            clock.reschedule()
            assertEquals(second, clock.book.alarms.single())
            assertNull(AlarmService.active.value)
        } finally {
            dismissRings()
            clock.remove(original.id)
        }
    }

    private suspend fun interruptPlayback() {
        assertTrue(context.stopService(Intent(context, AlarmService::class.java)))
        withTimeout(10_000) { AlarmService.active.first { it == null } }
        assertEquals(1, clock.book.ringing.size)
        assertNull(clock.book.planned)
    }

    private val attributes get() = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()

    @Test fun filePlaybackStartsAndKeepsLoopingBeyondItsFallbackDeadline() = runBlocking {
        val file = File.createTempFile("alarm", ".wav", context.cacheDir)
        val failed = CountDownLatch(1)
        try {
            Wav.save(file, ShortArray(16_000) { if (it % 80 < 40) 2000 else -2000 })
            AudioFile(attributes, 0.02f, { it.setDataSource(file.absolutePath) }, failed::countDown).use { player ->
                player.play()
                awaitAudio()
                player.gain(0.03f)
                assertFalse(failed.await(3500, TimeUnit.MILLISECONDS))
                awaitAudio()
            }
        } finally { file.delete() }
    }

    @Test fun stalledFileTriggersOneFallbackAndLateFailureCannotRestartPlayback() {
        val starting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val failed = CountDownLatch(1)
        val calls = AtomicInteger()
        val player = AudioFile(attributes, 0.05f, {
            starting.countDown()
            try { release.await(10, TimeUnit.SECONDS) }
            finally { finished.countDown() }
            throw IOException("Synthetic provider error")
        }) { calls.incrementAndGet(); failed.countDown() }
        try {
            instrument.runOnMainSync { player.play() }
            assertTrue(starting.await(2, TimeUnit.SECONDS))
            assertTrue(failed.await(5, TimeUnit.SECONDS))
            assertEquals(1L, finished.count)
            assertEquals(1, calls.get())
        } finally {
            player.close()
            release.countDown()
        }
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        instrument.waitForIdleSync()
        assertEquals(1, calls.get())
    }

    @Test fun dismissingDuringPreparationDoesNotStartFallbackAudio() {
        val opened = CountDownLatch(1)
        val pending = CountDownLatch(1)
        val fallback = CountDownLatch(1)
        val player = AudioFile(attributes, 0.05f, {
            opened.countDown()
            pending.await(5, TimeUnit.SECONDS)
            throw IOException("File no longer available")
        }, fallback::countDown)
        try {
            player.play()
            assertTrue(opened.await(2, TimeUnit.SECONDS))
        } finally {
            player.close()
            pending.countDown()
        }
        assertFalse(fallback.await(3500, TimeUnit.MILLISECONDS))
    }

    private fun alarmAudio() = callbackFlow {
        val manager = context.getSystemService(AudioManager::class.java)
        val listener = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                trySend(configs.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM })
            }
        }
        manager.registerAudioPlaybackCallback(listener, Handler(Looper.getMainLooper()))
        listener.onPlaybackConfigChanged(manager.activePlaybackConfigurations)
        awaitClose { manager.unregisterAudioPlaybackCallback(listener) }
    }

    private suspend fun awaitAudio() {
        withTimeout(10_000) { alarmAudio().first { it } }
    }

    private suspend fun alarmNotice(): Notification = context.awaitNotice(RING_ID, clock.book.ringing.first().started)

    private fun dismissRings() = clock.book.ringing.forEach { AlarmService.respond(context, it, false) }

    private suspend fun awaitSilent() {
        withTimeout(10_000) { AlarmService.active.first { it == null } }
        assertTrue(clock.book.ringing.isEmpty())
        assertNull(clock.book.planned)
    }

    private suspend fun awaitRing(id: String, limit: Long) {
        val ring = withTimeout(limit) { AlarmService.active.first { it?.due?.alarm?.id == id } }
        assertEquals(clock.book.ringing.single(), ring)
        assertEquals(id, clock.book.ringing.single().due.alarm.id)
        assertNull(clock.book.planned)
    }
}
