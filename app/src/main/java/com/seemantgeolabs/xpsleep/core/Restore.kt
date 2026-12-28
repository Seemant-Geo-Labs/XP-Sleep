package com.seemantgeolabs.xpsleep.core

/** A matching ID AND start time lets a full backup replace a prior summary-only CSV import. */
data class RestoreOptions(
    val preferences: Boolean = false,
    val alarms: Boolean = false,
    val sensors: Boolean = false,
    val recordClips: Boolean = false,
    val automation: Boolean = false,
    val replaceMatches: Boolean = false,
    val audio: Boolean = true,
) {
    fun restoredPreferences(saved: Preferences): Preferences {
        require(preferences)
        val safe = if (sensors) saved.copy(clips = saved.clips && recordClips) else saved.withoutOptionalSensors()
        return if (automation) safe else safe.copy(autoTrack = false, autoSound = false, flipPause = false, lucidMin = 0, nudge = false,
            alarmDefaults = safe.alarmDefaults.withoutAutoStart(), bedside = safe.bedside.copy(autoOpen = false))
    }

    fun restoredAlarms(saved: List<Alarm>): List<Alarm> {
        require(alarms)
        return if (automation) saved else saved.map { it.withoutAutoStart() }
    }

    private fun Alarm.withoutAutoStart() = copy(options = options.copy(smartStart = false))
}

class RestorePlan(private val existing: List<Night>, batch: ImportBatch) {
    val additions: List<Night>
    val matches: List<Night>
    val conflicts: Int
    val localClips: Int

    init {
        val ids = existing.associateBy { it.id }
        val times = existing.mapTo(mutableSetOf()) { it.start }
        additions = batch.nights.filter { it.id !in ids && it.start !in times }
        matches = if (batch.info == null) emptyList() else batch.nights.filter { ids[it.id]?.start == it.start }
        conflicts = batch.nights.size - additions.size - matches.size + batch.repeated
        localClips = matches.sumOf { ids.getValue(it.id).clipCount }
    }

    fun pending(options: RestoreOptions) = if (options.replaceMatches) additions + matches else additions

    fun overlappingCount(replace: Boolean): Int {
        val pending = pending(RestoreOptions(replaceMatches = replace))
        if (pending.isEmpty()) return 0
        val replaced = if (replace) matches.mapTo(mutableSetOf()) { it.id } else emptySet()
        val overlaps = overlappingIds(existing.filterNot { it.id in replaced } + pending)
        return pending.count { it.id in overlaps }
    }
}
