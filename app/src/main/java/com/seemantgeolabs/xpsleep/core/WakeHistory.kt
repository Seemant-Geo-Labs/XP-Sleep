package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

/** A random occurrence ID links a ring to its response without retaining labels or dismissal tokens. */
@Serializable
data class WakeMark(
    val occurrence: String,
    val kind: AlarmKind,
    val earlySec: Int? = null,
    val snoozeMin: Int? = null,
) {
    fun checked(type: EventType): WakeMark = apply {
        require(occurrence.isId() && kind != AlarmKind.TEST)
        require(type in wakeEvents)
        require((type == EventType.SNOOZE) == (snoozeMin != null))
        require(snoozeMin == null || snoozeMin in 1..60)
        if (earlySec != null) {
            require(type == EventType.ALARM && kind in primaryKinds && earlySec in 0..7200)
        }
    }
}

val wakeEvents = setOf(EventType.ALARM, EventType.SNOOZE, EventType.DISMISS, EventType.TIMEOUT)
private val primaryKinds = setOf(AlarmKind.REGULAR, AlarmKind.NAP, AlarmKind.GOAL)

fun Ring.wakeMark(type: EventType, minutes: Int? = null): WakeMark {
    val alarm = due.alarm
    val early = when {
        type != EventType.ALARM || alarm.kind !in primaryKinds || alarm.smartMin == 0 -> null
        !smart -> 0
        else -> ((due.at - started).coerceIn(0, alarm.smartMin * MINUTE) / 1000).toInt()
    }
    return WakeMark(occurrence, alarm.kind, early, minutes).checked(type)
}

/** Only completed actions count. Snooze time is the requested delay, even if later cancelled. */
@Serializable
data class WakeHistory(
    val rings: Int,
    val snoozes: Int,
    val requestedMin: Int,
    val firstEarlySec: Int?,
) {
    fun checked() {
        require(rings in 1..MAX_EVENTS && snoozes in 0..rings)
        require(requestedMin in snoozes..60 * snoozes)
        require(firstEarlySec == null || firstEarlySec in 0..7200)
    }
}

fun List<Event>.wakeHistory(): WakeHistory? {
    val alarms = sortedBy { it.at }.filter { it.wake != null }
    val rings = alarms.filter { it.type == EventType.ALARM }.mapNotNull { it.wake }.associateBy { it.occurrence }
    if (rings.isEmpty()) return null
    val requested = alarms.filter { it.type == EventType.SNOOZE }.mapNotNull { it.wake }
        .filter { it.occurrence in rings }.distinctBy { it.occurrence }
    val first = rings.values.firstOrNull { it.kind in primaryKinds }
    return WakeHistory(rings.size, requested.size, requested.sumOf { requireNotNull(it.snoozeMin) }, first?.earlySec)
}

data class AlarmResponse(val ring: Ring, val next: Alarm?) {
    val snoozeMinutes get() = next?.takeIf { it.kind == AlarmKind.SNOOZE }
        ?.let { it.snoozedMin - ring.due.alarm.snoozedMin }
}
