package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.temporal.IsoFields

/** Calendar week numbers can restart at 1 after week 53. Alternating weeks never restart. */
@Serializable
enum class AlarmWeeks(val label: String, val longestGap: Int) {
    EVERY("Every week", 7), ALTERNATE("Every other week", 14), ODD("Odd weeks", 14), EVEN("Even weeks", 21)
}

/** Calendar days follow the phone's current time zone, including on travel and DST days. */
@Serializable
data class RepeatRule(
    val firstShift: Long? = null,
    val onDays: Int = 2,
    val offDays: Int = 2,
    val resumeDay: Long? = null,
    /** A local date maps to a new minute, or null to skip just that date. */
    val exceptions: Map<Long, Int?> = emptyMap(),
    val weeks: AlarmWeeks = AlarmWeeks.EVERY,
    /** A date in the first active Monday–Sunday week for an alternating schedule. */
    val firstWeek: Long? = null,
) {
    companion object { const val MAX_CHANGES = 60 }

    fun validate(days: Int) {
        validateWeeks(days)
        firstShift.checkDay()
        require(firstShift == null || days == 127)
        require(onDays in 1..30 && offDays in 1..30)
        resumeDay.checkDay()
        require(resumeDay == null || days != 0)
        validateExceptions(days)
    }

    private fun validateExceptions(days: Int) {
        require(exceptions.size <= MAX_CHANGES && (days != 0 || exceptions.isEmpty()))
        for ((date, minute) in exceptions) {
            require(date in calendarDays)
            minute.checkRange(0..1439)
        }
    }

    private fun validateWeeks(days: Int) {
        require(weeks == AlarmWeeks.EVERY || days != 0 && firstShift == null)
        require((weeks == AlarmWeeks.ALTERNATE) == (firstWeek != null))
        firstWeek.checkDay()
    }

    private val firstMonday get() = firstWeek?.let { it - LocalDate.ofEpochDay(it).dayOfWeek.ordinal }

    fun begin(day: LocalDate): LocalDate {
        val rotation = firstShift ?: firstMonday ?: Long.MIN_VALUE
        val start = maxOf(day.toEpochDay(), resumeDay ?: Long.MIN_VALUE, rotation)
        return LocalDate.ofEpochDay(start)
    }

    fun enabled(day: LocalDate, days: Int): Boolean {
        if (firstShift == null) return days == 0 || days and (1 shl day.dayOfWeek.ordinal) != 0 && activeWeek(day)
        val offset = day.toEpochDay() - firstShift
        return offset >= 0 && offset % (onDays + offDays) < onDays
    }

    private fun activeWeek(day: LocalDate) = when (weeks) {
        AlarmWeeks.EVERY -> true
        AlarmWeeks.ALTERNATE -> {
            val offset = day.toEpochDay() - requireNotNull(firstMonday)
            offset >= 0 && offset % 14 < 7
        }
        AlarmWeeks.ODD -> day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) % 2 == 1
        AlarmWeeks.EVEN -> day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) % 2 == 0
    }

    // The first candidate may be past today. Each exception, quick skip and consumed day
    // can hide at most one complete rotation of a sparse schedule.
    val searchDays get() = (3L + exceptions.size) * if (firstShift == null) weeks.longestGap else onDays + offDays
}

/** Reconfirming a preset keeps the chosen date, skips and prior rings. A shift cycle also uses all seven bits. */
internal fun Alarm.withRepeatDays(selected: Int): Alarm {
    require(selected in 0..127)
    if (repeat.firstShift == null && selected == days) return this
    val rule = if (selected == 0) RepeatRule() else repeat.copy(firstShift = null)
    return restarted().copy(days = selected, date = null, repeat = rule)
}

@Serializable
data class SnoozeRule(
    val halve: Boolean = false,
    val budgetMin: Int = 0,
    val pastDeadline: Boolean = true,
    val editable: Boolean = false,
) {
    fun validate() {
        require(budgetMin in 0..240)
    }

    fun remaining(used: Int): Int =
        if (budgetMin == 0) 60 else (budgetMin - used).coerceIn(0, 60)

    fun duration(base: Int, count: Int, shorter: Boolean): Int = when {
        halve -> (base shr count).coerceAtLeast(1)
        shorter -> (base - count).coerceAtLeast(1)
        else -> base
    }
}

/** The earliest alarm deadline always wins, even when a power nap uses a smart window. */
@Serializable
data class NapSettings(
    val duration: Int = 20,
    val waitForRest: Boolean = false,
    val smartMin: Int = 0,
    val useDefaults: Boolean = false,
) {
    fun checked(): NapSettings = apply {
        require(duration in 5..180 && smartMin in 0..60)
    }

    val waitMin get() = if (waitForRest) 15 else 0
    fun durationEnd(start: Long) = start + duration * MINUTE
    fun deadline(start: Long) = durationEnd(start) + (waitMin + smartMin) * MINUTE

    fun toAlarm(start: Long, prefs: Preferences): Alarm {
        checked()
        val base = if (useDefaults) prefs.newAlarm() else Alarm(fadeSec = 10, snoozes = 1)
        return base.countdown(AlarmKind.NAP, deadline(start), smartMin)
    }
}

/** Tracking starts now, so countdowns never start another session or send bedtime reminders. */
internal fun Alarm.countdown(kind: AlarmKind, deadline: Long, window: Int) = copy(
    kind = kind, fixed = deadline, smartMin = window,
    options = options.copy(durationMin = 0, bedtimeRule = BedtimeRule.CUSTOM, extraRestMin = 0,
        smartStart = false, goalFirst = kind == AlarmKind.GOAL && window > 0),
)
