package com.seemantgeolabs.xpsleep.core

/** Keep the original record as the source of every observation, even when a summary came from CSV. */
class JournalEdit(private val original: Session, private val draft: Night, private val awakeMinutes: Int) {
    private val saved = original.night
    private val changed = draft.start != saved.start || draft.end != saved.end
    private val recorded = saved.source == Source.TRACKED && original.samples.isNotEmpty()
    private val manual = saved.source == Source.MANUAL
    val trimming = changed && recorded
    val canChangeTimes = recorded || manual && canMove()

    val removedClips: List<Event> get() =
        original.events.filter { it.clip != null && it.at !in draft.start..draft.end }

    fun problem(at: Long): String? = when {
        draft.start !in 0..LAST_START -> "Choose a start date between 1970 and 2100."
        draft.end <= draft.start -> "End must come after start. Check the dates."
        draft.end - draft.start !in 1000..MAX_NIGHT -> "The interval must be between one second and 48 hours."
        draft.end > at + MINUTE && draft.end != saved.end -> "Choose an end time in the past."
        !changed -> null
        !canChangeTimes -> "Keep the original times for this entry."
        manual -> null
        draft.start < saved.start || draft.end > saved.end -> "Recorded intervals can only be shortened."
        else -> null
    }

    private fun canMove() = original.events.isEmpty() && original.samples.isEmpty() &&
        saved.unknownSec == 0 && saved.quietHrv == null && saved.latencySec == null && saved.snoreSec == null

    fun save(tags: String, at: Long): Session {
        val error = problem(at)
        require(error == null) { error.orEmpty() }
        val edited = when {
            manual -> manualSession()
            trimming -> Analysis.trim(original, draft.start, draft.end)
            else -> original
        }
        return edited.copy(night = edited.night.copy(nap = draft.nap, rating = draft.rating, ratedZero = draft.ratedZero, tags = updatedTags(tags),
            note = draft.note, dream = draft.dream, excluded = draft.excluded)).checked()
    }

    private fun manualSession(): Session {
        if (!changed && awakeMinutes == saved.awakeMinutes) return original
        val duration = draft.totalSec - saved.unknownSec
        val awake = awakeMinutes.coerceIn(0, duration / 60)
        return original.copy(night = saved.copy(start = draft.start, end = draft.end, sleepSec = duration - awake * 60))
    }

    private fun updatedTags(input: String): List<String> {
        val chosen = if (input == saved.tags.joinToString(", ")) saved.tags else parseTags(input)
        if (draft.note == saved.note) return chosen
        val used = (chosen + hashtags(saved.note)).mapTo(mutableSetOf(), String::lowercase)
        val added = hashtags(draft.note).filterNot { it.lowercase() in used }
        return (chosen + added).take(32)
    }
}

val Night.awakeMinutes get() = (totalSec - sleepSec - unknownSec).coerceAtLeast(0) / 60
