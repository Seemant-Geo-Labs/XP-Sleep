package com.seemantgeolabs.xpsleep.core

/** Keep each filter in chronological order without composing a whole night of readings. */
class EventIndex(events: List<Event>) {
    private val items = events.sortedBy { it.at }
    private val groups = linkedMapOf<String, List<Event>>()
    private val byType = items.groupBy { it.type }
    val choices get() = groups.keys.toList()

    init {
        groups["All"] = items
        put("Clips", items.filter { it.clip != null })
        put("Starred", items.filter { it.starred })
        put("Markers", byType[EventType.NOTE])
        put("Awake", items.filter { it.type == EventType.WAKE || it.type == EventType.UNLOCK })
        put("Alarms", items.filter { it.type in wakeEvents })
        for (category in SoundCategory.entries) put(category.label, byType[category.type])
        put("Loud sounds", byType[EventType.NOISE])
        put("Snore cues", byType[EventType.NUDGE])
        put("Dream cues", byType[EventType.DREAM])
        put("Interruptions", byType[EventType.GAP])
        put("Clock changes", byType[EventType.CLOCK])
        put("Battery reserve", byType[EventType.POWER])
        if (EventType.IMPORT in byType) {
            val (vitals, rest) = items.partition { it.isVitalReading() }
            if (vitals.isNotEmpty() && rest.isNotEmpty()) {
                put("Imported readings", vitals)
                put("Other events", rest)
            }
        }
    }

    private fun put(name: String, matching: List<Event>?) {
        if (!matching.isNullOrEmpty()) groups[name] = matching
    }

    fun forFilter(filter: String) = groups[filter] ?: items
}
