package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

@Serializable
enum class ClockInk(val label: String) { AMBER("Amber"), MINT("Mint"), ROSE("Rose"), WHITE("White") }

@Serializable
enum class ClockAlarm(val label: String) { HIDDEN("Hidden"), TIME("Time"), LEFT("Time left") }

@Serializable
data class BedsideOptions(
    val ink: ClockInk = ClockInk.AMBER,
    val brightness: Int = 4,
    val keepMin: Int = 0,
    val analog: Boolean = false,
    val alarm: ClockAlarm = ClockAlarm.TIME,
    val battery: Boolean = false,
    val autoOpen: Boolean = false,
) {
    fun checked() {
        require(brightness in 1..25 && keepMin in durations)
    }

    /** Only hold the display awake for the chosen interval, measured across wall-clock changes. */
    fun stayOn(elapsed: Long, savingPower: Boolean): Boolean =
        elapsed >= 0 && !savingPower && (keepMin == 0 || elapsed < keepMin * MINUTE)

    companion object {
        val durations = listOf(5, 15, 30, 60, 0)
    }
}

/** Move the entire face each minute, including its labels, to avoid a fixed pattern on OLED screens. */
fun bedsideOffset(at: Long): Pair<Int, Int> {
    val minute = at / MINUTE
    return (minute.mod(5) - 2) * 4 to (minute.mod(7) - 3) * 6
}

fun Due.minutesUntil(at: Long) = ((this.at - at + MINUTE - 1) / MINUTE).coerceAtLeast(0).toInt()
