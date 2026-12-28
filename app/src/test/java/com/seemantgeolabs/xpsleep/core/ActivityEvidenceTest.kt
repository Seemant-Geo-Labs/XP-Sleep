package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class ActivityEvidenceTest {
    private val at = 1_789_000_000_000L
    private val motion = SignalMetric.MOVE
    private val sonar = SignalMetric.SONAR
    private val pulse = SignalMetric.HEART
    private val all = setOf(motion, sonar, pulse)
    private val prefs = Preferences(sonar = true, bleAddress = "AA:11:22:33:44:55")
    private val quiet = List(6) { Sample(at + (it - 6) * 30_000, 30, Phase.QUIET, movement = 1, bpm = 60) }
    private val raw = Sample(at, 30, Phase.UNKNOWN, movement = 95, echo = 92, bpm = 95, oxygen = 97, rmssd = 25)

    @Test fun missingDuplicateAndClusteredActivityCannotFillAnInterval() {
        val inputs = ActivityEvidence()
        assertEquals(emptySet<SignalMetric>(), inputs.take(30))
        repeat(1000) {
            inputs.motion(1_000)
            inputs.pulse(1_000)
            inputs.echo(false)
        }
        inputs.motion(999)
        inputs.pulse(999)
        inputs.echo(true)
        assertEquals(all, inputs.take(30))
        assertTrue(inputs.take(30).isEmpty())
        repeat(10) {
            inputs.motion(it * 30_000L)
            inputs.pulse(it * 100L)
        }
        assertEquals(setOf(motion, pulse), inputs.take(30))
        inputs.echo(false)
        assertTrue(inputs.take(30).isEmpty())
        invalid { inputs.take(0) }
        invalid { inputs.take(61) }
    }

    @Test fun halfAnIntervalNeedsRepeatedObservationsSpacedOverTime() {
        val inputs = ActivityEvidence()
        for (offset in listOf(-1L, 0L, 1L)) {
            // 50 ms of initial motion, 1000 ms of initial pulse and then bounded gaps.
            repeat(299) { inputs.motion(it * 50L) }
            inputs.motion(14_950 + offset)
            for (t in listOf(0L, 5000L, 10_000L, 14_000L + offset)) inputs.pulse(t)
            val expected = if (offset < 0) setOf(motion, pulse) else emptySet()
            assertEquals(expected, inputs.take(30))
        }
        repeat(59) { inputs.motion(it * 1000L) }
        inputs.pulse(0)
        inputs.pulse(30_000)
        assertEquals(setOf(motion, pulse), inputs.take(30))
        inputs.pulse(500)
        repeat(10) { inputs.motion(it * 50L) }
        assertTrue(inputs.take(1).isEmpty())
    }

    @Test fun sonarRequiresEightyPercentOfExpectedAndReceivedFrames() {
        val inputs = ActivityEvidence()
        for ((accepted, frames) in listOf(599 to 750, 600 to 750, 600 to 751, 599 to 599, 600 to 600)) {
            repeat(frames) { inputs.echo(it < accepted) }
            val sparse = accepted < 600 || frames > 750
            assertEquals(sparse, sonar in inputs.take(30))
        }
        repeat(20) { inputs.echo(true) }
        assertTrue(inputs.take(1).isEmpty())
        repeat(19) { inputs.echo(true) }
        assertEquals(setOf(sonar), inputs.take(1))
    }

    @Test fun keepSparseMeasurementsForChartsButExcludeThemFromActivityAndAwakeDetection() {
        val gaps = raw.copy(sparse = all)
        gaps.checked()
        assertEquals(gaps, json.decodeFromString<Sample>(json.encodeToString(gaps)))
        val unknown = Analysis.classify(gaps, quiet, prefs)
        assertEquals(gaps, unknown)
        assertEquals(Phase.AWAKE, Analysis.classify(gaps, quiet, prefs, AwakeCause.MARKER).phase)
        val session = Analysis.finish(Running(at, prefs), at + 30_000, listOf(unknown), emptyList())
        assertEquals(30, session.night.unknownSec)
        assertEquals(0, session.night.sleepSec)
        assertEquals(95, session.night.avgBpm)
        assertEquals(97, session.night.avgOxygen)
        for (type in all) assertEquals(1, SensorReport(session).trace(type).sparseCount)
        assertEquals(0, SensorReport(session).trace(SignalMetric.OXYGEN).sparseCount)
        assertFalse(SensorTestResult(prefs, listOf(gaps)).hasActivity)
        val reliable = raw.copy(movement = 0, sparse = setOf(pulse, sonar))
        assertTrue(SensorTestResult(prefs, listOf(reliable)).hasActivity)
        assertEquals(Phase.STILL, Analysis.classify(reliable, quiet, prefs).phase)
        assertEquals(Phase.AWAKE, Analysis.classify(reliable.copy(sparse = setOf(pulse)), quiet, prefs).phase)
        val echo = raw.copy(echo = 1, sparse = setOf(motion, pulse))
        assertEquals(Phase.STILL, Analysis.classify(echo, quiet, prefs).phase)
        val rate = raw.copy(bpm = 60, sparse = setOf(motion, sonar))
        assertEquals(Phase.QUIET, Analysis.classify(rate, quiet, prefs).phase)
        invalid { gaps.copy(movement = null).checked() }
        invalid { gaps.copy(sparse = setOf(SignalMetric.OXYGEN)).checked() }
        val legacy = """{"at":1000,"seconds":30,"phase":"QUIET","movement":0}"""
        assertEquals(0, json.decodeFromString<Sample>(legacy).activity)
    }

    @Test fun shortBurstsCannotEstablishAPulseBaselineOrAQuietHrvWindow() {
        val low = quiet.map { it.copy(sparse = setOf(pulse)) }
        val strong = raw.copy(movement = 46, echo = null)
        assertEquals(Phase.MOVING, Analysis.classify(strong, low, prefs).phase)
        assertEquals(AwakeCause.BOTH, Analysis.classify(strong, quiet, prefs).awakeCause)
        val elevated = raw.copy(movement = 0, echo = null)
        val rising = quiet.dropLast(1) + quiet.last().copy(bpm = 94)
        assertEquals(AwakeCause.PULSE, Analysis.classify(elevated, rising, prefs).awakeCause)
        val sparseLast = rising.dropLast(1) + rising.last().copy(sparse = setOf(pulse))
        assertNull(Analysis.classify(elevated, sparseLast, prefs).awakeCause)
        val ten = List(20) { elevated.copy(at = at + it * 30_000, phase = Phase.QUIET) }
        assertNotNull(ten.quietHrv(at, at + 10 * MINUTE))
        val missing = ten.dropLast(1) + ten.last().copy(sparse = setOf(pulse))
        assertNull(missing.quietHrv(at, at + 10 * MINUTE))
    }
}
