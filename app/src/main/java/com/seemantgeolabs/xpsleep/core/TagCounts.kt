package com.seemantgeolabs.xpsleep.core

private val suffix = Regex("""_(0|[1-9][0-9]{0,2})[xX]\z""")

/** Preserve exact journal labels, including spelling from Sleep as Android, until the owner edits a count. */
internal class TagCount(val label: String) {
    private val match = suffix.find(label)?.takeIf { label.substring(0, it.range.first).validTagName() }
    val name = match?.let { label.substring(0, it.range.first) } ?: label
    val key = name.lowercase()
    val amount = match?.groupValues?.get(1)?.toInt() ?: 1
    val display = if (match == null) name else "$name ×$amount"

    /** A count of zero is explicit. An absent tag provides no information about quantity. */
    fun changed(next: Int): String? {
        if (next !in 0..999 || !name.validTagName() || suffix.containsMatchIn(name)) return null
        val updated = if (next == 1) name else "${name}_${next}x"
        return updated.takeIf { it.length <= 40 }
    }
}

/** Keep selected amounts in the original chip positions. Never silently merge ambiguous imported labels. */
internal class TagSelection(private val labels: List<String>, suggestions: List<String>) {
    val chosen = labels.map(::TagCount)
    private val groups = chosen.groupBy { it.key }
    val options = (suggestions.mapNotNull { label ->
        val option = TagCount(label)
        val selected = groups[option.key]
        if (selected == null) option else selected.singleOrNull()
    } + chosen).distinctBy { it.label.lowercase() }

    fun adjust(tag: TagCount, next: Int): List<String>? {
        if (groups[tag.key]?.singleOrNull()?.label != tag.label) return null
        val replacement = tag.changed(next) ?: return null
        return labels.map { if (it == tag.label) replacement else it }
    }
}

internal data class CountReading(val amount: Int, val mean: PeriodMean)

internal class CountComparison(val name: String, private val days: Map<Int, List<DayTotal>>) {
    val nights = days.values.sumOf { it.size }

    /** Retain a measure only if two or more amounts have at least two usable readings each. */
    val readings by lazy {
        TrendMetric.entries.mapNotNull { metric ->
            val rows = days.mapNotNull { (amount, group) ->
                metric.nightMean(group)?.let { CountReading(amount, it) }
            }
            if (rows.size < 2) null else metric to rows
        }.toMap()
    }
}

/** Use only the longest main sleep on each date. A tag with two different counts is ambiguous. */
internal fun Trends.countComparisons(): List<CountComparison> {
    val names = linkedMapOf<String, String>()
    val byTag = mutableMapOf<String, MutableMap<Int, MutableList<DayTotal>>>()
    for (day in logged) {
        val main = day.main ?: continue
        val groups = main.tags.distinctBy(String::lowercase).map(::TagCount).groupBy { it.key }
        for ((key, tags) in groups) {
            val tag = tags.singleOrNull() ?: continue
            names.putIfAbsent(key, tag.name)
            byTag.getOrPut(key) { sortedMapOf() }.getOrPut(tag.amount) { mutableListOf() }.add(day)
        }
    }
    return names.mapNotNull { (key, name) ->
        val groups = byTag.getValue(key).filterValues { it.size >= 2 }
        if (groups.size < 2) null else CountComparison(name, groups)
    }.sortedByDescending { it.nights }
}
