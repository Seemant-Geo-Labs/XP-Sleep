package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

@Serializable
enum class AwakeCause(val label: String) {
    MOTION("Strong movement"), PULSE("Sustained pulse rise"), BOTH("Movement and pulse rise"),
    BRIGHTNESS("Brighter room and activity"), SOUND("Louder room and activity"),
    MARKER("Awake marker"), UNLOCK("Phone unlock"), SNOOZE("Alarm snoozed");

    val isMarker get() = this == MARKER || this == UNLOCK || this == SNOOZE
}

@Serializable
data class AwakeSettings(
    val motion: Sensitivity = Sensitivity.NORMAL,
    val pulse: Sensitivity = Sensitivity.NORMAL,
    val light: Sensitivity = Sensitivity.OFF,
    val sound: Sensitivity = Sensitivity.OFF,
    val snooze: Boolean = false,
    val markerMin: Int = 2,
) {
    fun checked() {
        require(markerMin in 1..10)
    }

    fun marker(type: EventType, noticeUnlocks: Boolean): AwakeCause? = when (type) {
        EventType.WAKE -> AwakeCause.MARKER
        EventType.UNLOCK -> AwakeCause.UNLOCK.takeIf { noticeUnlocks }
        EventType.SNOOZE -> AwakeCause.SNOOZE.takeIf { snooze }
        else -> null
    }
}

private fun Sensitivity.threshold(low: Int, normal: Int, high: Int) = when (this) {
    Sensitivity.OFF -> Int.MAX_VALUE
    Sensitivity.LOW -> low
    Sensitivity.NORMAL -> normal
    Sensitivity.HIGH -> high
}

/** Compare with contiguous measurements only. Environmental changes alone do not identify who woke up. */
internal class AwakeDetection(
    private val settings: AwakeSettings,
    private val raw: Sample,
    private val previous: List<Sample>,
    private val scale: Double,
) {
    private val activity = (raw.activity ?: 0) * scale
    // Motion can remain continuous while a strap disconnects. Restart the pulse baseline independently.
    private val pulseHistory = previous.takeLastWhile { it.activityPulse != null }.mapNotNull { it.activityPulse }
    private val rise = raw.activityPulse?.let { bpm -> pulseHistory.mean()?.let { bpm - it } } ?: 0
    val restless = activity >= 18 || rise >= 12

    fun cause(): AwakeCause? {
        val level = settings.motion
        val sustained = level.threshold(65, 45, 30)
        val last = (previous.lastOrNull()?.activity ?: 0) * scale
        if (activity >= level.threshold(98, 82, 65) || activity >= sustained && last >= sustained) {
            return AwakeCause.MOTION
        }
        if (activity >= sustained && rise >= settings.pulse.threshold(16, 10, 7)) return AwakeCause.BOTH
        if (elevatedPulse()) return AwakeCause.PULSE
        if (!restless) return null
        if (increased(settings.light.threshold(100, 30, 10)) { it.lux }) return AwakeCause.BRIGHTNESS
        if (increased(settings.sound.threshold(25, 18, 12)) { it.db }) return AwakeCause.SOUND
        return null
    }

    private fun elevatedPulse(): Boolean {
        val pulse = raw.activityPulse ?: return false
        if (settings.pulse == Sensitivity.OFF || pulseHistory.size < 4) return false
        val last = pulseHistory.last()
        val prior = pulseHistory.dropLast(1)
        val baseline = prior.sorted()[prior.size / 2]
        val threshold = settings.pulse.threshold(30, 22, 15)
        return (minOf(pulse, last) - baseline) * 100 >= baseline * threshold
    }

    private fun increased(threshold: Int, read: (Sample) -> Int?): Boolean {
        if (threshold == Int.MAX_VALUE) return false
        val current = read(raw) ?: return false
        val prior = previous.takeLast(3).mapNotNull(read)
        return prior.size == 3 && current - prior.max() >= threshold
    }
}

/** Gaps split adjacent awake periods. Edits keep the original cause for a later reset. */
data class AwakePeriod(val range: IntRange, val seconds: Int, val reasons: Set<String>)

fun List<Sample>.awakePeriods(): List<AwakePeriod> {
    val result = mutableListOf<AwakePeriod>()
    var i = 0
    while (i < size) {
        if (this[i].phase != Phase.AWAKE) {
            i++
            continue
        }
        val start = i
        var duration = 0
        val reasons = linkedSetOf<String>()
        do {
            val s = this[i++]
            duration += s.seconds
            reasons += if (s.estimatedPhase != null) "Adjusted by hand" else s.awakeCause?.label ?: "Activity estimate"
        } while (i < size && this[i].phase == Phase.AWAKE && this[i].follows(this[i - 1]))
        result += AwakePeriod(start until i, duration, reasons)
    }
    return result
}

internal fun Sample.follows(previous: Sample) = at - (previous.at + previous.seconds * 1000L) in 0..5000

/** Restore the most recent explicit awake interval after an interrupted tracking service. */
class AwakeMarkers(private val prefs: Preferences, events: List<Event>) {
    private var cause: AwakeCause? = null
    private var since = 0L
    private var end = 0L

    init {
        for (event in events) record(event.type, event.at)
    }

    /** Close the previous interval before a later marker replaces its cause and deadline. */
    fun record(type: EventType, at: Long, beforeChange: () -> Unit = {}): Boolean {
        val marker = prefs.awake.marker(type, prefs.detectUnlock) ?: return false
        if (at < since) return false
        beforeChange()
        cause = marker
        since = at
        end = at + prefs.awake.markerMin * MINUTE
        return true
    }

    fun endAt(time: Long) = end.takeIf { time in since until it }
    fun at(time: Long) = cause.takeIf { endAt(time) != null }
}
