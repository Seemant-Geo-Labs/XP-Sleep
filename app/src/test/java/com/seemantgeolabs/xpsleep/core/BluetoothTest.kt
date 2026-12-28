package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class BluetoothTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test fun heartRateChecksReportedContactAndPacketBoundaries() {
        for (empty in listOf(bytes(), bytes(0), bytes(1, 20), bytes(0, 19), bytes(0, 251), bytes(1, 0, 1),
            bytes(8, 90, 1), bytes(9, 100, 0, 0), bytes(16, 70), bytes(16, 70, 0), bytes(16, 70, 0, 4, 5))) {
            assertNull(BioSignals.heart(empty))
        }
        for (flag in listOf(0, 2, 6)) {
            assertEquals(HeartReading(20), BioSignals.heart(bytes(flag, 20)))
            assertEquals(HeartReading(250), BioSignals.heart(bytes(flag or 1, 250, 0)))
        }
        assertNull(BioSignals.heart(bytes(4, 72)))
        assertNull(BioSignals.heart(bytes(5, 72, 0)))
        assertEquals(HeartReading(120), BioSignals.heart(bytes(8, 120, 0x2c, 0x01)))
        assertEquals(HeartReading(132), BioSignals.heart(bytes(9, 132, 0, 100, 0)))
    }

    @Test fun energyFieldIsSkippedAndIntervalsAreInMilliseconds() {
        val intervals = bytes(0, 0, 245, 0, 246, 0, 0, 2, 0, 4, 0, 12, 1, 12)
        val expected = HeartReading(62, listOf(240, 500, 1000, 3000), breaks = setOf(0, 4))
        assertEquals(expected, BioSignals.heart(bytes(0x1f, 62, 0, 0xff, 0x7f) + intervals))
        assertEquals(expected, BioSignals.heart(bytes(0x10, 62) + intervals))
        assertNull(BioSignals.rmssd(emptyList()))
        assertNull(BioSignals.rmssd(listOf(950, 930)))
        assertEquals(0, BioSignals.rmssd(listOf(1000, 1000, 1000)))
        assertEquals(71, BioSignals.rmssd(listOf(800, 900, 900)))
        assertEquals(2760, BioSignals.rmssd(listOf(240, 3000, 240)))
    }

    @Test fun onlyWellFormedContactReportsCanClearThePulse() {
        for (invalid in listOf(bytes(), bytes(4), bytes(5, 0), bytes(4, 70, 0), bytes(12, 65, 4),
            bytes(20, 60), bytes(20, 0, 0), bytes(29, 72, 0, 0, 0, 1))) {
            assertFalse(BioSignals.noContact(invalid))
            assertNull(BioSignals.heart(invalid))
        }
        for (missing in listOf(bytes(4, 0), bytes(5, 60, 0), bytes(12, 0, 0, 0), bytes(29, 72, 0, 0, 0, 1, 0))) {
            assertTrue(BioSignals.noContact(missing))
            assertNull(BioSignals.heart(missing))
        }
        for (value in listOf(0, 2, 6)) assertFalse(BioSignals.noContact(bytes(value, 0)))
    }

    @Test fun theBatteryServiceMustSendExactlyOnePercentageByte() {
        for (value in 0..255) assertEquals(value.takeIf { it <= 100 }, BioSignals.battery(bytes(value)))
        assertNull(BioSignals.battery(bytes()))
        assertNull(BioSignals.battery(bytes(50, 0)))
    }

    @Test fun plxIndependentValuesAndReservedSfloatCodes() {
        for (length in 0..4) assertNull(BioSignals.oximeter(ByteArray(length)))
        for (value in 0x7fe..0x802) {
            val lo = value and 255
            val hi = value shr 8
            assertNull(BioSignals.oximeter(bytes(0, lo, hi, lo, hi)))
            assertEquals(HeartReading(65), BioSignals.oximeter(bytes(0, lo, hi, 65, 0)))
            assertEquals(HeartReading(null, oxygen = 97), BioSignals.oximeter(bytes(0, 97, 0, lo, hi)))
        }
        assertEquals(HeartReading(20, oxygen = 1), BioSignals.oximeter(bytes(0, 1, 0, 20, 0)))
        assertEquals(HeartReading(250, oxygen = 100), BioSignals.oximeter(bytes(0, 100, 0, 250, 0)))
        assertNull(BioSignals.oximeter(bytes(0, 101, 0, 251, 0)))
        assertNull(BioSignals.oximeter(bytes(0, 0, 0, 19, 0)))
        assertNull(BioSignals.oximeter(bytes(0, 255, 15, 255, 15)))
        assertEquals(HeartReading(60, oxygen = 95), BioSignals.oximeter(bytes(0, 0xb6, 0xf3, 6, 0x10)))
    }

    @Test fun unreliableOximeterStatesAreNeverSavedAsRestingMeasurements() {
        for (spot in listOf(true, false)) {
            val status = if (spot) 2 else 4
            val device = if (spot) 4 else 8
            val expected = HeartReading(68, oxygen = 98)
            for (bit in listOf(6, 9, 10, 11, 12, 13, 14, 15)) {
                val mask = 1 shl bit
                assertNull(BioSignals.oximeter(bytes(status, 98, 0, 68, 0, mask, mask shr 8), spot))
            }
            for (bit in 1..15) {
                val mask = 1 shl bit
                assertNull(BioSignals.oximeter(bytes(device, 98, 0, 68, 0, mask, mask shr 8, 0), spot))
            }
            assertEquals(expected, BioSignals.oximeter(bytes(status, 98, 0, 68, 0, 0x80, 1), spot))
            assertEquals(expected, BioSignals.oximeter(bytes(device, 98, 0, 68, 0, 1, 0, 0), spot))
            assertEquals(expected, BioSignals.oximeter(bytes(0, 98, 0, 68, 0), spot))
        }
    }

    @Test fun optionalPlxFieldsRespectContinuousAndSpotLayouts() {
        val both = HeartReading(68, oxygen = 98)
        val continuous = bytes(31, 98, 0, 68, 0, 96, 0, 61, 0, 89, 0, 65, 0, 128, 0, 0, 0, 0, 8, 0)
        val spot = bytes(31, 98, 0, 68, 0, 234, 7, 12, 24, 14, 15, 35, 128, 0, 0, 0, 0, 8, 0)
        assertEquals(both, BioSignals.oximeter(continuous))
        assertEquals(both, BioSignals.oximeter(spot, true))
        assertEquals(both, BioSignals.oximeter(bytes(16, 98, 0, 68, 0), true))
        for (i in continuous.indices) assertNull(BioSignals.oximeter(continuous.copyOf(i)))
        for (i in spot.indices) assertNull(BioSignals.oximeter(spot.copyOf(i), true))
        assertNull(BioSignals.oximeter(continuous.apply { this[14] = -128 }))
        assertNull(BioSignals.oximeter(spot.apply { this[15] = 8 }, true))
    }
}
