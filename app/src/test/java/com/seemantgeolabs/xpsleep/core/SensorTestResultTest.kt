package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class SensorTestResultTest {
    private val p = Preferences(noise = true, sonar = true, bleAddress = "AA:BB:CC:DD:EE:FF")
    private val silent = Sample(0, 1, Phase.UNKNOWN)

    @Test fun countsRequestedChannelsAndPreservesZeroAndMissingValues() {
        val input = listOf(
            silent.copy(movement = 0, lux = 0, db = -40, snoreMeasured = true),
            silent.copy(movement = 42, echo = 9, breaths = 14, db = -22, snoreMeasured = false),
            silent.copy(bpm = 66, rmssd = 27, db = -52, snoreMeasured = true, snoreSec = 1),
        )
        val test = SensorTestResult(p, input)
        assertEquals(3, test.checks)
        assertTrue(test.hasActivity)
        assertEquals(listOf(SignalMetric.OXYGEN), test.missing)
        assertEquals(9, test.readings.size)
        assertEquals(SignalCheck(SignalMetric.MOVE, 2, 0, 42), test.readings.first())
        assertTrue(SignalCheck(SignalMetric.SOUND, 3, -52, -22) in test.readings)
        assertTrue(SignalCheck(SignalMetric.SNORE, 2, 0, 1) in test.readings)
        assertTrue(SignalCheck(SignalMetric.OXYGEN, 0, null, null) in test.readings)
        val basics = SensorTestResult(Preferences(), input)
        assertEquals(2, basics.readings.size)
        assertTrue(basics.missing.isEmpty())
    }

    @Test fun otherChannelsCannotSupplySleepEstimatesOnTheirOwn() {
        val empty = SensorTestResult(p, emptyList())
        assertEquals(0, empty.checks)
        assertFalse(empty.hasActivity)
        assertEquals(p.requestedSignals(), empty.missing.toSet())
        val other = silent.copy(oxygen = 97, db = -15, breaths = 15, lux = 300, rmssd = 72)
        assertFalse(SensorTestResult(p, listOf(other)).hasActivity)
        assertTrue(SensorTestResult(p, listOf(other.copy(echo = 0))).hasActivity)
        assertTrue(SensorTestResult(p, listOf(other.copy(bpm = 48))).hasActivity)
        assertTrue(SensorTestResult(p, listOf(other.copy(movement = 0))).hasActivity)
        assertFalse(SensorTestResult(p.copy(motion = false), listOf(other.copy(movement = 20))).hasActivity)
    }

    @Test fun echoReceptionUsesActualFrameCountsAndAcceptedSignalStrength() {
        val counter = EchoCounter()
        assertEquals(EchoCheck(20_000, 0, 0, null), counter.result(20_000))
        assertEquals(0, counter.result(20_000).percent)
        repeat(20) { counter.add(Echo(null, 60, null)) }
        assertNull(counter.result(19_000).meanSnr)
        repeat(40) { counter.add(Echo(0, 20, null)) }
        repeat(39) { counter.add(Echo(60, 23, 10)) }
        assertFalse(counter.result(19_000).stable)
        counter.add(Echo(50, 23, null))
        val check = counter.result(18_000)
        assertEquals(EchoCheck(18_000, 100, 80, 22), check)
        assertEquals(80, check.percent)
        assertTrue(check.stable)
        counter.add(Echo(null, -5, null))
        assertFalse(counter.result(18_000).stable)
        assertFalse(EchoCheck(20_000, 99, 99, 70).stable)
        assertEquals(67, EchoCheck(20_000, 3, 2, 30).percent)
    }

    @Test fun comparisonRequiresStabilityBeforeConsideringStrengthOrExistingChoice() {
        val steady = EchoCheck(19_000, 100, 80, 22)
        val high = EchoCheck(20_000, 200, 160, 24)
        val low = EchoCheck(18_000, 100, 81, 13)
        assertNull(emptyList<EchoCheck>().bestFrequency(19_000))
        assertNull(listOf(steady.copy(accepted = 79), high.copy(frames = 201)).bestFrequency(20_000))
        assertEquals(19_000, listOf(steady).bestFrequency(18_000))
        assertEquals(20_000, listOf(steady, high).bestFrequency(19_000))
        assertEquals(18_000, listOf(high, low, steady).bestFrequency(20_000))
        val tied = listOf(high.copy(meanSnr = 22), steady)
        assertEquals(19_000, tied.bestFrequency(19_000))
        assertEquals(20_000, tied.bestFrequency(20_000))
        assertEquals(20_000, tied.bestFrequency(18_000))
    }
}
