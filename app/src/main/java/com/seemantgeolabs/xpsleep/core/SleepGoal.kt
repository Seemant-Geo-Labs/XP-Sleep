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
    init { goal.checked(); sleepDay.checked() }
    private val overlaps = if (goal.metric == GoalMetric.DURATION) overlappingIds(history) else emptySet()
    private val byDate = history.asSequence()
        .filter { it.eligible }
        .filter { sleepDay.date(it) in goal.from..minOf(goal.until, today) }
        .groupBy(sleepDay::date)
    val days = List(goal.days) { index ->
        val date = goal.from.plusDays(index.toLong())
        val entries = byDate[date].orEmpty()
        if (goal.metric == GoalMetric.BEDTIME) bedtime(date, entries) else duration(date, entries)
    }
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

    private fun bedtime(date: LocalDate, entries: List<Night>): GoalDay {
        val main = entries.filterNot { it.nap }.maxByOrNull { it.sleepSec }
        val delta = main?.let { ((goal.target - it.bedMinute + 720).mod(1440) - 720) * 60L }
        return GoalDay(date, delta)
    }

    private fun duration(date: LocalDate, entries: List<Night>): GoalDay {
        if (entries.isEmpty()) return GoalDay(date, null)
        if (entries.any { it.id in overlaps }) return GoalDay(date, null, conflict = true)
        return GoalDay(date, entries.sumOf { it.sleepSec.toLong() } - goal.target * 60L)
    }
}
