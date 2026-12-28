package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

internal const val MAX_WAKE_SECONDS = 24 * 60

@Serializable
enum class VibrationPattern(val label: String, private vararg val times: Long) {
    DOUBLE("Double", 0, 500, 550, 500, 1300),
    QUICK("Quick", 0, 160, 150, 160, 150, 160, 950),
    SLOW("Slow", 0, 650, 2300),
    HEARTBEAT("Heartbeat", 0, 110, 130, 260, 880),
    LONG("Long", 0, 1400, 900);

    fun waveform() = times.copyOf()
}

private val builtIn = listOf(Tone.CHIME, Tone.BIRDS, Tone.TIDE, Tone.PULSE, Tone.HARP, Tone.FLUTE)

@Serializable
enum class WakeBeat(val hz: Int) { OFF(0), HZ20(20), HZ40(40) }

internal val Tone.supportsBeat get() = this == Tone.SHUFFLE || this in builtIn

internal val Alarm.soundLabel get() =
    if (options.beat == WakeBeat.OFF) tone.label else "${tone.label} · ${options.beat.hz} Hz"

internal fun Alarm.withSound(sound: Tone, file: String = "") = copy(
    tone = sound, audioUri = file, vibrate = vibrate || sound == Tone.SILENT,
    options = if (sound.supportsBeat) options else options.copy(beat = WakeBeat.OFF),
)

/** The same occurrence keeps its tone if Android restarts alarm playback. */
fun Ring.playbackTone(): Tone {
    val tone = due.alarm.tone
    return if (tone == Tone.SHUFFLE) builtIn[occurrence.hashCode().mod(builtIn.size)] else tone
}

/** Leave at least ten seconds for both signals and five seconds at the chosen volume. */
private fun Alarm.stagger(seconds: Int) =
    if (vibrate && tone != Tone.SILENT) minOf(seconds * 1000L, ringDuration - 10_000) else 0L

val Alarm.delaySound get() = stagger(options.soundDelaySec)
val Alarm.delayVibration get() = stagger(options.vibrationDelaySec)
val Alarm.fadeMillis get() = minOf(fadeSec * 1000L, ringDuration - delaySound - 5000)

internal val Alarm.shortenedPlayback get() = tone != Tone.SILENT && (
    fadeMillis < fadeSec * 1000L || vibrate && maxOf(delaySound, delayVibration) <
        maxOf(options.soundDelaySec, options.vibrationDelaySec) * 1000L
)

fun Alarm.gainAt(elapsed: Long): Float {
    if (tone == Tone.SILENT || elapsed < delaySound) return 0f
    val fade = fadeMillis
    val factor = if (fade == 0L) 1f else ((elapsed - delaySound).toFloat() / fade).coerceIn(0.04f, 1f)
    return volume / 100f * factor
}
