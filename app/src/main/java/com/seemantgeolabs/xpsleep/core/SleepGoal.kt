package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import kotlin.math.roundToLong

@Serializable
enum class GoalMetric { DURATION, BEDTIME }

internal fun Preferences.withChallenge(expected: SleepGoal?, updated: SleepGoal?): Preferences {
    require(personalGoal == expected) { "Your challenge changed. Review it and try again." }
    return copy(personalGoal = updated)
}

/** A dated personal target, independent of the alarm and bedtime reminder settings. */
@Serializable
data class SleepGoal(
    val metric: GoalMetric,
    val target: Int,
    val firstDay: Long,
    val days: Int,
    val reason: String = "",
) {
    val from get() = LocalDate.ofEpochDay(firstDay)
    val until get() = from.plusDays(days - 1L)
    val required get() = (days * 7 + 9) / 10

    fun restart(today: LocalDate) = copy(firstDay = today.plusDays(1).toEpochDay()).checked()

    fun checked(): SleepGoal = apply {
        require(days in listOf(7, 14, 30) && firstDay in calendarDays)
        require(reason.length <= 140)
        require(if (metric == GoalMetric.DURATION) target in 60..960 else target in 0..1439)
    }
}

enum class GoalState { UPCOMING, WAITING, ACTIVE, REACHED, SHORT, INCOMPLETE }
data class GoalDay(val date: LocalDate, val changeSec: Long?, val conflict: Boolean = false)

/** Positive values mean longer sleep or an earlier bedtime. Missing evidence contributes nothing. */
class GoalProgress(val goal: SleepGoal, history: List<Night>, today: LocalDate, sleepDay: SleepDay = SleepDay()) {
    val days = goal.checked().progress(history, today, sleepDay)
    val elapsedDays = days.count { it.date <= today }
    val conflicts = days.count { it.conflict }
    private val deltas = days.mapNotNull { it.changeSec }
    val recorded = deltas.size
    val required = goal.required
    val onTarget = deltas.count { it >= 0 }
    val balanceSec = deltas.sum()
    val dailyChangeSec = if (recorded == 0) null else deltas.average().roundToLong()
    val state = when {
        today < goal.from -> GoalState.UPCOMING
        today <= goal.until -> if (recorded == 0) GoalState.WAITING else GoalState.ACTIVE
        recorded < required -> GoalState.INCOMPLETE
        balanceSec >= 0 -> GoalState.REACHED
        else -> GoalState.SHORT
    }

    /** A nap never contributes to a bedtime challenge, even when it overlaps a main sleep. */
    private fun SleepGoal.progress(history: List<Night>, today: LocalDate, sleepDay: SleepDay): List<GoalDay> {
        val journal = JournalDays(if (metric == GoalMetric.BEDTIME) history.filterNot { it.nap } else history, sleepDay)
        return List(days) { index ->
            val date = from.plusDays(index.toLong())
            when {
                date > today -> GoalDay(date, null)
                journal.hasOverlap(date) -> GoalDay(date, null, conflict = true)
                else -> GoalDay(date, change(journal.day(date)))
            }
        }
    }

    private fun SleepGoal.change(day: DayTotal): Long? = when {
        day.nights.isEmpty() -> null
        metric == GoalMetric.DURATION -> day.nights.sumOf { it.sleepSec.toLong() } - target * 60L
        else -> ((target - requireNotNull(day.main).bedMinute + 720).mod(1440) - 720) * 60L
    }
}
