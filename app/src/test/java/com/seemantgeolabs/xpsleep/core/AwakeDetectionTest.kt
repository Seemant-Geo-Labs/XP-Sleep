package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class AwakeDetectionTest {
    private val at = 1_790_000_000_000L
    private val usual = AwakeSettings()
    private val raw = Sample(at, 30, Phase.UNKNOWN, movement = 20, bpm = 60, lux = 2, db = -55)
    private val history = (6 downTo 1).map { raw.copy(at = at - it * 30_000, movement = 1, phase = Phase.QUIET) }

    private fun classify(sample: Sample = raw, rules: AwakeSettings = usual, earlier: List<Sample> = history) =
        Analysis.classify(sample, earlier, Preferences(awake = rules)).also { it.checked() }

    @Test fun motionRulesChangeAwakeLabelsWithoutDiscardingActivity() {
        val levels = listOf(Sensitivity.LOW, Sensitivity.NORMAL, Sensitivity.HIGH)
        for ((index, level) in levels.withIndex()) {
            val rules = usual.copy(motion = level)
            val single = listOf(98, 82, 65)[index]
            val two = listOf(65, 45, 30)[index]
            val prior = history.map { it.copy(movement = two) }
            val sample = raw.copy(movement = two)
            assertEquals(AwakeCause.MOTION, classify(raw.copy(movement = single), rules).awakeCause)
            assertNull(classify(raw.copy(movement = single - 1), rules).awakeCause)
            assertEquals(AwakeCause.MOTION, classify(sample, rules, prior).awakeCause)
            assertNull(classify(sample.copy(movement = two - 1), rules, prior).awakeCause)
            assertNull(classify(sample, rules, history.map { it.copy(movement = two - 1) }).awakeCause)
            val pulse = listOf(16, 10, 7)[index] + 60
            val both = rules.copy(pulse = level)
            assertEquals(AwakeCause.BOTH, classify(sample.copy(bpm = pulse), both).awakeCause)
            assertNull(classify(sample.copy(bpm = pulse - 1), both).awakeCause)
        }
        val off = usual.copy(motion = Sensitivity.OFF, pulse = Sensitivity.OFF)
        val result = classify(raw.copy(movement = 100, bpm = 130), off, history.map { it.copy(movement = 100) })
        assertEquals(100, result.movement)
        assertEquals(Phase.MOVING, result.phase)
        assertNull(result.awakeCause)
        assertEquals(Phase.UNKNOWN, classify(raw.copy(movement = null, bpm = null, db = -5, lux = 200)).phase)
    }

    @Test fun pulseMustStayElevatedAboveTheRecentMedianForTwoReadings() {
        val baseline = history.takeLast(3).map { it.copy(bpm = 100) }
        fun pulse(bpm: Int) = raw.copy(movement = null, bpm = bpm)
        fun peak(bpm: Int) = history.last().copy(bpm = bpm)
        val earlier = baseline.map { it.copy(at = it.at - 30_000) }
        val limits = mapOf(Sensitivity.HIGH to 115, Sensitivity.NORMAL to 122, Sensitivity.LOW to 130)
        for ((level, value) in limits) {
            val rules = usual.copy(pulse = level)
            val prior = earlier + peak(value)
            assertEquals(AwakeCause.PULSE, classify(pulse(value), rules, prior).awakeCause)
            assertNull(classify(pulse(value - 1), rules, prior).awakeCause)
            assertNull(classify(pulse(value), rules, earlier + peak(value - 1)).awakeCause)
            assertNull(classify(pulse(value), rules, prior.drop(1)).awakeCause)
            assertNull(classify(pulse(value), rules, earlier + peak(value).copy(bpm = null)).awakeCause)
            assertNull(classify(pulse(value), rules, prior.mapIndexed { i, s -> if (i == 1) s.copy(bpm = null) else s }).awakeCause)
            assertNull(classify(pulse(value), rules, prior.mapIndexed { i, s -> if (i == 2) s.copy(phase = Phase.UNKNOWN) else s }).awakeCause)
            assertNull(classify(pulse(value), rules.copy(pulse = Sensitivity.OFF), prior).awakeCause)
        }
        val prior = earlier.mapIndexed { i, s -> if (i == 0) s.copy(bpm = 150) else s } + peak(122)
        assertEquals(AwakeCause.PULSE, classify(pulse(122), usual, prior).awakeCause)
    }

    @Test fun aReturningHeartSignalCannotUseAnOldBaselineAcrossMissingOrSparsePulse() {
        val moving = raw.copy(movement = 45, bpm = 80)
        val quiet = moving.copy(movement = 0)
        assertEquals(AwakeCause.BOTH, classify(moving).awakeCause)
        assertEquals(Phase.MOVING, classify(quiet).phase)
        val missing = history.last().copy(bpm = null)
        val sparse = history.last().copy(sparse = setOf(SignalMetric.HEART))
        for (breakPoint in listOf(missing, sparse)) {
            val before = history.takeLast(4).dropLast(1) + breakPoint
            assertEquals(Phase.MOVING, classify(moving, earlier = before).phase)
            assertNull(classify(moving, earlier = before).awakeCause)
            assertEquals(Phase.QUIET, classify(quiet, earlier = before).phase)
            val recent = before.dropLast(2) + breakPoint.copy(at = at - MINUTE) + history.last().copy(bpm = 79)
            assertNull(classify(moving, earlier = recent).awakeCause)
            assertEquals(Phase.QUIET, classify(quiet, earlier = recent).phase)
            assertEquals(AwakeCause.BOTH, classify(moving.copy(bpm = 89), earlier = recent).awakeCause)
        }
    }

    @Test fun sustainedMovementUsesTheSameSensitivityForEachInterval() {
        val settings = usual.copy(light = Sensitivity.LOW, motion = Sensitivity.NORMAL,
            sound = Sensitivity.HIGH, pulse = Sensitivity.OFF)
        val prefs = Preferences(sensitivity = 100, awake = settings)
        assertEquals(prefs, json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked())
        val moving = raw.copy(movement = 32)
        val prior = history.last().copy(movement = 32)
        assertEquals(AwakeCause.MOTION, Analysis.classify(moving, listOf(prior), prefs).awakeCause)
        assertNull(Analysis.classify(moving, listOf(prior.copy(movement = 31)), prefs).awakeCause)
        assertNull(Analysis.classify(moving.copy(movement = 31), listOf(prior), prefs).awakeCause)
        assertNull(Analysis.classify(moving, listOf(prior), prefs.copy(sensitivity = 50)).awakeCause)
        assertNull(Analysis.classify(moving, listOf(prior.copy(sparse = setOf(SignalMetric.MOVE))), prefs).awakeCause)
        assertNull(Analysis.classify(moving, listOf(prior.copy(at = prior.at - 5001)), prefs).awakeCause)
    }

    @Test fun lightAndSoundAreOptionalAndNeedActivityAndAnUnbrokenBaseline() {
        val rise = listOf(10, 30, 100)
        val db = listOf(12, 18, 25)
        for ((i, level) in listOf(Sensitivity.HIGH, Sensitivity.NORMAL, Sensitivity.LOW).withIndex()) {
            val rules = usual.copy(light = level, sound = level)
            val brighter = raw.copy(lux = 2 + rise[i])
            val louder = raw.copy(db = -55 + db[i])
            assertEquals(AwakeCause.BRIGHTNESS, classify(brighter, rules).awakeCause)
            assertEquals(AwakeCause.SOUND, classify(louder, rules).awakeCause)
            assertNull(classify(brighter.copy(lux = 1 + rise[i]), rules).awakeCause)
            assertNull(classify(louder.copy(db = -56 + db[i]), rules).awakeCause)
            assertNull(classify(louder, rules, history.takeLast(2)).awakeCause)
            assertNull(classify(brighter, rules, history.map { it.copy(lux = null) }).awakeCause)
            assertNull(classify(brighter, rules, history.dropLast(1) + history.last().copy(lux = 3)).awakeCause)
            assertNull(classify(louder.copy(movement = 0, lux = 200), rules).awakeCause)
            assertNull(classify(raw.copy(lux = null, db = null, snoreMeasured = false), rules).awakeCause)
        }
        assertNull(classify(raw.copy(db = 0, lux = 1000)).awakeCause)
    }

    @Test fun markersHaveAnExplicitCauseAndOwnerSelectedDuration() {
        assertEquals(AwakeCause.MARKER, usual.marker(EventType.WAKE, false))
        assertEquals(AwakeCause.UNLOCK, usual.marker(EventType.UNLOCK, true))
        assertNull(usual.marker(EventType.UNLOCK, false))
        assertNull(usual.marker(EventType.SNOOZE, true))
        assertEquals(AwakeCause.SNOOZE, usual.copy(snooze = true).marker(EventType.SNOOZE, false))
        assertNull(usual.marker(EventType.ALARM, true))
        val marker = Analysis.classify(raw.copy(movement = null, bpm = null), emptyList(), Preferences(), AwakeCause.MARKER)
        assertEquals(AwakeCause.MARKER, marker.awakeCause)
        assertEquals(Phase.AWAKE, marker.phase)
        for (duration in listOf(1, 10)) {
            val prefs = Preferences(awake = usual.copy(snooze = true, markerMin = duration))
            assertEquals(prefs, json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked())
        }
        for (duration in listOf(0, 11)) assertThrows(IllegalArgumentException::class.java) {
            Preferences(awake = usual.copy(markerMin = duration)).checked()
        }
        assertEquals(usual, json.decodeFromString<Preferences>("{}").awake)
        assertThrows(IllegalArgumentException::class.java) { marker.copy(phase = Phase.QUIET).checked() }
    }

    @Test fun periodSelectionSkipsGapsAndManualCorrectionsRemainReversible() {
        val first = raw.copy(phase = Phase.AWAKE, awakeCause = AwakeCause.MOTION)
        val next = first.copy(at = at + 35_000, awakeCause = AwakeCause.PULSE)
        val after = next.copy(at = at + 70_001, awakeCause = null)
        val end = first.copy(at = at + 150_000, awakeCause = null, estimatedPhase = Phase.QUIET)
        val data = listOf(first, next, after, raw.copy(at = at + 105_000, phase = Phase.PAUSED), end)
        val run = Running(at, Preferences())
        val session = Analysis.finish(run, at + 3 * MINUTE, data, emptyList())
        val periods = session.samples.awakePeriods()
        assertEquals(listOf(0..1, 2..2, 4..4), periods.map { it.range })
        assertEquals(listOf(60, 30, 30), periods.map { it.seconds })
        assertEquals(setOf("Strong movement", "Sustained pulse rise"), periods.first().reasons)
        assertEquals(setOf("Activity estimate"), periods[1].reasons)
        assertEquals(setOf("Adjusted by hand"), periods[2].reasons)
        val edited = Timeline.correct(session, periods.first().range, Correction.REST)
        assertEquals(periods.drop(1), edited.samples.awakePeriods())
        assertEquals(AwakeCause.MOTION, edited.samples.first().awakeCause)
        assertEquals(session, Timeline.correct(edited, 0..1, Correction.RESET))
        assertTrue(history.awakePeriods().isEmpty())
        assertFalse(first.follows(next))
    }

    @Test fun anInterruptedMarkerRestartsOnlyForItsRemainingTime() {
        val prefs = Preferences(awake = AwakeSettings(markerMin = 3, snooze = true))
        val earlier = listOf(Event(at, EventType.WAKE), Event(at + MINUTE, EventType.UNLOCK),
            Event(at + MINUTE + 1, EventType.NOTE), Event(at - MINUTE, EventType.SNOOZE))
        val markers = AwakeMarkers(prefs, earlier)
        assertNull(markers.at(at + MINUTE - 1))
        assertEquals(AwakeCause.UNLOCK, markers.at(at + MINUTE))
        assertEquals(AwakeCause.UNLOCK, markers.at(at + 4 * MINUTE - 1))
        assertNull(markers.at(at + 4 * MINUTE))
        assertFalse(markers.record(EventType.STOP, at + 3 * MINUTE))
        assertFalse(markers.record(EventType.WAKE, at))
        assertTrue(markers.record(EventType.SNOOZE, at + 3 * MINUTE))
        assertEquals(AwakeCause.SNOOZE, markers.at(at + 4 * MINUTE))
        assertTrue(markers.record(EventType.WAKE, at + 3 * MINUTE))
        assertEquals(AwakeCause.MARKER, markers.at(at + 4 * MINUTE))
        val blank = AwakeMarkers(Preferences(), emptyList())
        assertNull(blank.at(at))
        assertFalse(blank.record(EventType.SNOOZE, at))
    }

    @Test fun anAcceptedMarkerClosesTheCurrentIntervalWhileItsCauseIsStillAvailable() {
        val markers = AwakeMarkers(Preferences(), listOf(Event(at, EventType.WAKE)))
        val next = at + 10_000
        assertNull(markers.endAt(at - 1))
        assertEquals(at + 2 * MINUTE, markers.endAt(at))
        assertEquals(at + 2 * MINUTE, markers.endAt(at + 2 * MINUTE - 1))
        assertNull(markers.endAt(at + 2 * MINUTE))
        var changes = 0
        fun close() {
            assertEquals(AwakeCause.MARKER, markers.at(at))
            assertEquals(at + 2 * MINUTE, markers.endAt(next))
            changes++
        }
        assertFalse(markers.record(EventType.NOTE, next, ::close))
        assertFalse(markers.record(EventType.SNOOZE, next, ::close))
        assertFalse(markers.record(EventType.UNLOCK, at - 1, ::close))
        assertEquals(0, changes)
        assertThrows(IllegalStateException::class.java) {
            markers.record(EventType.UNLOCK, next) { error("Checkpoint failed") }
        }
        assertEquals(AwakeCause.MARKER, markers.at(next))
        assertTrue(markers.record(EventType.UNLOCK, next, ::close))
        assertEquals(1, changes)
        assertEquals(AwakeCause.UNLOCK, markers.at(next))
        assertEquals(next + 2 * MINUTE, markers.endAt(next))
    }

    @Test fun markingAnUnlockDoesNotAloneFinishTracking() {
        val after = EndRule(afterWake = true)
        val run = Running(at - 9 * HOUR, Preferences(endRule = after))
        val unlock = at - 3 * MINUTE
        for (reason in AwakeCause.entries) {
            val active = history.map { it.copy(phase = Phase.AWAKE, awakeCause = reason, movement = null) }
            val manual = reason in setOf(AwakeCause.UNLOCK, AwakeCause.SNOOZE, AwakeCause.MARKER)
            assertEquals(!manual, after.awake(run, at, active, unlock))
            assertEquals(!manual, after.awake(run, at, active.map { it.copy(movement = 17) }, unlock))
            val motion = active.map { it.copy(movement = 18) }
            assertTrue(after.awake(run, at, motion, unlock))
            assertFalse(after.awake(run.copy(savingPower = true), at, motion, unlock))
            assertFalse(after.awake(run.copy(prefs = Preferences(timerOnly = true)), at, motion, unlock))
        }
    }

    @Test fun motionAfterAnUnlockUsesTheSelectedSensitivityAndOnlyAContinuousTail() {
        val rule = EndRule(afterWake = true)
        val run = Running(at - 7 * HOUR, Preferences(endRule = rule, sensitivity = 100))
        val unlock = at - 4 * MINUTE
        val active = history.map { it.copy(phase = Phase.AWAKE, awakeCause = AwakeCause.UNLOCK, movement = 13) }
        assertTrue(rule.awake(run, at, active, unlock))
        assertFalse(rule.awake(run, at, active.map { it.copy(movement = 12) }, unlock))
        assertFalse(rule.awake(run.copy(prefs = run.prefs.copy(sensitivity = 1)), at, active, unlock))
        val quiet = raw.copy(at = unlock, seconds = 60, phase = Phase.QUIET)
        assertTrue(rule.awake(run, at, listOf(quiet) + active, unlock))
        assertFalse(rule.awake(run, at, emptyList(), unlock))
    }
}
