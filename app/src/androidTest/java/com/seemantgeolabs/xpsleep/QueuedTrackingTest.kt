package com.seemantgeolabs.xpsleep

import android.app.AlarmManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.AlarmReceiver
import com.seemantgeolabs.xpsleep.alarms.ScheduledStart
import com.seemantgeolabs.xpsleep.alarms.allows
import com.seemantgeolabs.xpsleep.alarms.startPlan
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Let Android deliver the foreground request after the owner has edited the schedule. */
@RunWith(AndroidJUnit4::class)
class QueuedTrackingTest : TrackingFixture() {
    private val at = now() / MINUTE * MINUTE - MINUTE
    private val bedtime = Preferences(bedtime = at.local().toLocalTime().minutes(), autoTrack = true, chargeOnly = false)
    private val wake = Alarm(days = 127, minute = (at + 65 * MINUTE).local().toLocalTime().minutes(),
        smartMin = 20, options = WakeOptions(smartStart = true))

    private fun queued(action: String, id: String? = null): Intent {
        val requests = mutableListOf<Intent>()
        val hold = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName {
                assertEquals(TrackingService::class.java.name, service.component?.className)
                requests += Intent(service)
                return requireNotNull(service.component)
            }
        }
        val alarm = Intent(context, AlarmReceiver::class.java).setAction(action).putExtra("at", at).putExtra("id", id)
        AlarmReceiver().onReceive(hold, alarm)
        return requests.single()
    }

    private fun deliver(request: Intent) = runBlocking {
        withTimeout(10_000) {
            val result = async(Dispatchers.Unconfined) {
                TrackingService.live.first { it.starting }
                TrackingService.live.first { !it.starting }
            }
            assertNotNull(context.startForegroundService(request))
            result.await()
        }
    }

    private fun assertSkipped(request: Intent) {
        val result = deliver(request)
        assertNull(result.running?.id)
        assertNull(result.error)
        assertNull(result.waiting)
        assertNull(store.checkpoint())
        assertEquals(previous, store.state.value.history.map { it.id }.toSet())
    }

    @Test fun removingTheWakeAlarmCancelsItsQueuedTrackingRequest() {
        clock.schedule(wake)
        val request = queued(AlarmClock.WINDOW, wake.id)
        clock.remove(wake.id)
        assertSkipped(request)
        assertNull(clock.book.planned)
    }

    @Test fun turningOffSmartTrackingLeavesTheWakeDeadlineIntact() {
        clock.schedule(wake)
        val request = queued(AlarmClock.WINDOW, wake.id)
        val deadline = requireNotNull(clock.book.planned).at
        val changed = wake.copy(options = wake.options.copy(smartStart = false))
        clock.schedule(changed, wake)
        assertSkipped(request)
        assertEquals(Due(changed, deadline), clock.book.planned)
        assertEquals(deadline, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
    }

    @Test fun movingTheDeadlineAndWideningItsWindowDoesNotReactivateTheOldRequest() {
        clock.schedule(wake)
        val request = queued(AlarmClock.WINDOW, wake.id)
        val changed = wake.copy(minute = (wake.minute + 10) % 1440, smartMin = 30)
        clock.schedule(changed, wake)
        assertEquals(at, clock.book.nextAlarmReminder(at - 1, true)?.at)
        assertSkipped(request)
        val deadline = at + 75 * MINUTE
        assertEquals(Due(changed, deadline), clock.book.armed)
        assertEquals(deadline, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
    }

    @Test fun skippingTonightAfterTheBroadcastPreventsAnyRecording() {
        clock.setBedtime(store.configure { bedtime })
        val request = queued(AlarmClock.AUTO)
        val day = at.local().toLocalDate().toEpochDay()
        clock.setBedtime(store.configure { it.copy(schedule = BedSchedule(skipDay = day)) })
        assertSkipped(request)
        assertEquals(day, clock.book.schedule.skipDay)
    }

    @Test fun aQueuedTimerCannotStartMotionAfterTheOwnerChangesModes() {
        clock.setBedtime(store.configure { bedtime.copy(timerOnly = true) })
        val request = queued(AlarmClock.AUTO)
        clock.setBedtime(store.configure { bedtime })
        assertSkipped(request)
    }

    @Test fun aDelayedRequestCannotStartImmediatelyAfterTheScreenDelayIsRemoved() {
        clock.setBedtime(store.configure { bedtime.copy(screenOffMin = 15) })
        val request = queued(AlarmClock.AUTO)
        clock.setBedtime(store.configure { bedtime })
        assertSkipped(request)
    }

    @Test fun savedPreferencesTakeEffectBeforeTheSeparateAlarmStoreIsUpdated() {
        clock.setBedtime(store.configure { bedtime })
        val request = queued(AlarmClock.AUTO)
        store.configure { it.copy(bedtime = (it.bedtime + 1) % 1440) }
        assertSkipped(request)
        assertEquals(bedtime.bedtime, clock.book.bedtime)
    }

    @Test fun anUpgradeCanReconcileTheSavedRulesWithoutLoadingHistoryOrMovingAWakeAlarm() {
        val selected = store.configure { bedtime.copy(screenOffMin = 10) }
        clock.setBedtime(bedtime.copy(chargeOnly = true))
        clock.schedule(wake)
        val deadline = requireNotNull(clock.book.planned)
        assertNotEquals(selected.bedtimeStart(), clock.book.startPlan())
        SleepStore(context).use {
            it.syncBedtime()
            assertFalse(it.state.value.ready)
            assertTrue(it.state.value.history.isEmpty())
        }
        assertEquals(selected.bedtimeStart(), clock.book.startPlan())
        assertEquals(deadline, clock.book.armed)
        assertEquals(deadline.at, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
        assertNull(store.checkpoint())
    }

    @Test fun aQueuedTimerCanStillStartWithoutSensorsAfterAnUnrelatedEdit() {
        clock.setBedtime(store.configure { bedtime.copy(timerOnly = true) })
        val request = queued(AlarmClock.AUTO)
        clock.setBedtime(store.configure { it.copy(privacyScreen = true) })
        val run = requireNotNull(deliver(request).running)
        assertTrue(run.auto && run.prefs.timerOnly)
        assertFalse(run.needsSensors)
        assertEquals(run, store.checkpoint()?.run)
        assertNull(clock.book.planned)
    }

    @Test fun anUnrelatedPreferenceChangeKeepsAnAuthorizedSmartStart() {
        clock.schedule(wake)
        val request = queued(AlarmClock.WINDOW, wake.id)
        val pending = clock.book.planned
        clock.setBedtime(store.configure { it.copy(theme = ThemeMode.BLACK, noise = true, sonar = true, delayMin = 30) })
        val run = requireNotNull(deliver(request).running)
        assertTrue(run.auto && run.prefs.motion)
        assertFalse(run.prefs.usesMic || run.prefs.usesBluetooth)
        assertEquals(run.start, run.delayUntil)
        assertEquals(run, store.checkpoint()?.run)
        assertEquals(pending, clock.book.planned)
    }

    @Test fun aLastMomentAlarmEditRollsBackTheUncommittedCheckpointOnDisk() {
        val settings = store.open().prefs
        val request = ScheduledStart.Smart(at, wake)
        clock.schedule(wake)
        assertTrue(clock.book.allows(request, settings, now()))
        val run = Running(now(), settings.forSession(false, true, true), auto = true)
        val changed = wake.copy(minute = (wake.minute + 10) % 1440)
        clock.schedule(changed, wake)
        val next = clock.book.planned
        assertThrows(IllegalArgumentException::class.java) { store.begin(run, expected = settings, scheduled = request) }
        assertNull(store.checkpoint())
        SleepStore(context).use { assertNull(it.trackingState().active) }
        assertEquals(changed, next?.alarm)
        assertEquals(next, clock.book.planned)
        assertEquals(previous, store.open().history.map { it.id }.toSet())
    }

    @Test fun aQueuedRequestCannotResumeAnotherUnfinishedNight() {
        clock.setBedtime(store.configure { bedtime })
        val request = queued(AlarmClock.AUTO)
        val interrupted = Running(now() - HOUR, Preferences(noise = true, clips = true))
        store.begin(interrupted)
        val saved = requireNotNull(store.checkpoint())
        val live = deliver(request)
        assertNull(live.running)
        assertNull(live.waiting)
        assertEquals(saved, store.checkpoint())
        assertEquals(previous, store.open().history.map { it.id }.toSet())
    }

    @Test fun unboundAutomaticRequestsFromAnOlderVersionNeverBecomeManualStarts() {
        val selected = store.configure { bedtime.copy(noise = true, clips = true, sonar = true) }
        clock.setBedtime(selected)
        for (smart in listOf(true, false)) {
            val old = Intent(context, TrackingService::class.java).setAction("start")
                .putExtra("auto", true).putExtra("smart", smart)
            assertSkipped(old)
        }
        assertEquals(selected, store.open().prefs)
    }

    @Test fun theJournalRejectsCountdownsAndManualSessionsAttachedToAnAutomaticTrigger() {
        clock.setBedtime(store.configure { bedtime })
        val request = ScheduledStart.Bedtime(at, bedtime.bedtimeStart())
        val start = now()
        val run = Running(start, bedtime.forSession(false, true, false), auto = true)
        val nap = NapSettings(30)
        val alarm = nap.toAlarm(start, bedtime)
        assertTrue(clock.book.allows(request, bedtime, start))
        assertThrows(IllegalArgumentException::class.java) { store.begin(run.copy(auto = false), scheduled = request) }
        assertThrows(IllegalArgumentException::class.java) { store.begin(run, nap = nap, scheduled = request) }
        assertThrows(IllegalArgumentException::class.java) {
            store.begin(run.copy(napAlarmId = alarm.id), alarm, scheduled = request)
        }
        assertNull(store.checkpoint())
        assertTrue(clock.book.alarms.isEmpty())
        assertEquals(bedtime, store.open().prefs)
    }

    @Test fun onlyTheScreenOffWatcherCanFinishADelayedStart() {
        val delayed = store.configure { bedtime.copy(screenOffMin = 5) }
        clock.setBedtime(delayed)
        val plan = delayed.bedtimeStart()
        val request = ScheduledStart.Bedtime(at, plan)
        val run = Running(now(), delayed.forSession(false, true, false), auto = true)
        assertTrue(clock.book.allows(request, delayed, now()))
        assertThrows(IllegalArgumentException::class.java) { store.begin(run, scheduled = request) }
        assertThrows(IllegalArgumentException::class.java) {
            TrackingService.start(context, scheduled = ScheduledStart.ScreenOff(plan))
        }
        val fromService = ScheduledStart.ScreenOff(plan)
        assertSkipped(queued(AlarmClock.AUTO).putExtra("scheduled", json.encodeToString<ScheduledStart>(fromService)))
        assertNull(store.checkpoint())
        SleepStore(context).use { assertNull(it.trackingState().active) }
        assertEquals(delayed, store.open().prefs)
    }
}
