package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.time.Instant
import kotlin.math.floor

@Serializable
enum class TagSource { SOUNDS, SENSORS, LIGHT, MOON }

private val hashtag = Regex("""#([\p{L}\p{M}\p{N}\p{So}\p{Sk}\u200d_-]+)""")

fun hashtags(note: String) = hashtag.findAll(note).map { it.groupValues[1].limitedTo(40) }
    .distinctBy(String::lowercase).take(32).toList()

/** Use journal order to break frequency ties and keep the most recent spelling. */
fun suggestedTags(favorites: List<String>, history: List<Night>, limit: Int = 6): List<String> {
    val frequent = journalTags(favorites, history).filter { !it.favorite && it.entries >= 2 }
        .sortedByDescending { it.entries }.take(limit)
    return favorites + frequent.map { it.name }
}

/** Eight approximate phase names using a known new moon and the mean synodic month. */
private val referenceMoon = Instant.parse("2000-01-06T18:14:00Z").toEpochMilli()
private val phases = listOf("New moon", "Waxing crescent", "First quarter", "Waxing gibbous",
    "Full moon", "Waning gibbous", "Last quarter", "Waning crescent")

internal fun moonTag(at: Long): String {
    val turns = (at - referenceMoon) / (29.530588853 * DAY)
    return phases[floor(turns * 8 + 0.5).toInt().mod(8)]
}

private fun lightTag(samples: List<Sample>): String? {
    val lights = samples.mapNotNull { it.lux }.sorted()
    if (lights.size < 3) return null
    val median = (lights[(lights.size - 1) / 2] + lights[lights.size / 2]) / 2.0
    return when {
        median < 3 -> "Dark room"
        median < 20 -> "Dim room"
        else -> "Bright room"
    }
}

private val soundNames = SoundCategory.entries.associate { it.type to it.label } + (EventType.NOISE to "Loud sound")

/** Add optional tags once on completion. Subsequent edits never put a removed tag back. */
internal fun Running.finalTags(samples: List<Sample>, events: List<Event>): List<String> = buildList {
    addAll(tags)
    val included = prefs.autoTags
    if (TagSource.SOUNDS in included) addAll(events.mapNotNull { soundNames[it.type] }.distinct())
    if (TagSource.SENSORS in included) {
        if (samples.any { it.movement != null }) add("Motion")
        if (samples.any { it.echo != null }) add("Sonar")
        if (samples.any { it.bpm != null || it.oxygen != null }) add("Bluetooth")
    }
    if (TagSource.LIGHT in included) lightTag(samples)?.let(::add)
    if (TagSource.MOON in included) add(moonTag(start))
}.distinctBy(String::lowercase).take(32)
