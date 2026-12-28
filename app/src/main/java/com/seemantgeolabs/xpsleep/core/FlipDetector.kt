package com.seemantgeolabs.xpsleep.core

/** Both faces must be stable so a tilt or a single knock cannot snooze an alarm. */
class FlipDetector {
    private var startFace = 0
    private var candidate = 0
    private var since = 0L
    private var sent = false

    fun update(atMs: Long, z: Float): Boolean {
        val side = when (z) {
            in 7.5f..12f -> 1
            in -12f..-7.5f -> -1
            else -> 0
        }
        if (side != candidate) {
            candidate = side
            since = atMs
        }
        if (sent || side == 0 || atMs - since < 450) return false
        if (startFace == 0) startFace = side
        sent = startFace != side
        return sent
    }
}
