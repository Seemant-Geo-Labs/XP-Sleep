package com.seemantgeolabs.xpsleep

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.timebase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Feed known observations through the same accumulator, tracker, SQLite journal and alarm scheduler. */
@RunWith(AndroidJUnit4::class)
class TrackerSensorTest : TrackerFixture() {
    private val files get() = File(context.filesDir, "clips").list().orEmpty().toSet()

    @Test fun anOptedInFlipClosesTheStreamAndRestartsWithFreshReadingsAfterFiveMinutes() = runBlocking {
        val run = Running(now() - 7 * MINUTE, Preferences(flipPause = true), clock = context.timebase())
        val pause = run.start + MINUTE
        val deadline = pause + 5 * MINUTE
        tracker(run).use { engine ->
            val first = input
            first.movement(false)
            first.flip()
            assertTrue(engine.checkPause(pause))
            assertFalse(first.running)
            assertEquals(deadline, engine.run.resumeAt)
            assertEquals(engine.run, store.checkpoint()?.run)
            assertFalse(engine.checkPause(deadline - 1))
            assertNull(engine.tick(deadline - 1).signals.movement)
            assertEquals(0L, engine.run.clockShift)
            assertTrue(engine.checkPause(deadline))
            assertFalse(engine.checkPause(deadline))
            assertNotSame(first, input)
            assertTrue(input.running)
            assertFalse(first.running)
            assertNull(input.window.signals().movement)
            input.movement(false)
            val result = requireNotNull(engine.finish(false, deadline + MINUTE))
            assertEquals(listOf(Phase.MOVING, Phase.PAUSED, Phase.QUIET), result.samples.map { it.phase })
            assertEquals(listOf(60, 300, 60), result.samples.map { it.seconds })
            assertEquals(listOf(EventType.START, EventType.PAUSE, EventType.RESUME, EventType.STOP), result.events.map { it.type })
            assertEquals("Phone flipped · 5 min pause", result.events[1].note)
            assertEquals(300, result.pausedSeconds())
            assertEquals(60, result.night.sleepSec)
            assertEquals(0, result.night.unknownSec)
            assertEquals(result, store.session(run.id))
        }
    }

    @Test fun aDelayedSensorUpdateDoesNotInventAWallClockChange() = runBlocking {
        val run = Running(now() - 3 * MINUTE, Preferences(), clock = context.timebase())
        tracker(run).use { engine ->
            val sampledAt = run.start + MINUTE
            input.movement(false)
            val delayed = engine.tick(sampledAt)
            assertEquals(0L, engine.run.clockShift)
            assertEquals(60, delayed.recent.single().seconds)
            assertEquals(listOf(EventType.START), delayed.markers.map { it.type })
            assertEquals(run, store.checkpoint()?.run)
            assertNull(engine.finish(true, engine.time()))
        }
    }

    @Test fun aStalledTrackerCannotMoveOldReadingsForwardOrRingTheGoalAlarmEarly() = runBlocking {
        val at = now()
        val options = Preferences(goalMin = 60, flipPause = true, alarmDefaults = Alarm(id = "defaults", tone = Tone.SILENT))
        val start = at - 61 * MINUTE - 1000
        val alarm = options.goalAlarm().toAlarm(start, options)
        val run = Running(start, options, goalAlarmId = alarm.id, clock = context.timebase())
        tracker(run, alarm = alarm, rest = 60).use { engine ->
            input.movement(true)
            input.flip()
            assertFalse(engine.checkPause(at))
            val delayed = engine.tick(at)
            assertFalse(engine.checkPause(at))
            assertEquals(alarm, clock.book.planned?.alarm)
            assertTrue(clock.book.ringing.isEmpty())
            assertEquals(60, delayed.recent.size)
            assertEquals(Phase.QUIET, delayed.recent.last().phase)
            assertNull(delayed.signals.movement)
            assertEquals(at, delayed.markers.single { it.type == EventType.GAP }.at)
            assertEquals(at, store.checkpoint()?.lastTime)
            assertEquals(delayed, engine.tick(at))
            val empty = engine.tick(at + 30_000).recent.last()
            assertEquals(Sample(at, 30, Phase.UNKNOWN), empty)
            input.movement(false, 300)
            val session = requireNotNull(engine.finish(false, at + MINUTE))
            assertEquals(Phase.QUIET, session.samples.last().phase)
            assertEquals(91, session.night.unknownSec)
            assertEquals(3630, session.night.sleepSec)
            assertEquals(session, store.session(run.id))
            assertEquals(alarm, clock.book.planned?.alarm)
        }
    }

    @Test fun stoppingAfterALongStallLeavesTheEntireGapUnmeasured() = runBlocking {
        val run = Running(now() - 10 * MINUTE, Preferences(), clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(false)
            val end = run.start + 10 * MINUTE
            val saved = requireNotNull(engine.finish(false, end))
            assertTrue(saved.samples.isEmpty())
            assertFalse(saved.night.hasSleepEstimate)
            assertEquals(600, saved.night.unknownSec)
            assertNull(saved.night.score())
            assertEquals(listOf(EventType.START, EventType.GAP, EventType.STOP), saved.events.map { it.type })
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun flipsAreIgnoredByDefaultAndAnAlarmGestureCannotPauseTheNight() = runBlocking {
        val run = Running(now() - MINUTE, Preferences(), clock = context.timebase())
        tracker(run).use { engine ->
            input.flip()
            assertFalse(engine.checkPause(now()))
            assertTrue(input.running)
            engine.finish(true, now())
        }
        val control = run.copy(id = newId(), prefs = Preferences(flipPause = true))
        tracker(control).use { engine ->
            engine.tick(run.start + 30_000)
            val snooze = requireNotNull(Alarm().followUp(now(), true))
            clock.schedule(snooze)
            input.flip()
            assertFalse(engine.checkPause(now()))
            assertTrue(input.running)
            assertEquals(snooze.id, clock.book.planned?.alarm?.id)
            clock.remove(snooze.id)
            assertFalse(engine.checkPause(now()))
            val dismissal = now()
            engine.mark(EventType.DISMISS, dismissal)
            input.flip()
            assertFalse(engine.checkPause(dismissal + 5000))
            assertFalse(engine.checkPause(dismissal + 5001))
            input.flip()
            assertTrue(engine.checkPause(dismissal + 5001))
            assertTrue(engine.run.paused)
            assertFalse(input.running)
            assertNull(engine.finish(true, dismissal + 5001))
        }
    }

    @Test fun aLateResumeLeavesTheDelayUnmeasuredAndTheScheduledPauseIntact() = runBlocking {
        val run = Running(now() - 12 * MINUTE, Preferences(), clock = context.timebase())
        tracker(run).use { engine ->
            val pause = run.start + MINUTE
            val deadline = pause + 5 * MINUTE
            input.movement(false)
            assertTrue(engine.pause(pause, 5))
            assertFalse(engine.pause(pause + 1000, revision = 0))
            engine.mark(EventType.NOTE, deadline + MINUTE, "Late marker")
            assertTrue(engine.checkPause(deadline + 5 * MINUTE))
            input.movement(false)
            val stored = requireNotNull(engine.finish(false, deadline + 6 * MINUTE))
            assertEquals(300, stored.pausedSeconds())
            assertEquals(300, stored.night.unknownSec)
            assertEquals(120, stored.night.sleepSec)
            assertEquals(300, stored.samples.single { it.phase == Phase.PAUSED }.seconds)
            assertEquals(deadline, stored.events.single { it.type == EventType.RESUME }.at)
            assertEquals(deadline + 5 * MINUTE, stored.events.single { it.type == EventType.GAP }.at)
            assertEquals(stored.events.sortedBy { it.at }, stored.events)
        }
    }

    @Test fun consentControlsRecordingsAndLateCallbacksCannotCrossAPause() = runBlocking {
        val before = files
        val options = Preferences(noise = true, clips = true, nudge = true, delayMin = 1)
        val run = Running(now() - MINUTE - 20_000, options, clock = context.timebase())
        tracker(run, mic = true).use { engine ->
            val previousInput = input
            engine.tick(run.delayUntil)
            val pcm = ShortArray(1600) { 700 }
            val first = Event(run.delayUntil, EventType.SNORE, confidence = 95)
            input.emit(first.copy(at = first.at - 1), pcm.copyOf())
            input.emit(first, pcm)
            input.emit(first.copy(at = first.at + 15_000), null)
            yield()
            val checkpoint = requireNotNull(store.checkpoint())
            assertEquals(listOf(EventType.START, EventType.SNORE, EventType.SNORE, EventType.NUDGE),
                checkpoint.events.map { it.type })
            val clip = requireNotNull(checkpoint.events[1].clip)
            Wav.read(store.clip(clip)) { saved ->
                assertEquals(3244, saved.size)
                assertEquals(700, (saved[44].toInt() and 255) + saved[45] * 256)
            }
            assertTrue(pcm.all { it.toInt() == 0 })
            assertEquals(95, checkpoint.events[1].confidence)
            assertEquals(1, engine.tick(engine.time()).clipCount)
            engine.pause(engine.time())
            assertFalse(previousInput.running)
            previousInput.emit(Event(engine.time(), EventType.BABY), ShortArray(32))
            engine.pause(engine.time())
            assertNotSame(input, previousInput)
            previousInput.emit(Event(engine.time(), EventType.COUGH), ShortArray(32))
            input.emit(Event(engine.time(), EventType.TALK), null)
            yield()
            val entry = requireNotNull(engine.finish(false, engine.time()))
            assertEquals(1, entry.night.clipCount)
            assertEquals(1, entry.events.count { it.type == EventType.TALK })
            assertFalse(entry.events.any { it.type == EventType.COUGH || it.type == EventType.BABY })
            assertEquals(entry, store.session(run.id))
            store.delete(run.id, entry)
            assertEquals(before, files)
        }
    }

    @Test fun delayedDetectionsKeepTheirOriginalTimesButCannotTriggerANudge() = runBlocking {
        val before = now()
        val options = Preferences(noise = true, nudge = true)
        val run = Running(before - 90_000, options, clock = context.timebase())
        tracker(run, mic = true).use { engine ->
            fun snore(at: Long) = input.emit(Event(at, EventType.SNORE, confidence = 95), null)
            snore(before - 50_000)
            snore(before - 2000)
            yield()
            assertFalse(requireNotNull(store.checkpoint()).events.any { it.type == EventType.NUDGE })
            engine.tick(before - 45_000)
            snore(before - 20_000)
            yield()
            val events = requireNotNull(store.checkpoint()).events
            assertFalse(events.any { it.type == EventType.NUDGE })
            assertEquals(listOf(-50_000L, -2000L, -20_000L),
                events.filter { it.type == EventType.SNORE }.map { it.at - before })
            assertNull(engine.finish(true, engine.time()))
        }
    }

    @Test fun aRecordingStartedBeforeTheSettlingResetCannotReachTheJournal() = runBlocking {
        val before = files
        val options = Preferences(noise = true, clips = true, delayMin = 1)
        val run = Running(now() - 80_000, options, clock = context.timebase())
        tracker(run, mic = true).use { engine ->
            engine.tick(run.start + 30_000)
            val old = ShortArray(1600) { 9100 }
            val queued = ShortArray(1600) { 4400 }
            // The microphone worker may reach the deadline before the tracker resets its filters.
            input.emit(Event(run.delayUntil, EventType.TALK), old)
            yield()
            input.emit(Event(run.delayUntil, EventType.DOOR), queued)
            engine.tick(run.delayUntil)
            val fresh = ShortArray(1600) { 1700 }
            input.emit(Event(run.delayUntil + 1000, EventType.COUGH), fresh)
            yield()
            assertTrue(listOf(old, queued, fresh).all { clip -> clip.all { it.toInt() == 0 } })
            val snapshot = requireNotNull(store.checkpoint())
            assertEquals(listOf(EventType.START, EventType.COUGH), snapshot.events.map { it.type })
            assertEquals(setOf(snapshot.events.last().clip + ".wav"), files - before)
            assertNull(engine.finish(true, engine.time()))
            assertEquals(before, files)
        }
    }

    @Test fun aQueuedClipSurvivesAnOrdinaryUpdateButCannotCrossATrackingGap() = runBlocking {
        val before = files
        val run = Running(now() - 2 * MINUTE, Preferences(noise = true, clips = true), clock = context.timebase())
        tracker(run, mic = true).use { engine ->
            val first = ShortArray(1600) { 3000 }
            input.emit(Event(run.start + 29_000, EventType.TALK), first)
            engine.tick(run.start + 30_000)
            yield()
            val queued = ShortArray(1600) { 5000 }
            val reset = run.start + 90_001
            input.emit(Event(reset, EventType.DOOR), queued)
            engine.tick(reset)
            input.emit(Event(reset, EventType.COUGH), null)
            yield()
            val events = requireNotNull(store.checkpoint()).events
            assertEquals(listOf(EventType.START, EventType.TALK, EventType.GAP, EventType.COUGH), events.map { it.type })
            assertEquals(setOf(requireNotNull(events[1].clip) + ".wav"), files - before)
            assertTrue(first.all { it.toInt() == 0 })
            assertTrue(queued.all { it.toInt() == 0 })
            assertNull(engine.finish(true, engine.time()))
            assertEquals(before, files)
        }
    }

    @Test fun aSilencedMicrophoneInvalidatesQueuedClipsWithoutResettingPhoneMotion() = runBlocking {
        val before = files
        val run = Running(now() - MINUTE, Preferences(noise = true, clips = true, sonar = true), clock = context.timebase())
        tracker(run, mic = true).use { engine ->
            input.movement(false, 300)
            input.window.noise(-33, false)
            val queued = ShortArray(1600) { 3000 }
            input.emit(Event(run.start + 29_000, EventType.TALK), queued)
            input.window.loseMicrophone("Silenced", sonar = true)
            yield()
            val live = engine.tick(run.start + 30_000)
            assertTrue(queued.all { it.toInt() == 0 })
            assertEquals("Silenced", live.signals.micStatus)
            assertNull(live.signals.db)
            assertEquals(0, live.clipCount)
            assertEquals(before, files)
            val stored = requireNotNull(store.checkpoint())
            assertEquals(listOf(EventType.START), stored.events.map { it.type })
            assertEquals(-33, stored.samples.single().db)
            assertEquals(0, stored.samples.single().movement)
            assertEquals(Phase.QUIET, stored.samples.single().phase)
            assertNull(engine.finish(true, engine.time()))
        }
    }

    @Test fun aDisabledOrDeniedMicrophoneCannotSaveInjectedAudio() = runBlocking {
        val before = files
        val original = Preferences(sonar = true, noise = true, clips = true, nudge = true)
        val denied = Running(now() - MINUTE, original, clock = context.timebase())
        tracker(denied).use { engine ->
            assertTrue(input.prefs.motion)
            assertFalse(input.prefs.usesMic || input.prefs.clips || input.prefs.nudge)
            input.emit(Event(engine.time(), EventType.BABY), ShortArray(32))
            yield()
            assertEquals("Microphone off for this session", engine.tick(denied.start + MINUTE).signals.micStatus)
            assertEquals(listOf(EventType.START), requireNotNull(store.checkpoint()).events.map { it.type })
            assertNull(engine.finish(true, engine.time()))
        }
        val noClips = denied.copy(prefs = original.copy(clips = false))
        tracker(noClips, mic = true).use { engine ->
            input.emit(Event(engine.time(), EventType.COUGH), ShortArray(32))
            yield()
            val entry = requireNotNull(engine.finish(false, engine.time()))
            assertEquals(1, entry.events.count { it.type == EventType.COUGH })
            assertEquals(0, entry.night.clipCount)
            assertEquals(before, files)
        }
    }

    @Test fun aFailedCheckpointRemovesTheWaveFileAndLaterDetectionsStillWork() = runBlocking {
        val before = files
        val run = Running(now() - MINUTE, Preferences(noise = true, clips = true), clock = context.timebase())
        tracker(run, mic = true).use { engine ->
            val db = store.writableDatabase
            db.execSQL("CREATE TEMP TRIGGER fail_clip BEFORE INSERT ON live WHEN NEW.type='e' " +
                "BEGIN SELECT RAISE(ABORT, 'clip failure'); END")
            try {
                input.emit(Event(engine.time(), EventType.DOOR), ShortArray(160))
                yield()
                assertEquals(before, files)
                assertEquals(1, requireNotNull(store.checkpoint()).events.size)
            } finally { db.execSQL("DROP TRIGGER fail_clip") }
            val live = engine.tick(engine.time())
            assertEquals(0, live.clipCount)
            assertEquals("Couldn’t save a sound. Check free space.", live.error)
            input.emit(Event(engine.time(), EventType.DOOR), ShortArray(160))
            yield()
            assertEquals(1, engine.tick(engine.time()).clipCount)
            assertEquals(1, (files - before).size)
            assertNull(engine.finish(true, engine.time()))
            assertEquals(before, files)
        }
    }

    @Test fun shuttingDownBeforeQueuedSoundWorkStartsStillErasesItsPcm() {
        val before = files
        val run = Running(now() - MINUTE, Preferences(noise = true, clips = true), clock = context.timebase())
        val dispatcher = StandardTestDispatcher()
        val job = Job()
        CoroutineScope(job + dispatcher).tracker(run, mic = true).use { engine ->
            val pending = ShortArray(1600) { 730 }
            val late = ShortArray(1600) { -12 }
            val event = Event(engine.time(), EventType.TALK)
            input.emit(event, pending)
            assertEquals(730, pending[0].toInt())
            job.cancel()
            input.emit(event, late)
            dispatcher.scheduler.advanceUntilIdle()
            assertTrue(job.isCompleted)
            assertTrue("Queued audio was retained", pending.all { it.toInt() == 0 })
            assertTrue("Late audio was retained", late.all { it.toInt() == 0 })
            assertEquals(listOf(EventType.START), requireNotNull(store.checkpoint()).events.map { it.type })
            assertNull(engine.finish(true, engine.time()))
            assertEquals(before, files)
        }
    }

    @Test fun aPowerNapAdvancesItsOwnDeadlineOnlyAfterTwoMinutesOfRest() = runBlocking {
        val at = now()
        val nap = NapSettings(20, true, 5)
        val alarm = nap.toAlarm(at - 2 * MINUTE, Preferences())
        val run = Running(at - 2 * MINUTE, Preferences(), napMin = 20, napAlarmId = alarm.id,
            powerNap = true, clock = context.timebase())
        tracker(run, alarm = alarm, rest = 1).use { engine ->
            assertEquals(run.start + 40 * MINUTE, clock.book.planned?.at)
            input.movement(false)
            val live = engine.tick(at)
            assertTrue(engine.run.powerAdjusted)
            assertTrue(requireNotNull(store.checkpoint()).run.powerAdjusted)
            assertEquals(Phase.QUIET, live.recent.last().phase)
            assertEquals(run.start + 25 * MINUTE, clock.book.planned?.at)
            val entry = requireNotNull(engine.finish(false, at))
            assertTrue(entry.night.nap)
            assertEquals(120, entry.night.sleepSec)
            assertNull(clock.book.planned)
        }
    }

    @Test fun missingMotionLeavesAGapAndPreventsEarlyNapAndDreamCues() = runBlocking {
        val at = now()
        val options = Preferences(lucidMin = 1)
        val alarm = NapSettings(20, true).toAlarm(at - 2 * MINUTE, options)
        val run = Running(at - 2 * MINUTE, options, napMin = 20, napAlarmId = alarm.id,
            powerNap = true, clock = context.timebase())
        tracker(run, alarm = alarm, rest = 1).use { engine ->
            input.movement(false, 10)
            val live = engine.tick(at)
            assertFalse(engine.run.powerAdjusted)
            val last = live.recent.last()
            assertEquals(Phase.UNKNOWN, last.phase)
            assertEquals(0, last.movement)
            assertEquals(setOf(SignalMetric.MOVE), last.sparse)
            assertEquals(alarm.fixed, clock.book.planned?.at)
            val saved = requireNotNull(engine.finish(false, at))
            assertEquals(60, saved.night.unknownSec)
            assertTrue(saved.events.none { it.type == EventType.DREAM })
        }
    }

    @Test fun anOvernightCueRequiresMeasuredRestAndLeavesAnEvent() = runBlocking {
        val at = now()
        val options = Preferences(lucidMin = 1, cues = CueSettings(dream = Cue(CueMode.VIBRATE, 1)))
        val run = Running(at - 2 * MINUTE, options, clock = context.timebase())
        tracker(run, rest = 1).use { engine ->
            input.movement(false)
            val live = engine.tick(at)
            yield()
            val dream = live.markers.single { it.type == EventType.DREAM }
            assertEquals(at, dream.at)
            assertEquals("Requested vibration · 1×", dream.note)
            val saved = requireNotNull(engine.finish(false, at))
            assertTrue(dream in saved.events)
            assertEquals(120, saved.night.sleepSec)
        }
    }

    @Test fun aGoalAlarmRingsInsideTheWindowAfterMeasuredSleepAndMovement() = runBlocking {
        val at = now()
        val options = Preferences(goalMin = 60, alarmDefaults = Alarm(id = "defaults", tone = Tone.SILENT))
        val start = at - 61 * MINUTE
        val alarm = options.goalAlarm().toAlarm(start, options)
        val run = Running(start, options, goalAlarmId = alarm.id, clock = context.timebase())
        tracker(run, alarm = alarm, rest = 60).use { engine ->
            assertEquals(at + 19 * MINUTE, clock.book.planned?.at)
            input.movement(true)
            assertEquals(Phase.AWAKE, engine.tick(at).recent.last().phase)
            ui.waitUntil(10_000) { AlarmService.active.value != null }
            val ringing = requireNotNull(AlarmService.active.value)
            assertTrue(ringing.smart)
            assertEquals(alarm.id, ringing.due.alarm.id)
            assertNull(clock.book.planned)
            AlarmService.respond(context, ringing, false)
            ui.waitUntil(10_000) { AlarmService.active.value == null }
            assertEquals(3600, requireNotNull(engine.finish(false, at)).night.sleepSec)
        }
    }
}
