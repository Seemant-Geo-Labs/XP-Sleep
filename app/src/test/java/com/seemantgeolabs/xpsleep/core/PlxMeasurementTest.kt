package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.math.RoundingMode

class PlxMeasurementTest {
    private fun pair(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte())

    private fun packet(oxygen: Int, bpm: Int) = byteArrayOf(0) + pair(oxygen) + pair(bpm)

    @Test fun onlySpecialValuesWithAZeroExponentAreReserved() {
        // Bluetooth Pulse Oximeter Service 1.0.1 §5.1; 0xF7FF is 204.7, whereas 0x07FF means NaN.
        for (raw in 0x7fe..0x7ff) {
            assertNull(BioSignals.oximeter(packet(raw, raw)))
            assertEquals(HeartReading(205, oxygen = 20), BioSignals.oximeter(packet(0xe000 + raw, 0xf000 + raw)))
        }
    }

    @Test fun fractionalValuesMustBeInRangeBeforeRounding() {
        for (spot in listOf(false, true)) {
            assertNull(BioSignals.oximeter(packet(0xf000 + 1001, 0xf000 + 199), spot))
            assertNull(BioSignals.oximeter(packet(0xe000 + 99, 0xe000 + 1999), spot))
            assertEquals(HeartReading(20, oxygen = 1), BioSignals.oximeter(packet(0xe000 + 100, 0xe000 + 2000), spot))
            assertEquals(HeartReading(68, oxygen = 98), BioSignals.oximeter(packet(0xf000 + 975, 0xf000 + 675), spot))
        }
    }

    @Test fun allSignedExponentAndMantissaCombinationsRetainOnlyPlausiblePlxReadings() {
        fun value(decimal: BigDecimal, range: IntRange): Int? {
            if (decimal < range.first.toBigDecimal() || decimal > range.last.toBigDecimal()) return null
            return decimal.setScale(0, RoundingMode.HALF_UP).intValueExact()
        }
        for (exp in -8..7) {
            for (mantissa in -2048..2047) {
                val raw = (exp and 15) * 4096 + (mantissa and 4095)
                val decimal = BigDecimal.valueOf(mantissa.toLong(), -exp)
                val pulse = value(decimal, 20..250)
                val oxygen = value(decimal, 1..100)
                val expected = if (pulse == null && oxygen == null) null else HeartReading(pulse, oxygen = oxygen)
                assertEquals("SFLOAT ${raw.toString(16)}", expected, BioSignals.oximeter(packet(raw, raw)))
            }
        }
    }

    @Test fun bothLayoutsRequireEveryDeclaredFieldAndUseStatusAtItsActualOffset() {
        for (spot in listOf(false, true)) {
            for (flags in 0..31) {
                val fields = if (spot) listOf(7, 2, 3, 2, 0) else listOf(4, 4, 2, 3, 2)
                var bytes = packet(95, 77).apply { this[0] = flags.toByte() }
                val warnings = mutableListOf<Int>()
                for ((bit, length) in fields.withIndex()) {
                    if (flags and (1 shl bit) == 0) continue
                    if (bit == (if (spot) 1 else 2)) warnings += bytes.size + 1
                    if (length == 3) warnings += bytes.size
                    bytes += ByteArray(length)
                }
                val expected = HeartReading(77, oxygen = 95)
                assertEquals(expected, BioSignals.oximeter(bytes, spot))
                for (length in bytes.indices) assertNull(BioSignals.oximeter(bytes.copyOf(length), spot))
                for (index in warnings) {
                    val suspect = bytes.copyOf().apply { this[index] = 2 }
                    assertNull(BioSignals.oximeter(suspect, spot))
                }
            }
        }
    }
}
