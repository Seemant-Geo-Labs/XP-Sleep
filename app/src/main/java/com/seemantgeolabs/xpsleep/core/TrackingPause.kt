package com.seemantgeolabs.xpsleep.core

internal const val FLIP_PAUSE_MIN = 5
internal val pauseLengths = listOf(FLIP_PAUSE_MIN, 10, 15, 30, 60)

internal val Running.detectFlip get() = needsSensors && prefs.motion && prefs.flipPause

/** Reject an old control even if a later pause of this same session is already in progress. */
internal fun Running.changePause(at: Long, minutes: Int, revision: Int): Running? {
    if (!canResume(at) || revision != pauseRevision) return null
    if (minutes != 0 && (paused || minutes !in pauseLengths)) return null
    val until = if (minutes == 0) null else at + minutes * MINUTE
    return copy(paused = !paused, pauseRevision = pauseRevision + 1, resumeAt = until)
}

/** A timed break can outlast the session. Keep the requested duration in the checkpoint. */
internal val Running.pauseCheckAt: Long?
    get() = if (paused && resumeAt != null) minOf(resumeAt, finishLimit) else null

internal val Running.finishesDuringPause get() = pauseCheckAt == finishLimit

internal fun Running.resumeDue(at: Long) = paused && resumeAt != null && resumeAt < finishLimit && at >= resumeAt

/** Time spent waiting for Android after the requested pause is a measurement gap. */
internal fun Running.pauseEnd(at: Long) = minOf(at, pauseCheckAt ?: at)

internal val Running.pauseCheckElapsed: Long?
    get() = clock?.let { base -> pauseCheckAt?.minus(base.origin) }

/** A sensor checkpoint describes no activity after the last reading, except a requested timed break. */
internal fun Running.recoveryStop(at: Long, lastTime: Long): Long {
    val requested = when {
        prefs.timerOnly -> at
        paused && resumeAt != null -> pauseEnd(at)
        else -> lastTime
    }
    return stopAt(requested, lastTime)
}

/** Notes and clock corrections during a break do not move its start. Reuse any saved part of it. */
internal fun Running.pendingPause(stop: Long, samples: List<Sample>, markers: List<Event>): List<Sample> {
    if (!paused || prefs.timerOnly) return emptyList()
    val last = markers.lastOrNull { it.type == EventType.PAUSE || it.type == EventType.RESUME }
    if (last?.type != EventType.PAUSE) return emptyList()
    val written = samples.lastOrNull()?.let { it.at + it.seconds * 1000L } ?: start
    var cursor = maxOf(written, last.at)
    val until = pauseEnd(stop)
    return buildList {
        while (until - cursor >= 1000 && samples.size + size < MAX_SAMPLES) {
            val seconds = minOf(86_400L, (until - cursor) / 1000).toInt()
            add(Sample(cursor, seconds, Phase.PAUSED))
            cursor += seconds * 1000L
        }
    }
}

private fun Running.pendingResume(stop: Long, markers: List<Event>) = resumeAt?.takeIf { at ->
    resumeDue(stop) && markers.none { it.type == EventType.RESUME && it.at == at }
}

/** A pause end determines the recorded duration. Reserve its place before adding summary markers. */
internal fun Running.closingEvents(
    stop: Long, markers: List<Event>, battery: Battery? = null, missingReadings: Boolean = false,
): List<Event> {
    val slots = MAX_EVENTS - markers.size - if (pendingResume(stop, markers) != null) 1 else 0
    if (slots < 1 || markers.any { it.type == EventType.STOP && it.at == stop }) return emptyList()
    val missedRestart = !prefs.timerOnly && !savingPower && resumeDue(stop) && stop - pauseEnd(stop) > 5000
    return buildList {
        if (slots > 1 && (missingReadings || missedRestart) && markers.none { it.type == EventType.GAP && it.at == stop }) {
            add(Event(stop, EventType.GAP))
        }
        add(Event(stop, EventType.STOP, battery = battery))
    }
}

/** A recovered timer can be saved directly without ever reconnecting a sensor. */
internal fun Running.finishedMarkers(stop: Long, markers: List<Event>): List<Event> {
    val kept = markers.filterTo(mutableListOf()) { it.at in start..stop }
    val resume = pendingResume(stop, kept)
    if (resume != null && kept.size < MAX_EVENTS) {
        kept += Event(resume, EventType.RESUME, "Timed pause ended")
    }
    kept.sortWith(compareBy<Event> { it.at }.thenBy { it.type == EventType.STOP })
    return kept
}
