package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class SensorReportTest {
    private val start = 1_788_000_000_000L
    private val prefs = Preferences(sonar = true, noise = true, bleAddress = "AB:CD:EF:12:34:56")
    private val run = Running(start, prefs)
    private val samples = listOf(
        Sample(start, 30, Phase.QUIET, movement = 0, echo = 2, db = -60, lux = 0),
        Sample(start + 30_000, 30, Phase.PAUSED),
        Sample(start + 90_000, 30, Phase.UNKNOWN, db = -51, snoreMeasured = false),
        Sample(start + 120_000, 15, Phase.AWAKE, movement = 58, bpm = 85, lux = 10, db = -32, snoreSec = 3),
    )
    private val session = Analysis.finish(run, start + 135_000, samples, emptyList())

    @Test fun pausedSecondsAndGapsDoNotBecomeSensorReadings() {
        val report = SensorReport(session)
        assertEquals(3, report.samples.size)
        assertEquals(30, report.gapSec)
        assertEquals(setOf(SignalMetric.VARIABILITY, SignalMetric.BREATH, SignalMetric.OXYGEN), report.absent)
        assertEquals(setOf(SignalMetric.MOVE, SignalMetric.SONAR, SignalMetric.HEART, SignalMetric.SOUND,
            SignalMetric.LIGHT, SignalMetric.SNORE), report.measured.toSet())
        val pulse = report.trace(SignalMetric.HEART)
        assertEquals(1, pulse.count)
        assertEquals(2, pulse.first)
        assertEquals(listOf(null, null, 85.0), pulse.values)
        assertEquals(85.0, pulse.high, 0.0)
        assertEquals(85.0, pulse.low, 0.0)
        val snore = report.trace(SignalMetric.SNORE)
        assertEquals(2, snore.count)
        assertEquals(0, snore.first)
        assertEquals(listOf(0.0, null, 3.0), snore.values)
        assertEquals(0.0, snore.low, 0.0)
        assertEquals(3.0, snore.high, 0.0)
        assertEquals(listOf(0.0, null, 10.0), report.trace(SignalMetric.LIGHT).values)
        assertEquals(listOf(-60.0, -51.0, -32.0), report.trace(SignalMetric.SOUND).values)
        assertEquals(listOf(2.0, null, null), report.trace(SignalMetric.SONAR).values)
        assertEquals(listOf(0.0, null, 58.0), report.trace(SignalMetric.MOVE).values)
        assertThrows(IllegalArgumentException::class.java) { report.trace(SignalMetric.OXYGEN) }
    }

    @Test fun selectingAnInstantNeverBorrowsTheNearestReading() {
        val report = SensorReport(session)
        for (millis in listOf(-1L, 30_000, 59_999, 60_000, 89_999, 135_000, 135_001))
            assertNull(report.indexAt(start + millis))
        assertEquals(0, report.indexAt(start))
        assertEquals(0, report.indexAt(start + 29_999))
        assertEquals(1, report.indexAt(start + 90_000))
        assertEquals(1, report.indexAt(start + 119_999))
        assertEquals(2, report.indexAt(start + 120_000))
        assertEquals(2, report.indexAt(start + 134_999))
        val empty = SensorReport(Session(session.night))
        assertNull(empty.indexAt(start))
        assertTrue(empty.measured.isEmpty())
        assertTrue(empty.absent.isEmpty())
    }

    @Test fun importedAndOlderMeasurementsCanBeExploredWithoutAssumingSensorChoices() {
        val n = Night(start, start + MINUTE, source = Source.SLEEP_AS_ANDROID)
        val sample = Sample(start, 1, Phase.UNKNOWN, importedNoise = 3.25, importedMotion = 0.0,
            rmssd = 42, oxygen = 96, breaths = 15)
        val old = """{"night":${json.encodeToString(n)},"samples":[${json.encodeToString(sample)}]}"""
        val report = SensorReport(json.decodeFromString<Session>(old).checked())
        assertTrue(report.absent.isEmpty())
        assertEquals(5, report.measured.size)
        assertEquals(3.25, report.trace(SignalMetric.IMPORT_NOISE).low, 0.0)
        assertEquals(0.0, report.trace(SignalMetric.IMPORT_MOTION).high, 0.0)
        assertEquals(42.0, report.trace(SignalMetric.VARIABILITY).low, 0.0)
        assertEquals(96.0, report.trace(SignalMetric.OXYGEN).low, 0.0)
        assertEquals(15.0, report.trace(SignalMetric.BREATH).low, 0.0)
        assertEquals(59, report.gapSec)
    }

    @Test fun requestedChannelsSurviveCorrectionsAndFullBackupWithoutDeviceIdentifiers() {
        val encoded = json.encodeToString(session)
        val restored = json.decodeFromString<Session>(encoded).checked()
        assertFalse(encoded.contains(prefs.bleAddress))
        assertEquals(session.requested, restored.requested)
        assertEquals(9, session.requested.size)
        val halves = Timeline.split(restored, 2)
        val edited = Timeline.correct(halves.first, 0..0, Correction.AWAKE)
        assertEquals(session.requested, edited.requested)
        assertEquals(session.requested, halves.second.requested)
        val left = edited.copy(requested = setOf(SignalMetric.HEART))
        val right = halves.second.copy(requested = setOf(SignalMetric.MOVE))
        val combined = Timeline.merge(left, right)
        assertEquals(setOf(SignalMetric.HEART, SignalMetric.MOVE), combined.requested)
        assertEquals(combined.requested, Analysis.trim(combined, start + 30_000, session.night.end).requested)
    }

    @Test fun onlyEnabledSourcesAreExpectedEvenWhenTheyProducedNoData() {
        assertEquals(setOf(SignalMetric.LIGHT, SignalMetric.MOVE), Preferences().requestedSignals())
        val none = Preferences(motion = false, light = false)
        assertTrue(none.requestedSignals().isEmpty())
        val levels = SoundSettings().adjust(SoundCategory.SNORE, Sensitivity.OFF)
        assertEquals(setOf(SignalMetric.SOUND), none.copy(noise = true, soundDetection = levels).requestedSignals())
        val empty = Analysis.finish(run, start + MINUTE, emptyList(), emptyList())
        val report = SensorReport(empty)
        assertEquals(prefs.requestedSignals(), report.absent)
        assertTrue(report.measured.isEmpty())
        assertEquals(60, report.gapSec)
    }

    @Test fun comparisonsRequireTheSameIntervalsAndKeepZerosDistinctFromGaps() {
        val report = SensorReport(session)
        val light = report.trace(SignalMetric.LIGHT)
        val sound = report.trace(SignalMetric.SOUND)
        val sonar = report.trace(SignalMetric.SONAR)
        val pulse = report.trace(SignalMetric.HEART)
        assertEquals(2, sound.shared(light))
        assertEquals(2, light.shared(sound))
        assertEquals(1, sonar.shared(light))
        assertEquals(0, sonar.shared(pulse))
        assertEquals(5.0, light.median, 0.0)
        assertEquals(-51.0, sound.median, 0.0)
        assertEquals(85.0, pulse.median, 0.0)
        assertEquals(start, sound.lowestAt)
        assertEquals(start + 120_000, sound.highestAt)
        assertEquals(start, sonar.lowestAt)
        assertEquals(start, sonar.highestAt)
        invalid { light.shared(SensorReport(session).trace(SignalMetric.MOVE)) }
    }

    @Test fun stepsSkipPausesAndMissingValuesAndTreatEndsAsExclusive() {
        val trace = SensorReport(session).trace(SignalMetric.LIGHT)
        val second = start + 120_000
        assertEquals(start, trace.step(start - 1, true))
        assertNull(trace.step(start - 1, false))
        for (time in listOf(start, start + 1, start + 29_999)) {
            assertNull(trace.step(time, false))
            assertEquals(second, trace.step(time, true))
        }
        for (time in listOf(start + 30_000, start + 90_000, second - 1)) {
            assertEquals(start, trace.step(time, false))
            assertEquals(second, trace.step(time, true))
        }
        assertEquals(start, trace.step(second, false))
        assertNull(trace.step(second, true))
        assertEquals(start, trace.step(second + 14_999, false))
        assertEquals(second, trace.step(second + 15_000, false))
        assertNull(trace.step(second + 15_000, true))
    }
}
