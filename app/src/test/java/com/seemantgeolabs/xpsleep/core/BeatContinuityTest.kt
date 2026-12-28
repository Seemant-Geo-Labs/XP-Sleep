package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class BeatContinuityTest {
    private val beats = BeatHistory()
    private val regular = HeartReading(60, listOf(1000, 980, 1000))
    private val time = 1_000L

    @Test fun validRrIntervalsSurviveWithAnExplicitBoundaryWhereDataIsMissing() {
        val raw = byteArrayOf(0x16, 55, 0, 0, 0, 4, 0, 4, 0, 0, 0, 0, 0, 2, 0, 2, -1, -1)
        val reading = requireNotNull(BioSignals.heart(raw))
        assertEquals(listOf(1000, 1000, 500, 500), reading.intervals)
        assertEquals(setOf(0, 2, 4), reading.breaks)
        beats.add(reading, time)
        assertNull(beats.live(time))
        assertNull(beats.take(false))
        assertEquals(emptySet<Int>(), requireNotNull(BioSignals.heart(byteArrayOf(0, 60))).breaks)
        assertEquals(setOf(0), requireNotNull(BioSignals.heart(byteArrayOf(16, 60, 0, 0))).breaks)
    }

    @Test fun liveValuesExpireAndAnUnobservedGapCannotCreateADifference() {
        beats.add(regular, time)
        assertEquals(20, beats.live(time))
        assertEquals(20, beats.live(time + 4999))
        assertNull(beats.live(time + 5000))
        beats.add(HeartReading(75, listOf(800, 800, 800)), time + 5000)
        assertEquals(0, beats.live(time + 5000))
        assertEquals(14, beats.take(false))
        assertNull(beats.live(time + 5000))
        assertNull(beats.take(false))
    }

    @Test fun oneContinuousRunCanCrossSeveralPacketsIncludingPacketsWithoutBeatTiming() {
        beats.add(HeartReading(60, listOf(1000)), 0)
        beats.add(HeartReading(60), 250)
        beats.add(HeartReading(null, oxygen = 97), 500)
        beats.add(HeartReading(60, listOf(980, 1000)), 4999)
        assertEquals(20, beats.live(4999))
        assertEquals(20, beats.take(true))
        assertNull(beats.take(true))
        assertEquals(20, beats.live(4999))
        beats.interrupt()
        assertNull(beats.live(4999))
        assertNull(beats.take(false))
    }

    @Test fun packetsDeliveredTogetherCanFormABeatRunButCannotBridgeALostConnection() {
        beats.add(HeartReading(60, listOf(1000, 980)), time)
        beats.add(HeartReading(60, listOf(1000)), time)
        assertEquals(20, beats.live(time))
        assertEquals(20, beats.take(false))
        val evidence = ActivityEvidence()
        evidence.pulse(time)
        evidence.pulseLost()
        evidence.pulse(time)
        evidence.pulse(time + 4000)
        assertEquals(setOf(SignalMetric.HEART), evidence.take(8))
    }

    @Test fun aReversedTimestampAndARejectedPacketBreakTheLiveRun() {
        beats.add(regular, time)
        assertNull(beats.live(time - 1))
        beats.add(HeartReading(75, listOf(800, 800)), time - 1)
        assertNull(beats.live(time))
        val invalid = requireNotNull(BioSignals.heart(byteArrayOf(16, 60, 0, 0)))
        beats.add(invalid, time + 1)
        beats.add(HeartReading(60, listOf(1000)), time + 2)
        assertNull(beats.live(time + 2))
        assertEquals(20, beats.take(false))
        assertNull(beats.take(false))
    }

    @Test fun rmssdWeightsValidPairsRatherThanTakingTheMeanOfRuns() {
        beats.add(regular, time)
        beats.interrupt()
        beats.interrupt()
        beats.add(HeartReading(75, List(7) { 800 }), time + 1000)
        // Two pairs at 20 ms and six at 0 ms: sqrt((400 + 400) / 8).
        assertEquals(10, beats.take(false))
        beats.add(HeartReading(60, List(100) { 1000 }), time + 2000)
        beats.add(HeartReading(60, listOf(980)), time + 3000)
        assertEquals(2, beats.live(time + 3000))
        assertEquals(2, beats.take(false))
    }

    @Test fun aLostLinkDoesNotCountTheGapAsPulseCoverage() {
        val evidence = ActivityEvidence()
        for (at in listOf(0L, 5000, 10000)) evidence.pulse(at)
        evidence.pulseLost()
        evidence.pulse(14_000)
        assertEquals(setOf(SignalMetric.HEART), evidence.take(30))
        evidence.pulseLost()
        evidence.pulse(15_000)
        evidence.pulseLost()
        evidence.pulse(15_000)
        evidence.pulse(14_999)
        assertEquals(setOf(SignalMetric.HEART), evidence.take(3))
        evidence.pulse(1_000)
        evidence.pulseLost()
        evidence.pulse(3_000)
        assertTrue(evidence.take(4).isEmpty())
    }
}
