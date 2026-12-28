package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate

data class Streak(val start: LocalDate, val end: LocalDate) {
    val length get() = (end.toEpochDay() - start.toEpochDay() + 1).toInt()
}

/** Prefer the most recent streak when two runs have the same length. */
internal fun List<DayTotal>.bestStreak(
    qualifies: (DayTotal) -> Boolean,
    continues: (DayTotal, DayTotal) -> Boolean = { _, _ -> true },
): Streak? {
    var best: Streak? = null
    var first: LocalDate? = null
    var last: DayTotal? = null
    for (day in this) {
        if (!qualifies(day)) continue
        if (last == null || last.date.plusDays(1) != day.date || !continues(last, day)) first = day.date
        val current = Streak(requireNotNull(first), day.date)
        if (best == null || current.length >= best.length) best = current
        last = day
    }
    return best
}

/** Recompute from the owner's journal so exclusions, edits and deletions always take effect. */
class Milestones(index: JournalDays, val goal: Int, today: LocalDate) {
    private val days = index.through(today)
    val logged = days.size
    val first = days.firstOrNull()?.date
    val latest = days.lastOrNull()?.date
    val recorded = days.bestStreak({ true })
    val onTarget = days.bestStreak({ it.minutes >= goal })
    val routine = days.bestStreak({ it.main != null }) { left, right ->
        requireNotNull(left.main).similarTiming(requireNotNull(right.main))
    }?.takeIf { it.length > 1 }
    val rated = days.count { day -> day.nights.any { it.morningRating != null } }
    val dreams = days.count { day -> day.nights.any { it.dream.isNotBlank() } }
    val tagged = days.count { day -> day.nights.any { it.tags.isNotEmpty() } }
    val tracked = days.count { day -> day.nights.any { it.source == Source.TRACKED } }
    val goals = days.count { it.minutes >= goal }
    val next = listOf(1, 7, 14, 30, 60, 100, 180, 365).firstOrNull { it > logged } ?: (logged / 365 + 1) * 365
}
