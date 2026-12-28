package com.seemantgeolabs.xpsleep.core

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class RestEvidenceTest {
    private val start = 1_750_000_000_000L
    private val run = Running(start, Preferences(), zone = "UTC")
    private val alarm = Due(Alarm(smartMin = 30), start + 30 * MINUTE)

    private fun samples(vararg phases: Phase) = phases.mapIndexed { i, phase ->
        Sample(start + i * 30_000L, 30, phase)
    }

    private fun List<Sample>.finish() = Analysis.finish(run, last().at + last().seconds * 1000L, this, emptyList())
    private fun List<Sample>.wakes() = Analysis.smartWake(alarm, last().at + last().seconds * 1000L, this)

    @Test fun movementAloneCannotRestartSleepAfterAnInterruption() {
        for (gap in listOf(Phase.AWAKE, Phase.UNKNOWN, Phase.PAUSED)) {
            val sequence = samples(Phase.QUIET, Phase.MOVING, gap, Phase.MOVING, Phase.MOVING, Phase.MOVING, Phase.AWAKE)
            val night = sequence.finish().night
            val review = NightReview(sequence)
            assertEquals(60, night.sleepSec)
            assertEquals(if (gap == Phase.AWAKE) 1 else 0, night.awakeCount)
            assertEquals(if (gap == Phase.UNKNOWN) 30 else 0, night.unknownSec)
            assertEquals(start + MINUTE, review.lastRest)
            assertEquals(0, review.awakeBetween)
            assertEquals(RestStretch(start, start + MINUTE, 60), review.longest)
            val later = sequence + Sample(start + 210_000L, 30, Phase.STILL)
            assertEquals(90, Analysis.estimatedSeconds(later))
            assertEquals(if (gap == Phase.AWAKE) 60 else 30, NightReview(later).awakeBetween)
        }
    }

    @Test fun movementBeforeRestDoesNotCountAsAnAwakeningOrContributeToTheSleepGoal() {
        val sequence = samples(Phase.MOVING, Phase.AWAKE, Phase.MOVING, Phase.STILL, Phase.MOVING, Phase.AWAKE)
        val night = sequence.finish().night
        assertEquals(90, night.latencySec)
        assertEquals(60, night.sleepSec)
        assertEquals(1, night.awakeCount)
        val noRest = sequence.take(3).finish().night
        assertEquals(0, noRest.sleepSec)
        assertEquals(0, noRest.awakeCount)
        assertNull(noRest.latencySec)
        for (missing in listOf(Phase.UNKNOWN, Phase.PAUSED)) {
            assertNull(samples(missing).finish().night.awakeCount)
        }
    }

    @Test fun aPauseWithoutActivityEvidenceDoesNotProduceAScoreOrSleepDebt() {
        val pauses = listOf(Phase.PAUSED, Phase.PAUSED, Phase.PAUSED)
        for (last in listOf(Phase.PAUSED, Phase.UNKNOWN)) {
            val entry = samples(*(pauses + last).toTypedArray()).finish().night
            assertEquals(0, entry.sleepSec)
            assertEquals(if (last == Phase.UNKNOWN) 30 else 0, entry.unknownSec)
            assertNull(entry.awakeCount)
            assertNull(entry.efficiency)
            assertNull(entry.score())
            assertFalse(entry.eligible)
            val trends = Trends(listOf(entry), 480, 1, entry.date)
            assertNull(trends.average)
            assertEquals(0, trends.debt)
            assertTrue(trends.logged.isEmpty())
            assertNull(entry.reviewNote(null))
        }
    }

    @Test fun aNapUsesTheSelectedDurationEvenIfTimeIsMissingFromTheTimeline() {
        val run = run.copy(napMin = 20)
        val end = start + 20 * MINUTE
        val observed = Analysis.finish(run, end, samples(Phase.MOVING, Phase.STILL), emptyList()).night
        assertTrue(observed.nap)
        assertEquals(20, observed.goalMin)
        assertEquals(30, observed.sleepSec)
        assertEquals(1140, observed.unknownSec)
        assertNull(observed.score())
        assertFalse(observed.eligible)
        val blank = Analysis.finish(run, end, emptyList(), emptyList()).night
        assertFalse(blank.hasSleepEstimate)
        assertEquals(blank.totalSec, blank.unknownSec)
        assertEquals(0, Trends(listOf(blank), 480, 1, blank.date).debt)
    }

    @Test fun zeroRestIsAValidResultWhenThereIsEvidence() {
        val observed = samples(Phase.AWAKE, Phase.AWAKE, Phase.MOVING).finish().night
        assertEquals(0, observed.awakeCount)
        val entered = observed.copy(source = Source.MANUAL, awakeCount = null)
        val confirmed = entered.copy(source = Source.TIMER)
        for (entry in listOf(observed, entered, confirmed)) {
            assertEquals(0, entry.efficiency)
            assertEquals(0, entry.score())
            assertTrue(entry.eligible)
            assertEquals(480, Trends(listOf(entry), 480, 1, entry.date).debt)
        }
        val legacy = observed.copy(awakeCount = null, sleepSec = 60)
        assertTrue(legacy.eligible)
        assertEquals(67, legacy.efficiency)
        assertEquals(20, legacy.score())
    }

    @Test fun onlyAnExistingTimelineCanContradictALegacyZero() {
        val missing = samples(Phase.PAUSED, Phase.UNKNOWN, Phase.PAUSED).finish()
        val old = missing.copy(night = missing.night.copy(awakeCount = 0, note = "Kept", ratedZero = true))
        val updated = old.withRestEvidence()
        assertEquals(old.copy(night = old.night.copy(awakeCount = null)), updated)
        assertFalse(updated.night.eligible)
        assertSame(updated, updated.withRestEvidence())
        val measured = samples(Phase.AWAKE, Phase.PAUSED, Phase.UNKNOWN).finish()
        val counted = measured.copy(night = measured.night.copy(awakeCount = 1))
        val summary = Session(old.night)
        val manual = old.copy(night = old.night.copy(source = Source.MANUAL))
        val nonzero = samples(Phase.PAUSED, Phase.QUIET, Phase.UNKNOWN).finish()
        for (preserved in listOf(measured, counted, summary, manual, nonzero)) {
            assertSame(preserved, preserved.withRestEvidence())
            assertTrue(preserved.night.eligible)
        }
        val archive = ByteArrayOutputStream()
        val info = BackupInfo(records = 1, preferences = run.prefs, alarms = emptyList(), audio = false)
        Archive.write(archive, info, sequenceOf(old)) { error("No recordings expected") }
        val cache = Files.createTempDirectory("xp-pauses").toFile()
        try {
            Archive.prepare(archive.toByteArray().inputStream(), cache).use { staged ->
                assertEquals(listOf(updated.night), staged.nights)
                assertEquals(updated, staged.session(updated.night))
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun spreadsheetReadersCanDistinguishUnmeasuredSessionsFromMeasuredZero() {
        val measured = samples(Phase.AWAKE, Phase.MOVING).finish().night
        val missing = samples(Phase.PAUSED, Phase.PAUSED).finish().night
        val timer = run.copy(prefs = run.prefs.copy(timerOnly = true)).timerResult(start + MINUTE, emptyList())
        val entries = listOf(measured, missing, timer.night, timer.withTimerEstimate(1).night)
        val buffer = ByteArrayOutputStream()
        SleepCsv.write(entries, buffer)
        val csv = buffer.toString("UTF-8")
        val lines = csv.trim().lines()
        val column = lines.first().split(',').indexOf("has_sleep_estimate")
        assertTrue(column >= 0)
        assertEquals(listOf("true", "false", "false", "true"),
            lines.drop(1).map { it.split(',')[column].trim('"') })
        fun restore(text: String) = buildList { SleepCsv.read(text.byteInputStream()) { add(it.night) } }
        assertEquals(entries, restore(csv))
        val legacy = lines.joinToString("\n") { line ->
            line.split(',').filterIndexed { i, _ -> i != column }.joinToString(",")
        }
        assertEquals(entries, restore(legacy))
        for (bad in listOf("false", "1", "")) {
            val values = lines[1].split(',').toMutableList()
            values[column] = bad
            assertThrows(IllegalArgumentException::class.java) { restore(lines[0] + "\n" + values.joinToString(",")) }
        }
    }

    @Test fun aMissingIntervalBreaksRestEvenWhenThereIsNoGapMarker() {
        val quiet = Sample(start, 30, Phase.QUIET)
        val motion = Sample(start + 35_000, 30, Phase.MOVING)
        val adjacent = listOf(quiet, motion)
        assertEquals(60, Analysis.estimatedSeconds(adjacent))
        assertEquals(RestStretch(start, start + 65_000, 60), NightReview(adjacent).longest)
        val afterGap = listOf(quiet, motion.copy(at = motion.at + 1))
        assertEquals(30, Analysis.estimatedSeconds(afterGap))
        assertEquals(start + 30_000, NightReview(afterGap).lastRest)
        assertEquals(5, afterGap.finish().night.unknownSec)
        val corrected = Timeline.correct(afterGap.finish(), 1..1, Correction.REST)
        assertEquals(60, corrected.night.sleepSec)
        assertEquals(5, corrected.night.unknownSec)
        assertEquals(afterGap.finish(), Timeline.correct(corrected, 1..1, Correction.RESET))
    }

    @Test fun aSmartAlarmNeedsOneQuietStretchBeforeTheActivity() {
        val quiet = listOf(Phase.STILL, Phase.QUIET, Phase.STILL, Phase.QUIET)
        val activity = listOf(Phase.AWAKE, Phase.MOVING, Phase.MOVING)
        val settled = samples(*(quiet + activity).toTypedArray())
        assertTrue(settled.take(5).wakes())
        assertTrue(samples(*(quiet + activity.drop(1)).toTypedArray()).wakes())
        assertFalse(samples(*(quiet + Phase.MOVING).toTypedArray()).wakes())
        assertFalse(samples(*quiet.toTypedArray()).wakes())
        for (breakPhase in listOf(Phase.MOVING, Phase.AWAKE, Phase.UNKNOWN, Phase.PAUSED)) {
            val scattered = quiet.take(2) + breakPhase + quiet.drop(2)
            assertFalse(samples(*(scattered + Phase.AWAKE).toTypedArray()).wakes())
            assertFalse(samples(*(scattered + activity.drop(1)).toTypedArray()).wakes())
        }
    }

    @Test fun shortMovementBurstsCannotReplaceAMinuteOfSustainedMovement() {
        val resting = samples(Phase.STILL, Phase.STILL, Phase.QUIET, Phase.QUIET)
        val moving = Sample(start + 2 * MINUTE, 30, Phase.MOVING)
        val last = moving.copy(at = moving.at + 30_000)
        assertFalse((resting + moving + last.copy(seconds = 29)).wakes())
        assertTrue((resting + moving + last).wakes())
        assertTrue((resting + moving + last.copy(phase = Phase.AWAKE)).wakes())
        assertFalse((resting.drop(1) + moving + last).wakes())
        assertFalse((resting + moving.copy(seconds = 60)).wakes())
    }

    @Test fun intermittentMotionCannotCompleteTheGoalBeforeTheSmartWindow() {
        val early = samples(Phase.QUIET, Phase.PAUSED, Phase.MOVING, Phase.MOVING)
        val beforeWake = samples(Phase.QUIET, Phase.QUIET, Phase.STILL, Phase.STILL, Phase.AWAKE)
            .map { it.copy(at = it.at + 2 * MINUTE) }
        val sequence = early + beforeWake
        val due = alarm.copy(alarm = alarm.alarm.copy(options = WakeOptions(goalFirst = true)))
        val now = sequence.last().at + 30_000
        assertEquals(150, Analysis.estimatedSeconds(sequence))
        assertTrue(Analysis.smartWake(due, now, sequence, 2))
        assertFalse(Analysis.smartWake(due, now, sequence, 3))
        assertFalse(Analysis.smartWake(due.copy(alarm = due.alarm.copy(smartMin = 0)), now, sequence, 2))
    }

    @Test fun quietBeforeActivityUsesMeasuredSecondsAndStopsAtTheNearestBreak() {
        val before = samples(Phase.STILL, Phase.QUIET, Phase.QUIET, Phase.QUIET, Phase.AWAKE)
        assertTrue(before.wakes())
        assertFalse((listOf(before.first().copy(seconds = 29)) + before.drop(1)).wakes())
        assertFalse((before + Sample(start + 150_000, 30, Phase.MOVING)).wakes())
        val restless = List(6) { i -> Sample(start + i * 30_000, 30, Phase.MOVING, movement = 1) }
        val next = Sample(start + 3 * MINUTE, 30, Phase.UNKNOWN, movement = 0)
        assertEquals(Phase.QUIET, Analysis.classify(next, restless, run.prefs).phase)
        assertEquals(Phase.STILL, Analysis.classify(next, restless.map { it.copy(phase = Phase.QUIET) }, run.prefs).phase)
    }
}
