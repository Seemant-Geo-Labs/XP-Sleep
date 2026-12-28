package com.seemantgeolabs.xpsleep.core

/** Bounds shared by live observations, imported intervals and journal summaries. */
internal fun Int?.checkRange(range: IntRange) {
    if (this != null) require(this in range)
}

internal fun Double?.checkFinite() {
    if (this != null) require(isFinite())
}

internal fun checkReadings(bpm: Int?, rmssd: Int?, oxygen: Int?, breaths: Int?, db: Int?, lux: Int?) {
    bpm.checkRange(20..250)
    rmssd.checkRange(0..5000)
    oxygen.checkRange(1..100)
    breaths.checkRange(1..80)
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
