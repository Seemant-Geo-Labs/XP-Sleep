package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate

/** A short test, an unconfirmed timer or a session without enough readings stays in the journal only. */
internal val Night.enoughData get() = totalSec >= 60 && unknownSec <= totalSec / 2 && hasSleepEstimate
val Night.eligible get() = !excluded && enoughData

/** Break ties by wake time so reordering the same journal cannot change a day's readings. */
private val mainOrder = compareBy<Night> { it.sleepSec }.thenBy { it.end }
internal fun List<Night>.mainSleep() = asSequence().filterNot { it.nap }.maxWithOrNull(mainOrder)

/** Adjacent splits share a boundary, never a second of sleep. */
fun Night.overlaps(other: Night) = id != other.id && start < other.end && end > other.start

/**
 * Scan intervals in start order, retaining the one that ends last. This catches
 * short naps nested in a longer recording and overlaps across different wake dates.
 */
fun overlappingIds(history: List<Night>): Set<String> = buildSet {
    var longest: Night? = null
    for (entry in history.filter { it.eligible }.sortedBy { it.start }) {
        val previous = longest
        if (previous != null && previous.overlaps(entry)) {
            add(previous.id)
            add(entry.id)
        }
        if (previous == null || entry.end > previous.end) longest = entry
    }
}

/** Select whole sleep days so a tag on a nap never hides the rest of that day's sleep. */
class JournalDays(history: List<Night>, val sleepDay: SleepDay = SleepDay()) {
    init { sleepDay.checked() }
    private val conflicts = overlappingIds(history)
    private val entries = history.filter { it.eligible }.groupBy(sleepDay::date)
    val first = entries.keys.minOrNull()
    val tags by lazy {
        entries.values.asSequence().flatten().flatMap { it.tags }.distinctBy(String::lowercase)
            .sortedWith(String.CASE_INSENSITIVE_ORDER).toList()
    }

    fun hasOverlap(date: LocalDate): Boolean = entries[date].orEmpty().any { it.id in conflicts }

    fun matches(date: LocalDate, tag: String?): Boolean {
        val key = tag?.lowercase() ?: return true
        return entries[date].orEmpty().any { it.hasTagKey(key) }
    }

    fun day(date: LocalDate, weight: Int = ReportOptions().durationWeight, tag: String? = null): DayTotal {
        val selected = if (hasOverlap(date) || !matches(date, tag)) emptyList() else entries[date].orEmpty()
        val minutes = (selected.sumOf { n -> n.sleepSec.toLong() } / 60).toInt()
        return DayTotal(date, minutes, selected.count { it.nap }, selected, weight)
    }

    fun through(date: LocalDate) = entries.keys.asSequence().filter { it <= date && !hasOverlap(it) }
        .sorted().map { day(it) }.toList()
}

/** Use the same whole-label lowercase mapping as the tag directory and bulk edits. */
internal fun Night.hasTagKey(key: String) = tags.any { it.lowercase() == key }
