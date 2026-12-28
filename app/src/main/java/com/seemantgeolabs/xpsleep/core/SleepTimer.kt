package com.seemantgeolabs.xpsleep.core

/** Snapshot only settings that this session is allowed to use. */
fun Preferences.forSession(nap: Boolean, auto: Boolean, smart: Boolean): Preferences = when {
    timerOnly -> withoutOptionalSensors().copy(motion = false, flipPause = false, light = false, detectUnlock = false, delayMin = 0, lucidMin = 0)
    auto -> withoutOptionalSensors().copy(motion = true, flipPause = motion && flipPause, delayMin = if (smart) 0 else delayMin)
    nap -> copy(delayMin = 0, lucidMin = 0)
    else -> this
}

/** A fixed nap must not gain extra time for readings the selected setup cannot provide. */
fun NapSettings.forSession(prefs: Preferences) =
    if (prefs.canMeasureRest) this else copy(waitForRest = false, smartMin = 0)

/** A timer records only the interval. Sleep totals require the owner's confirmation. */
internal fun Running.timerResult(stop: Long, events: List<Event>): Session {
    val total = ((stop - start) / 1000).toInt()
    val night = Night(start, stop, id, zone, Source.TIMER, nap = napMin > 0,
        goalMin = napMin.takeIf { it > 0 } ?: prefs.goalMin, sleepSec = 0, unknownSec = total,
        tags = finalTags(emptyList(), events), wakeHistory = events.wakeHistory())
    return Session(night, events = events).checked()
}

/** Preserve the recorded start, end, pauses and other markers when an estimate is changed. */
fun Session.withTimerEstimate(awakeMin: Int?): Session {
    val n = night
    require(n.source == Source.TIMER)
    val updated = if (awakeMin == null) n.copy(unknownSec = n.totalSec, sleepSec = 0)
    else {
        require(awakeMin in 0..n.totalSec / 60)
        n.copy(unknownSec = 0, sleepSec = n.totalSec - awakeMin * 60)
    }
    return copy(night = updated).checked()
}

/** Count only complete pause spans and a final pause that lasted to the end. */
fun Session.pausedSeconds(): Int {
    var since: Long? = null
    var millis = 0L
    for (event in events.sortedBy { it.at }) {
        if (event.type == EventType.PAUSE && since == null) since = event.at
        if (event.type == EventType.RESUME && since != null) {
            millis += event.at - since
            since = null
        }
    }
    if (since != null) millis += night.end - since
    return (millis / 1000).toInt()
}
