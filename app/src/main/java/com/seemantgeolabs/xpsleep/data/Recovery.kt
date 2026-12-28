package com.seemantgeolabs.xpsleep.data

import com.seemantgeolabs.xpsleep.core.*

internal enum class Recovery { CHECKPOINT, LIMIT, DISCARD }

/** An expired recording can be closed from the journal, without starting a sensor service. */
internal fun Checkpoint.recover(at: Long, choice: Recovery): Session? = when (choice) {
    Recovery.DISCARD -> null
    Recovery.CHECKPOINT -> Analysis.finish(run, run.recoveryStop(at, lastTime), samples, events)
    Recovery.LIMIT -> {
        require(run.prefs.endRule.expires(run, at)) { "The time limit hasn’t passed. Review the session again." }
        val limit = run.finishLimit
        val markers = events.filterTo(mutableListOf()) { it.at in run.start..limit }
        markers += run.closingEvents(limit, markers, missingReadings = missingEnd(limit))
        Analysis.finish(run, limit, samples, markers)
    }
}

/** A note near the deadline says nothing about when motion measurements stopped. */
private fun Checkpoint.missingEnd(limit: Long): Boolean {
    if (!run.needsSensors) return false
    val last = samples.lastOrNull { it.at + it.seconds * 1000L <= limit + 999 }
    val end = last?.let { it.at + it.seconds * 1000L } ?: run.start
    return limit - end > 5000
}
