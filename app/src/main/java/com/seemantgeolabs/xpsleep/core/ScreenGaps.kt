package com.seemantgeolabs.xpsleep.core

enum class DisplayChange { OFF, ON, RESTART }

data class DisplayEvent(val at: Long, val change: DisplayChange)

/** A possible interval to review. Screen inactivity alone cannot establish sleep. */
data class ScreenGap(val start: Long, val end: Long, val interactiveMs: Long = 0) {
    val awakeMin get() = ((interactiveMs + MINUTE - 1) / MINUTE).toInt()
    val offMin get() = ((end - start - interactiveMs) / MINUTE).toInt()

    fun fill(draft: Night): Night {
        require(draft.source == Source.MANUAL && usable)
        val total = ((end - start) / 1000).toInt()
        return draft.copy(start = start, end = end, sleepSec = total - awakeMin * 60).checked()
    }

    internal val usable get() = interactiveMs in 0..30 * MINUTE && end - start in 2 * HOUR..16 * HOUR && offMin >= 120
}

/** Pair consecutive screen-off and screen-on events. Reject incomplete pairs and split at restarts. */
class ScreenGaps(private val since: Long, private val until: Long) {
    private val gaps = mutableListOf<ScreenGap>()
    private var off: Long? = null
    private var current: ScreenGap? = null
    private var last = since

    init {
        require(since >= 0 && until - since in 1..7 * DAY)
    }

    fun add(event: DisplayEvent) {
        val (at, change) = event
        if (at !in last..until) {
            finish()
            off = null
            last = maxOf(last, at.coerceAtMost(until))
            return
        }
        last = at
        when (change) {
            DisplayChange.OFF -> off = at
            DisplayChange.ON -> {
                off?.let { pair(it, at) }
                off = null
            }
            DisplayChange.RESTART -> {
                finish()
                off = null
            }
        }
    }

    private fun pair(start: Long, end: Long) {
        val prev = current
        val on = start - (prev?.end ?: start)
        if (end - start < 10 * MINUTE) {
            finish()
            return
        }
        if (prev != null && on in 0..5 * MINUTE && end - prev.start <= 16 * HOUR &&
            prev.interactiveMs + on <= 30 * MINUTE) {
            current = ScreenGap(prev.start, end, prev.interactiveMs + on)
        } else {
            finish()
            current = ScreenGap(start, end)
        }
    }

    private fun finish() {
        current?.takeIf { it.usable }?.let(gaps::add)
        current = null
    }

    fun suggestions(history: List<Night>): List<ScreenGap> {
        finish()
        return gaps.asReversed().filter { gap ->
            history.none { it.start < gap.end && it.end > gap.start }
        }
    }
}
