package com.seemantgeolabs.xpsleep.sensors

import com.seemantgeolabs.xpsleep.core.*
import org.junit.Assert.*
import org.junit.Test

class SensorIntervalTest {
    private val start = 1_800_000_000_000L
    private var elapsed = 0L
    private val window = SensorWindow { elapsed }
    private val beats = HeartReading(60, listOf(980, 1000, 980))

    @Test fun gravityFollowsAllThreeAxesAndRestartsOnlyAfterThreeSecondsWithoutMotionData() {
        for (axis in 0..2) {
            val sensor = SensorWindow { elapsed }
            fun read(change: Double, delay: Long): Int? {
                val vector = doubleArrayOf(0.12, -0.2, 9.7)
                vector[axis] += change
                elapsed += delay
                sensor.acceleration(vector[0], vector[1], vector[2])
                return sensor.signals().movement
            }
            assertEquals(0, read(0.0, 0))
            assertEquals(39, read(0.4, 50))
            assertEquals(34, read(0.4, 50))
            assertEquals(7, read(0.0, 50))
            assertEquals(31, read(0.4, 3000))
            assertEquals(0, read(-0.4, 3001))
        }
    }

    @Test fun aSimultaneousChangeUsesTheVectorLengthAndInvalidFramesLeaveTheBaselineIntact() {
        window.acceleration(0.0, 0.0, 9.81)
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            window.acceleration(invalid, 1.0, 1.0)
            window.acceleration(1.0, invalid, 1.0)
            window.acceleration(1.0, 1.0, invalid)
        }
        window.acceleration(0.12, 0.16, 9.96)
        assertEquals(24, window.signals().movement)
        val sample = window.sample(start, 1)
        assertEquals(34, sample.movement)
        assertEquals(setOf(SignalMetric.MOVE), sample.sparse)
        assertNull(sample.activity)
    }

    @Test fun lightAveragesChangesWithinAnIntervalAndKeepsTheLastLevelUntilItChanges() {
        for (invalid in listOf(-0.1f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)) {
            window.brightness(invalid)
        }
        assertNull(window.signals().lux)
        window.brightness(0f)
        assertEquals(0, window.signals().lux)
        window.brightness(9.8f)
        elapsed = 1000
        window.brightness(50.1f)
        assertEquals(50, window.signals().lux)
        assertEquals(20, window.sample(start, 1).lux)
        assertEquals(50, window.sample(start + 1000, 1).lux)
        window.brightness(Float.MAX_VALUE)
        assertEquals(1_000_000, window.sample(start + 2000, 1).lux)
        window.discardInterval()
        assertNull(window.sample(start + 3000, 1).lux)
    }

    @Test fun soundLevelAndPositiveDetectionsUseTheirOwnCounters() {
        window.noise(-55, null)
        window.noise(-35, true)
        window.noise(-35, true)
        window.noise(-23, false)
        assertEquals(-23, window.signals().db)
        val measured = window.sample(start, 4)
        assertEquals(Sample(start, 4, Phase.UNKNOWN, db = -37, snoreSec = 2), measured)
        measured.checked()
        window.noise(-81, null)
        assertEquals(Sample(start + 4000, 1, Phase.UNKNOWN, db = -81, snoreMeasured = false),
            window.sample(start + 4000, 1))
        repeat(3) { window.noise(-45, true) }
        assertEquals(1, window.sample(start + 5000, 1).snoreSec)
        assertEquals(Sample(start + 6000, 1, Phase.UNKNOWN), window.sample(start + 6000, 1))
    }

    @Test fun weakFramesCountAgainstSonarCoverageAndOnlyValidRatesContributeToBreathing() {
        val counter = EchoCounter()
        val source = SensorWindow(counter) { elapsed }
        fun read(clear: Int, total: Int): Sample {
            repeat(total) {
                val rate = when (it) { 0 -> 12; 1 -> 16; else -> null }
                source.echo(if (it < clear) Echo(5, 20, rate) else Echo(null, 5, null))
                elapsed += 40
            }
            return source.sample(start + elapsed - total * 40L, 1)
        }
        val good = read(20, 25)
        assertEquals(12, good.activity)
        assertEquals(14, good.breaths)
        assertTrue(good.sparse.isEmpty())
        for (partial in listOf(read(19, 25), read(20, 26), read(19, 19))) {
            assertNull(partial.activity)
            assertEquals(12, partial.echo)
            assertEquals(14, partial.breaths)
            assertEquals(setOf(SignalMetric.SONAR), partial.sparse)
        }
        assertEquals(EchoCheck(19_000, 95, 78, 20), counter.result(19_000))
    }

    @Test fun interruptionsNeverFillTheGapBetweenPulsePacketsOrCreateAnRrDifference() {
        for (stop in listOf<() -> Unit>({ window.invalidBeats() }, { window.noContact() }, { window.lost(BleRole.PULSE) })) {
            window.discardInterval()
            window.pulse(beats)
            assertEquals(20, window.signals().rmssd)
            elapsed += 2000
            stop()
            elapsed += 2000
            window.pulse(HeartReading(75, listOf(800, 800)))
            assertNull(window.signals().rmssd)
            val sample = window.sample(start + elapsed - 4000, 8)
            assertEquals(setOf(SignalMetric.HEART), sample.sparse)
            assertNull(sample.activityPulse)
            assertEquals(68, sample.bpm)
            assertEquals(20, sample.rmssd)
            elapsed += 4000
        }
    }

    @Test fun aRejectedPacketAtTheSameInstantAsAReadingBreaksLiveHrv() {
        window.pulse(beats)
        window.invalidBeats()
        assertNull(window.signals().rmssd)
        assertEquals(60, window.signals().bpm)
        window.pulse(HeartReading(60, listOf(990)))
        assertNull(window.signals().rmssd)
        window.pulse(HeartReading(60, listOf(1000, 990)))
        assertEquals(10, window.signals().rmssd)
        window.noContact()
        window.noContact()
        assertNull(window.signals().bpm)
        assertNull(window.signals().rmssd)
        assertEquals(16, window.sample(start, 1).rmssd)
    }

    @Test fun disconnectingOneAccessoryClearsOnlyItsLiveBatteryAndMeasurements() {
        window.battery(BleRole.PULSE, 78)
        window.battery(BleRole.OXYGEN, 37)
        window.pulse(beats.copy(oxygen = 94))
        window.lost(BleRole.OXYGEN)
        assertEquals(Signals(bpm = 60, rmssd = 20, sensorBattery = 78), window.signals())
        window.battery(BleRole.OXYGEN, 36)
        window.pulse(HeartReading(null, oxygen = 96))
        window.lost(BleRole.PULSE)
        assertEquals(Signals(oxygen = 96, oximeterBattery = 36), window.signals())
        val sample = window.sample(start, 2)
        assertEquals(95, sample.oxygen)
        assertEquals(60, sample.bpm)
        assertEquals(20, sample.rmssd)
    }
}
