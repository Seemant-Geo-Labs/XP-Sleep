package com.seemantgeolabs.xpsleep.core

enum class Correction(val label: String, val phase: Phase?) {
    AWAKE("Awake", Phase.AWAKE), REST("Asleep", Phase.QUIET), RESET("Use estimate", null)
}

/** Corrections keep the original estimate and sensor measurements. Gaps remain unmeasured. */
object Timeline {
    fun recalculate(session: Session): Session {
        val n = session.night
        val run = Running(n.start, Preferences(goalMin = n.goalMin), id = n.id, zone = n.zone)
        val summary = Analysis.finish(run, n.end, session.samples, session.events).night
        return session.copy(night = summary.copy(
            source = n.source, nap = n.nap, note = n.note, tags = n.tags, dream = n.dream, rating = n.rating,
            ratedZero = n.ratedZero, excluded = n.excluded,
        )).checked()
    }

    fun correct(session: Session, range: IntRange, correction: Correction): Session {
        require(session.night.source == Source.TRACKED)
        require(!range.isEmpty() && range.first >= 0 && range.last <= session.samples.lastIndex)
        val corrected = session.samples.mapIndexed { i, sample ->
            if (!sample.measured || i !in range) sample else {
                val original = sample.estimatedPhase ?: sample.phase
                val next = correction.phase ?: original
                sample.copy(phase = next, estimatedPhase = original.takeIf { it != next })
            }
        }
        return recalculate(session.copy(samples = corrected))
    }

    /** Split at a sample boundary. A marker on that boundary belongs to the second part only. */
    fun split(session: Session, index: Int): Pair<Session, Session> {
        val n = session.night
        require(n.source == Source.TRACKED && index in 1..session.samples.lastIndex)
        val at = session.samples[index].at
        require(at - n.start >= 1000 && n.end - at >= 1000) { "Choose a split further from the edge." }
        val (first, last) = session.events.partition { it.at < at }
        val left = recalculate(session.copy(night = n.copy(end = at), samples = session.samples.take(index), events = first))
        val right = recalculate(session.copy(night = n.copy(start = at, id = newId(), note = "", dream = "").rated(null),
            samples = session.samples.drop(index), events = last))
        return left to right
    }

    fun compatible(first: Night, second: Night): Boolean {
        if (first.id == second.id || first.source != Source.TRACKED || second.source != Source.TRACKED) return false
        return first.end <= second.start && second.end - first.start <= MAX_NIGHT && first.zone == second.zone &&
            first.clipCount + second.clipCount <= MAX_CLIPS
    }

    fun merge(first: Session, second: Session): Session {
        val a = first.night
        val b = second.night
        require(compatible(a, b)) { "Choose two separate recordings in the same time zone within 48 hours." }
        require(first.samples.isNotEmpty() && second.samples.isNotEmpty()) { "Both entries need a timeline." }
        val tags = (a.tags + b.tags).distinctBy(String::lowercase)
        require(tags.size <= 32) { "Remove some tags before joining these recordings." }
        val events = first.events + second.events
        val samples = first.samples + second.samples
        require(events.size <= MAX_EVENTS && samples.size <= MAX_SAMPLES) { "The combined timeline is too large." }
        val night = a.copy(end = b.end, tags = tags, note = join(a.note, b.note), dream = join(a.dream, b.dream),
            excluded = a.excluded || b.excluded,
            nap = a.nap && b.nap, goalMin = if (a.nap && !b.nap) b.goalMin else a.goalMin)
            .rated(a.morningRating ?: b.morningRating)
        return recalculate(Session(night, samples, events.sortedBy { it.at }, first.requested + second.requested))
    }

    private fun join(a: String, b: String): String {
        val text = listOf(a, b).filter(String::isNotEmpty).joinToString("\n\n")
        require(text.length <= 16_000) { "Shorten the notes or dream before joining these recordings." }
        return text
    }
}
