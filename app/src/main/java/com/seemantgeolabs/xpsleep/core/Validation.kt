package com.seemantgeolabs.xpsleep.core

import kotlin.math.roundToInt

/** Apply the same range to Bluetooth readings and imported observations before rounding. */
internal enum class Vital(val range: IntRange, val label: String, val unit: String) {
    HR(20..250, "Heart rate", " bpm"),
    SPO2(1..100, "Oxygen", "%"),
    RR(1..80, "Breath rate", " / min");

    fun reading(value: Double): Int? =
        value.takeIf { it >= range.first && it <= range.last }?.roundToInt()
}

/** Bounds shared by live observations, imported intervals and journal summaries. */
internal fun Int?.checkRange(range: IntRange) {
    if (this != null) require(this in range)
}

internal fun Double?.checkFinite() {
    if (this != null) require(isFinite())
}

internal fun checkReadings(bpm: Int?, rmssd: Int?, oxygen: Int?, breaths: Int?, db: Int?, lux: Int?) {
    bpm.checkRange(Vital.HR.range)
    rmssd.checkRange(0..5000)
    oxygen.checkRange(Vital.SPO2.range)
    breaths.checkRange(Vital.RR.range)
    db.checkRange(-160..0)
    lux.checkRange(0..1_000_000)
}

internal fun List<String>.checkTags() {
    require(size <= 32 && all { it.length in 1..40 })
}

internal const val LAST_START = 4_102_444_800_000L
internal val calendarDays = 0L..47_500L

internal fun Long?.checkDay() {
    if (this != null) require(this in calendarDays)
}

internal fun Long?.checkDeadline() {
    if (this != null) require(this in 1..LAST_START)
}
