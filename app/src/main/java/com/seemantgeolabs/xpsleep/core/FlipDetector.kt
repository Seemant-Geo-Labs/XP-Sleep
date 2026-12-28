package com.seemantgeolabs.xpsleep.core

/** Sensor timestamps and Android's elapsed clock share an origin, including time asleep. */
internal fun Long.isRecentMotion(now: Long) = this >= 0 && now - this in 0 until 2_000L

/** Both faces must be stable so a tilt or a single knock cannot snooze an alarm. */
class FlipDetector {
    private var startFace = 0
    private var candidate = 0
    private var since = 0L
    private var sent = false
    private var last = -1L

    fun update(atMs: Long, z: Float): Boolean {
        if (sent || atMs <= last) return false
        if (atMs - last > 1000) {
            startFace = 0
            candidate = 0
        }
        last = atMs
        val side = when (z) {
            in 7.5f..12f -> 1
            in -12f..-7.5f -> -1
            else -> 0
        }
        if (side != candidate) {
            candidate = side
            since = atMs
        }
        if (side == 0 || atMs - since < 450) return false
        if (startFace == 0) startFace = side
        sent = startFace != side
        return sent
    }
}
