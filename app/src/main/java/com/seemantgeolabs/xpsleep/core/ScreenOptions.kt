package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.time.ZoneId

@Serializable
enum class StartScreen(val label: String) {
    SLEEP("Sleep"), ALARMS("Alarms"), SOUNDS("Sounds"), JOURNAL("Journal"), TRENDS("Trends")
}

@Serializable
enum class MorningScreen(val label: String) {
    REPORT("Sleep report"), JOURNAL("Journal"), TRENDS("Trends"), SLEEP("Stay on Sleep")
}

@Serializable
enum class AlarmOrder(val label: String) {
    NEXT("Next to ring"), TIME("Time of day")
}

@Serializable
data class ScreenOptions(
    val start: StartScreen = StartScreen.SLEEP,
    val morning: MorningScreen = MorningScreen.REPORT,
    val rateFirst: Boolean = false,
    val reportNotification: Boolean = true,
    val alarmOrder: AlarmOrder = AlarmOrder.NEXT,
) {
    fun firstPage(active: Boolean) = if (active) StartScreen.SLEEP else start

    fun askForRating(night: Night) = rateFirst && night.morningRating == null &&
        (night.source == Source.TRACKED || night.source == Source.TIMER)
}

/** Changing the list order never changes the system alarm or the seven-day calendar. */
fun List<Alarm>.ordered(
    order: AlarmOrder, at: Long, zone: ZoneId = ZoneId.systemDefault(), deadlines: Map<String, Long> = emptyMap(),
): List<Alarm> {
    fun next(alarm: Alarm) = deadlines[alarm.id] ?: alarm.next(at, zone) ?: Long.MAX_VALUE
    if (order == AlarmOrder.NEXT) return sortedBy(::next)
    fun minute(alarm: Alarm) = alarm.fixed?.local(zone)?.toLocalTime()?.minutes() ?: alarm.minute
    return sortedWith(compareBy(::minute, ::next))
}
