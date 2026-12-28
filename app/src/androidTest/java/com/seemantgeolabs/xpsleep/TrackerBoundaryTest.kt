package com.seemantgeolabs.xpsleep

import android.app.AlarmManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.tracking.Tracker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackerBoundaryTest : TrackerFixture() {
    private val options = Preferences(awake = AwakeSettings(snooze = true, markerMin = 1))

    private fun interruptEarlyWake(interrupt: (Tracker, Long) -> Unit) = runBlocking {
        val at = now()
        val start = at - 61 * MINUTE
        val prefs = options.copy(goalMin = 60, batteryReserve = 10, alarmDefaults = Alarm(tone = Tone.SILENT))
        val alarm = prefs.goalAlarm().toAlarm(start, prefs)
        val run = Running(start, prefs, goalAlarmId = alarm.id, clock = context.timebase())
        tracker(run, alarm = alarm, rest = 60).use { engine ->
            val due = requireNotNull(clock.book.planned)
            input.movement(true)
            try {
                instrument.runOnMainSync {
                    val readings = engine.tick(at).recent
                    assertTrue(Analysis.smartWake(due, at, readings, prefs.goalMin))
                    assertTrue(clock.book.ringing.isEmpty())
                    interrupt(engine, at)
                    assertFalse(input.running)
                }
            } finally {
                // Drain queued service starts before teardown looks for alarms to dismiss.
                instrument.waitForIdleSync()
            }
            assertNull(withTimeoutOrNull(1500) { AlarmService.active.first { it != null } })
            assertEquals(due, clock.book.armed)
            assertEquals(due.at, context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime)
            assertTrue(clock.book.ringing.isEmpty())
        }
    }

    @Test fun endingTheSessionInvalidatesAQueuedEarlyWake() = interruptEarlyWake { engine, at ->
        assertNull(engine.finish(true, at))
    }

    @Test fun pausingInvalidatesAQueuedEarlyWake() = interruptEarlyWake { engine, at ->
        assertTrue(engine.pause(at))
    }

    @Test fun batteryReserveInvalidatesAQueuedEarlyWake() = interruptEarlyWake { engine, _ ->
        engine.updateBattery(Battery(10, false))
        assertTrue(engine.run.savingPower)
    }

    @Test fun theFinishLimitCannotHideAStallAndBackdateTheLastMinuteOfReadings() = runBlocking {
        val run = Running(now() - 65 * MINUTE, options.copy(endRule = EndRule(60)), clock = context.timebase())
        val limit = run.start + HOUR
        tracker(run, rest = 59).use { engine ->
            input.movement(false)
            val delayed = limit + 1
            assertTrue(engine.shouldFinish(delayed))
            val saved = requireNotNull(engine.finish(false, delayed))
            assertEquals(limit, saved.night.end)
            assertEquals(59, saved.samples.size)
            assertEquals(59 * 60, saved.night.sleepSec)
            assertEquals(60, saved.night.unknownSec)
            assertEquals(limit, saved.events.single { it.type == EventType.GAP }.at)
            assertEquals(limit, saved.events.last().at)
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun aLateAutomaticFinishDropsMixedReadingsButRetainsAnExplicitAwakeMarker() = runBlocking {
        val run = Running(now() - 61 * MINUTE, options.copy(endRule = EndRule(60)), clock = context.timebase())
        val limit = run.start + HOUR
        tracker(run, rest = 59).use { engine ->
            input.movement(false, 300)
            engine.mark(EventType.WAKE, limit - 30_000)
            input.movement(true, 310)
            input.window.pulse(HeartReading(80, oxygen = 95))
            val saved = requireNotNull(engine.finish(false, limit + 1000))
            assertEquals(limit, saved.night.end)
            assertEquals(0, saved.night.unknownSec)
            assertEquals(3570, saved.night.sleepSec)
            assertEquals(1, saved.night.awakeCount)
            assertEquals(Sample(limit - 30_000, 30, Phase.AWAKE, awakeCause = AwakeCause.MARKER), saved.samples.last())
            assertNull(saved.night.avgBpm)
            assertNull(saved.night.avgOxygen)
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun theFinalReadingCanStillBeSavedWithinTheLastSecondOfTheFinishLimit() = runBlocking {
        val run = Running(now() - 61 * MINUTE, options.copy(endRule = EndRule(60)), clock = context.timebase())
        val limit = run.start + HOUR
        tracker(run, rest = 59).use { engine ->
            input.movement(false, 300)
            engine.tick(limit - 30_000)
            input.movement(false, 309)
            val saved = requireNotNull(engine.finish(false, limit + 999))
            assertEquals(limit, saved.night.end)
            assertEquals(3600, saved.night.sleepSec)
            assertEquals(0, saved.night.unknownSec)
            assertEquals(Sample(limit - 30_000, 30, Phase.STILL, movement = 0), saved.samples.last())
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun finishingLateWithoutAMarkerLeavesTheMixedIntervalUnmeasured() = runBlocking {
        val run = Running(now() - 61 * MINUTE, options.copy(endRule = EndRule(60)), clock = context.timebase())
        val limit = run.start + HOUR
        tracker(run, rest = 59).use { engine ->
            input.movement(false, 300)
            engine.tick(limit - 30_000)
            input.movement(true, 500)
            val saved = requireNotNull(engine.finish(false, limit + 20_000))
            assertEquals(limit, saved.night.end)
            assertEquals(3570, saved.night.sleepSec)
            assertEquals(30, saved.night.unknownSec)
            assertEquals(Sample(limit - 30_000, 30, Phase.UNKNOWN), saved.samples.last())
            assertEquals(0, saved.night.awakeCount)
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun aClipCompletingAfterAutomaticFinishCannotSaveAudioOrTriggerACue() = runBlocking {
        val settings = options.copy(endRule = EndRule(60), noise = true, clips = true, nudge = true)
        val run = Running(now() - HOUR - 1500, settings, clock = context.timebase())
        val limit = run.start + HOUR
        tracker(run, mic = true, rest = 59).use { engine ->
            input.movement(false, 300)
            engine.tick(limit - 30_000)
            val raw = ShortArray(1600) { 400 }
            input.emit(Event(limit - 18_000, EventType.SNORE), null)
            input.emit(Event(limit - 2000, EventType.SNORE), raw)
            input.emit(Event(limit, EventType.BABY), null)
            yield()
            assertTrue(raw.all { it.toInt() == 0 })
            val pending = requireNotNull(store.checkpoint())
            assertTrue(pending.events.none { it.clip != null || it.type == EventType.NUDGE || it.type == EventType.BABY })
            val saved = requireNotNull(engine.finish(false, engine.time()))
            assertEquals(limit, saved.night.end)
            assertEquals(0, saved.night.clipCount)
            assertEquals(listOf(EventType.START, EventType.SNORE, EventType.SNORE, EventType.STOP), saved.events.map { it.type })
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun lateControlsAndABackgroundUpdateCannotRestartSensorsOrAddMarkersPastTheLimit() = runBlocking {
        val run = Running(now() - 61 * MINUTE, options.copy(endRule = EndRule(60)), clock = context.timebase())
        val limit = run.start + HOUR
        tracker(run, rest = 59).use { engine ->
            assertTrue(engine.pause(limit - MINUTE, 5))
            assertFalse(input.running)
            assertFalse(engine.pause(limit))
            assertFalse(engine.checkPause(limit + 4 * MINUTE))
            engine.mark(EventType.WAKE, limit + 1)
            val late = engine.tick(limit + 4 * MINUTE)
            assertTrue(engine.shouldFinish(limit))
            assertTrue(engine.run.paused)
            assertFalse(input.running)
            assertEquals(Sample(limit - MINUTE, 60, Phase.PAUSED), late.recent.last())
            assertEquals(listOf(EventType.START, EventType.PAUSE), late.markers.map { it.type })
            val saved = requireNotNull(engine.finish(false, limit + 4 * MINUTE))
            assertEquals(limit, saved.night.end)
            assertEquals(60, saved.pausedSeconds())
            assertEquals(late.recent, saved.samples)
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun successiveAwakeMarkersKeepTheReasonAndDurationBeforeEachChange() = runBlocking {
        val run = Running(now() - 2 * MINUTE, options, clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(false, 300)
            engine.mark(EventType.WAKE, run.start + 30_000)
            input.movement(false, 100)
            engine.mark(EventType.UNLOCK, run.start + 40_000)
            input.movement(false, 200)
            engine.mark(EventType.SNOOZE, run.start + MINUTE)
            val saved = requireNotNull(store.checkpoint())
            assertEquals(listOf(30, 10, 20), saved.samples.map { it.seconds })
            assertEquals(listOf(null, AwakeCause.MARKER, AwakeCause.UNLOCK), saved.samples.map { it.awakeCause })
            input.movement(false)
            val entry = requireNotNull(engine.finish(false, run.start + 2 * MINUTE))
            assertEquals(AwakeCause.SNOOZE, entry.samples.last().awakeCause)
            assertEquals(90, entry.samples.awakePeriods().single().seconds)
            assertEquals(30, entry.night.sleepSec)
            assertEquals(1, entry.night.awakeCount)
            assertEquals(0, entry.night.unknownSec)
            assertEquals(entry, store.session(run.id))
        }
    }

    @Test fun aLateMarkerCannotMoveTheNextIntervalIntoAnAlreadySavedReading() = runBlocking {
        val run = Running(now() - MINUTE, options, clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(false, 300)
            engine.tick(run.start + 30_000)
            engine.mark(EventType.WAKE, run.start + 20_000)
            input.movement(false, 300)
            val saved = requireNotNull(engine.finish(false, run.start + MINUTE))
            assertEquals(listOf(run.start, run.start + 30_000), saved.samples.map { it.at })
            assertEquals(listOf(30, 30), saved.samples.map { it.seconds })
            assertEquals(Phase.QUIET, saved.samples.first().phase)
            assertEquals(AwakeCause.MARKER, saved.samples.last().awakeCause)
            assertEquals(run.start + 20_000, saved.events.single { it.type == EventType.WAKE }.at)
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun anUnlockDuringSettlingCannotExtendEitherPeriodByAnExtraSample() = runBlocking {
        val run = Running(now() - 100_000, options.copy(delayMin = 1), clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(true, 100)
            engine.mark(EventType.UNLOCK, run.start + 10_000)
            input.movement(false, 300)
            engine.tick(run.start + 40_000)
            input.movement(false, 200)
            engine.tick(run.delayUntil)
            input.movement(false, 100)
            engine.tick(run.delayUntil + 10_000)
            input.movement(false, 300)
            val result = requireNotNull(engine.finish(false, run.delayUntil + 40_000))
            assertEquals(listOf(10, 30, 20, 10, 30), result.samples.map { it.seconds })
            assertEquals(60, NightReview(result.samples).paused)
            assertTrue(result.samples.take(3).all { it.phase == Phase.PAUSED && it.movement == null })
            assertEquals(AwakeCause.UNLOCK, result.samples[3].awakeCause)
            assertEquals(Phase.QUIET, result.samples.last().phase)
            assertEquals(30, result.night.sleepSec)
            assertEquals(0, result.night.unknownSec)
            assertEquals(result, store.session(run.id))
        }
    }

    @Test fun aDelayedUpdateCannotExtendAMarkerOrReuseMotionFromBothSidesOfItsEnd() = runBlocking {
        val run = Running(now() - 110_000, options, clock = context.timebase())
        tracker(run).use { engine ->
            engine.mark(EventType.WAKE, run.start)
            input.movement(false, 400)
            engine.tick(run.start + 40_000)
            input.movement(true, 400)
            val late = engine.tick(run.start + 80_000)
            assertEquals(60, late.recent.awakePeriods().single().seconds)
            assertNull(late.recent.last().movement)
            assertNull(late.signals.movement)
            assertEquals(EventType.GAP, late.markers.last().type)
            input.movement(false, 300)
            val result = requireNotNull(engine.finish(false, run.start + 110_000))
            assertEquals(30, result.night.sleepSec)
            assertEquals(20, result.night.unknownSec)
            assertEquals(run.start + 80_000, result.samples.last().at)
            assertEquals(0, result.samples.last().movement)
            assertEquals(result, store.session(run.id))
        }
    }

    @Test fun aMarkerFromBeforeTheSessionCannotAffectTheJournal() = runBlocking {
        val run = Running(now() - MINUTE, options, clock = context.timebase())
        tracker(run).use { engine ->
            engine.mark(EventType.WAKE, run.start - 1)
            input.movement(false)
            val entry = requireNotNull(engine.finish(false, run.start + MINUTE))
            assertEquals(60, entry.night.sleepSec)
            assertEquals(0, entry.night.unknownSec)
            assertEquals(listOf(EventType.START, EventType.STOP), entry.events.map { it.type })
            assertEquals(Phase.QUIET, entry.samples.single().phase)
            assertEquals(entry, store.session(run.id))
        }
    }

    @Test fun aStalePauseCannotRewindTrackingOrTurnAnOldReadingIntoABreak() = runBlocking {
        val run = Running(now() - MINUTE, options, clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(false, 300)
            engine.tick(run.start + 30_000)
            assertFalse(engine.pause(run.start + 29_999))
            assertTrue(input.running)
            input.movement(false, 300)
            val entry = requireNotNull(engine.finish(false, run.start + MINUTE))
            assertEquals(listOf(30, 30), entry.samples.map { it.seconds })
            assertEquals(60, entry.night.sleepSec)
            assertEquals(listOf(EventType.START, EventType.STOP), entry.events.map { it.type })
        }
    }

    @Test fun aShorterFinalIntervalUsesTheRemainingMarkerTimeAfterAPause() = runBlocking {
        val run = Running(now() - 90_000, options, clock = context.timebase())
        tracker(run).use { engine ->
            engine.mark(EventType.WAKE, run.start)
            input.movement(false, 300)
            assertTrue(engine.pause(run.start + 30_000))
            assertTrue(engine.pause(run.start + 55_000))
            input.movement(false, 50)
            val justEnded = engine.tick(run.start + MINUTE + 999)
            assertEquals(5, justEnded.recent.last().seconds)
            assertEquals(AwakeCause.MARKER, justEnded.recent.last().awakeCause)
            assertEquals(0, justEnded.recent.last().movement)
            input.movement(false, 300)
            val saved = requireNotNull(engine.finish(false, run.start + 90_000))
            assertEquals(listOf(30, 25, 5, 30), saved.samples.map { it.seconds })
            assertEquals(25, saved.pausedSeconds())
            assertEquals(30, saved.night.sleepSec)
            assertEquals(0, saved.night.unknownSec)
            assertFalse(saved.events.any { it.type == EventType.GAP })
        }
    }

    @Test fun aDelayedUnlockCannotShortenTheWaitForAutomaticFinish() = runBlocking {
        val at = now()
        val prefs = options.copy(goalMin = 60, endRule = EndRule(afterWake = true))
        val run = Running(at - 63 * MINUTE, prefs, clock = context.timebase())
        tracker(run, rest = 60).use { engine ->
            input.movement(true)
            engine.mark(EventType.UNLOCK, at - 2 * MINUTE)
            engine.mark(EventType.UNLOCK, at - 3 * MINUTE)
            for (step in 1 downTo 0) {
                input.movement(true)
                engine.tick(at - step * MINUTE)
            }
            assertFalse(engine.shouldFinish(at))
            input.movement(true)
            engine.tick(at + MINUTE)
            assertTrue(engine.shouldFinish(at + MINUTE))
            val saved = requireNotNull(engine.finish(false, at + MINUTE))
            assertEquals(listOf(at - 3 * MINUTE, at - 2 * MINUTE),
                saved.events.filter { it.type == EventType.UNLOCK }.map { it.at })
            assertEquals(listOf(AwakeCause.MOTION, AwakeCause.UNLOCK, AwakeCause.MOTION, AwakeCause.MOTION),
                saved.samples.takeLast(4).map { it.awakeCause })
            assertEquals(0, saved.night.unknownSec)
            assertEquals(1, saved.night.awakeCount)
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun aSubsecondWakeMarkerDoesNotCarryOldMotionIntoTheNextPeriod() = runBlocking {
        val run = Running(now() - MINUTE, options, clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(true, 9)
            engine.mark(EventType.WAKE, run.start + 999)
            assertNull(engine.tick(run.start + 999).signals.movement)
            engine.mark(EventType.UNLOCK, run.start + 999)
            input.movement(false, 300)
            val saved = requireNotNull(engine.finish(false, run.start + 30_999))
            val sample = saved.samples.single()
            assertEquals(run.start + 999, sample.at)
            assertEquals(30, sample.seconds)
            assertEquals(0, sample.movement)
            assertEquals(AwakeCause.UNLOCK, sample.awakeCause)
            assertEquals(listOf(EventType.START, EventType.WAKE, EventType.UNLOCK, EventType.STOP),
                saved.events.map { it.type })
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun aLateTickAfterSettlingCannotAttributeTheCombinedSensorWindowToRest() = runBlocking {
        val run = Running(now() - 105_000, options.copy(delayMin = 1), clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(false, 300)
            engine.tick(run.start + 30_000)
            input.movement(false, 450)
            val expired = engine.tick(run.start + 75_000)
            assertNull(expired.signals.movement)
            assertEquals(60, NightReview(expired.recent).paused)
            assertEquals(run.start + 75_000, expired.markers.single { it.type == EventType.GAP }.at)
            input.movement(false, 300)
            val saved = requireNotNull(engine.finish(false, run.start + 105_000))
            assertEquals(15, saved.night.unknownSec)
            assertEquals(30, saved.night.sleepSec)
            assertEquals(listOf(null, null, 0), saved.samples.map { it.movement })
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun endingSettlingClosesTheOldWindowAndCannotRewindOrRestartIt() = runBlocking {
        val run = Running(now() - MINUTE, options.copy(delayMin = 5), clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(true, 300)
            engine.tick(run.start + 30_000)
            engine.endSettling(run.start + 29_999)
            assertEquals(run.delayUntil, engine.run.delayUntil)
            input.movement(true, 100)
            val ended = run.start + 40_000
            engine.endSettling(ended)
            assertEquals(ended, requireNotNull(store.checkpoint()).run.delayUntil)
            assertNull(input.window.signals().movement)
            input.movement(false, 200)
            engine.endSettling(ended + 5000)
            assertEquals(ended, engine.run.delayUntil)
            val saved = requireNotNull(engine.finish(false, run.start + MINUTE))
            assertEquals(listOf(30, 10, 20), saved.samples.map { it.seconds })
            assertEquals(listOf(Phase.PAUSED, Phase.PAUSED, Phase.QUIET), saved.samples.map { it.phase })
            assertEquals(listOf(null, null, 0), saved.samples.map { it.movement })
            assertEquals(20, saved.night.sleepSec)
            assertEquals(0, saved.night.unknownSec)
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun automaticSettlingStartsWithFreshMotionAndPulseEvenAtARegularTick() = runBlocking {
        val run = Running(now() - 90_000, options.copy(delayMin = 1), clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(true, 300)
            assertNotNull(engine.tick(run.start + 30_000).signals.movement)
            input.movement(true, 300)
            input.window.pulse(HeartReading(100, listOf(600, 620, 600), 95))
            val ended = engine.tick(run.delayUntil)
            assertNull(ended.signals.movement)
            assertNull(ended.signals.bpm)
            assertNull(ended.signals.rmssd)
            assertNull(ended.signals.oxygen)
            assertTrue(input.running)
            input.movement(false, 300)
            val saved = requireNotNull(engine.finish(false, run.start + 90_000))
            assertEquals(listOf(Phase.PAUSED, Phase.PAUSED, Phase.QUIET), saved.samples.map { it.phase })
            assertEquals(0, saved.samples.last().movement)
            assertEquals(30, saved.night.sleepSec)
            assertNull(saved.night.avgBpm)
            assertNull(saved.night.avgOxygen)
            assertEquals(0, saved.night.unknownSec)
            assertEquals(saved, store.session(run.id))
        }
    }

    @Test fun endingSettlingAtThePreviousTickDropsThePrecedingMotionBaseline() = runBlocking {
        val run = Running(now() - MINUTE, options.copy(delayMin = 1), clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(true, 300)
            val boundary = run.start + 30_000
            engine.tick(boundary)
            engine.endSettling(boundary)
            assertEquals(boundary, engine.run.delayUntil)
            input.movement(false, 300)
            val entry = requireNotNull(engine.finish(false, run.start + MINUTE))
            assertEquals(listOf(null, 0), entry.samples.map { it.movement })
            assertEquals(30, entry.night.sleepSec)
            assertEquals(30, entry.night.latencySec)
            assertEquals(entry, store.session(run.id))
        }
    }

    @Test fun endingSettlingBeforeAWholeSecondRemovesTheOldSignalWithoutRoundingUp() = runBlocking {
        val run = Running(now() - MINUTE, options.copy(delayMin = 1), clock = context.timebase())
        tracker(run).use { engine ->
            val at = run.start + 999
            input.movement(true, 9)
            engine.endSettling(at)
            assertNull(input.window.signals().movement)
            assertEquals(at, store.checkpoint()?.run?.delayUntil)
            input.movement(false, 300)
            val result = requireNotNull(engine.finish(false, at + 30_000))
            assertEquals(Sample(at, 30, Phase.QUIET, movement = 0), result.samples.single())
            assertEquals(0, NightReview(result.samples).paused)
            assertEquals(30, result.night.sleepSec)
            assertEquals(0, result.night.unknownSec)
            assertEquals(result, store.session(run.id))
        }
    }

    @Test fun anUpdateLessThanASecondAfterSettlingStillClearsThePreviousWindow() = runBlocking {
        val run = Running(now() - 90_000, options.copy(delayMin = 1), clock = context.timebase())
        tracker(run).use { engine ->
            input.movement(true, 300)
            engine.tick(run.start + 30_000)
            input.movement(true, 309)
            val live = engine.tick(run.delayUntil + 999)
            assertEquals(60, NightReview(live.recent).paused)
            assertNull(live.signals.movement)
            assertEquals(listOf(EventType.START), live.markers.map { it.type })
            input.movement(false, 290)
            val result = requireNotNull(engine.finish(false, run.delayUntil + 30_000))
            assertEquals(Sample(run.delayUntil, 30, Phase.QUIET, movement = 0), result.samples.last())
            assertEquals(30, result.night.sleepSec)
            assertEquals(0, result.night.unknownSec)
            assertEquals(result, store.session(run.id))
        }
    }
}
