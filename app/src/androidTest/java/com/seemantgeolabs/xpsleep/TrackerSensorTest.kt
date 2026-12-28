package com.seemantgeolabs.xpsleep

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.seemantgeolabs.xpsleep.alarms.AlarmService
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.timebase
import com.seemantgeolabs.xpsleep.sensors.*
import com.seemantgeolabs.xpsleep.tracking.Tracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Feed known observations through the same accumulator, tracker, SQLite journal and alarm scheduler. */
@RunWith(AndroidJUnit4::class)
class TrackerSensorTest : TrackingFixture() {
    private class Input(val prefs: Preferences, val emit: (Event, ShortArray?) -> Unit) : SensorSource {
        override val window = SensorWindow()
        var running = false
        override fun start() { running = true }
        override fun close() { running = false }

        fun movement(active: Boolean, count: Int = 600) {
            check(running)
            val from = SystemClock.elapsedRealtime() - 60_000
            repeat(count) {
                val x = if (active && it % 2 == 1) 1.2 else 0.0
                window.acceleration(x, 0.0, 9.8, from + it * 100)
            }
        }
    }

    private lateinit var input: Input
    private val files get() = File(context.filesDir, "clips").list().orEmpty().toSet()

    private fun CoroutineScope.tracker(run: Running, mic: Boolean = false, alarm: Alarm? = null, rest: Int = 0): Tracker {
        store.begin(run, alarm)
        repeat(rest) {
            store.append(run, Sample(run.start + it * MINUTE, 60, Phase.QUIET, movement = 0))
        }
        val cp = requireNotNull(store.checkpoint())
        return Tracker(context, this, cp, mic) { prefs, _, emit ->
            Input(prefs, emit).also { input = it }
        }.also { it.start(false) }
    }

    @Test fun consentControlsRecordingsAndLateCallbacksCannotCrossAPause() = runBlocking {
        val before = files
        val options = Preferences(noise = true, clips = true, nudge = true, delayMin = 1)
        val run = Running(now() - 2 * MINUTE, options, clock = context.timebase())
        tracker(run, mic = true).use { engine ->
            val previousInput = input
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
            val saved = Wav.read(store.clip(clip))
            assertEquals(3244, saved.size)
            assertEquals(700, (saved[44].toInt() and 255) + saved[45] * 256)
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

    @Test fun aDisabledOrDeniedMicrophoneCannotSaveInjectedAudio() = runBlocking {
        val before = files
        val original = Preferences(sonar = true, noise = true, clips = true, nudge = true)
        val denied = Running(now() - MINUTE, original, clock = context.timebase())
        tracker(denied).use { engine ->
            assertTrue(input.prefs.motion)
            assertFalse(input.prefs.usesMic || input.prefs.clips || input.prefs.nudge)
            input.emit(Event(engine.time(), EventType.BABY), ShortArray(32))
            yield()
            assertEquals("Microphone off for this session", engine.tick(engine.time()).signals.micStatus)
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
