package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

/** Keep an alarm reserve. A small rebound in the reported level must not restart the sensors. */
@Serializable
data class Battery(val percent: Int, val charging: Boolean) {
    init {
        require(percent in 0..100)
    }

    fun conserve(reserve: Int, alreadySaving: Boolean): Boolean {
        if (charging || reserve == 0) return false
        return percent <= reserve || (alreadySaving && percent < reserve + 5)
    }

    companion object {
        fun read(level: Int, scale: Int, charging: Boolean): Battery? {
            if (scale < 1 || level !in 0..scale) return null
            return Battery((100L * level / scale).toInt(), charging)
        }
    }
}

val Running.needsSensors get() = !prefs.timerOnly && !savingPower && !paused

/** A missing reading should never undo an earlier low-battery decision. */
fun Running.conserve(battery: Battery?) =
    battery?.conserve(prefs.batteryReserve, savingPower) ?: savingPower
