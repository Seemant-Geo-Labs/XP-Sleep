package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

@Serializable
enum class CueMode(val label: String) {
    VIBRATE("Vibration"), BEEP("Sound"), BOTH("Both")
}

@Serializable
data class Cue(
    val mode: CueMode,
    val pulses: Int,
    val volume: Int = 15,
    val vibrationMs: Int = 300,
) {
    fun checked() {
        require(pulses in 1..5 && volume in 1..40 && vibrationMs in 100..500)
    }
}

@Serializable
data class CueSettings(
    val dream: Cue = Cue(CueMode.BEEP, 3, volume = 18),
    val dreamCount: Int = 1,
    val dreamGapMin: Int = 90,
    val quietMin: Int = 2,
    val snore: Cue = Cue(CueMode.VIBRATE, 1),
    val snoreCount: Int = 2,
    val snoreGapMin: Int = 5,
    val snoreLimit: Int = 12,
) {
    fun checked() {
        dream.checked()
        snore.checked()
        require(dreamCount in 1..4 && dreamGapMin in 30..180 && quietMin in 1..5)
        require(snoreCount in 2..5 && snoreGapMin in 5..60 && snoreLimit in 1..30)
    }
}

private fun Running.canCue(at: Long) = needsSensors && at in delayUntil until finishLimit

/** Count only new detections in the last 90 seconds, after the latest break. */
fun Running.snoreCue(at: Long, events: List<Event>): Cue? {
    if (!prefs.nudge || !canCue(at)) return null
    val options = prefs.cues
    val sent = events.filter { it.type == EventType.NUDGE }
    if (sent.size >= options.snoreLimit || sent.any { at - it.at < options.snoreGapMin * MINUTE }) return null
    val edge = events.lastOrNull { it.type == EventType.RESUME || it.type == EventType.GAP || it.type == EventType.POWER }?.at
    val start = maxOf(at - 90_000, edge ?: delayUntil)
    val distinct = events.asSequence().filter { it.at in start..at && it.type == EventType.SNORE }
        .map { it.at }.distinct().count()
    return options.snore.takeIf { distinct >= options.snoreCount }
}

/** This is a timed cue during measured rest. It makes no prediction about REM. */
fun Running.dreamCue(at: Long, samples: List<Sample>, events: List<Event>): Cue? {
    if (prefs.lucidMin == 0 || napMin > 0 || !canCue(at) || at - start < prefs.lucidMin * MINUTE) return null
    val options = prefs.cues
    val sent = events.filter { it.type == EventType.DREAM }
    if (sent.size >= options.dreamCount || sent.any { at - it.at < options.dreamGapMin * MINUTE }) return null
    val rest = Analysis.quietPeriod(samples, at)
    return options.dream.takeIf { rest.sumOf { it.seconds } >= options.quietMin * 60 }
}
