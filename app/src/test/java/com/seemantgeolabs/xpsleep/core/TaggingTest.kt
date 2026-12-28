package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class TaggingTest {
    private val start = Instant.parse("2026-12-25T23:00:00Z").toEpochMilli()
    private val samples = (0..2).map {
        Sample(start + it * MINUTE, 60, Phase.QUIET, movement = it, bpm = 65, echo = 21, lux = 1, db = -66)
    }
    private val types = listOf(EventType.SNORE, EventType.TALK, EventType.SNORE, EventType.ALARM, EventType.NOISE)
    private val events = types.mapIndexed { i, type -> Event(start + i * 1000, type) }
    private val prefs = Preferences(autoTags = TagSource.entries.toSet())

    @Test fun userTagsComeFirstAndAutomaticTagsNeedBothConsentAndEvidence() {
        val manual = listOf("Outside", "snoring")
        val initial = Running(start, Preferences(), tags = manual)
        val end = start + 3 * MINUTE
        assertEquals(manual, Analysis.finish(initial, end, samples, events).night.tags)
        val enabled = initial.copy(prefs = prefs)
        val n = Analysis.finish(enabled, end, samples, events).night
        assertEquals(manual + listOf("Speech", "Loud sound", "Motion", "Sonar", "Bluetooth", "Dark room",
            moonTag(start)), n.tags)
        assertEquals(manual + moonTag(start), Analysis.finish(enabled, end, emptyList(), emptyList()).night.tags)
        val original = Analysis.finish(enabled, end, samples, events)
        assertEquals(n.tags, Timeline.correct(original, 0..1, Correction.AWAKE).night.tags)
        val max = List(32) { "tag $it" }
        assertEquals(max, Analysis.finish(enabled.copy(tags = max), end, samples, events).night.tags)
        assertEquals(prefs, json.decodeFromString<Preferences>(json.encodeToString(prefs)).checked())
    }

    @Test fun lightUsesMedianAndSensorsReflectWhatActuallyWorked() {
        val options = Preferences(autoTags = setOf(TagSource.LIGHT, TagSource.SENSORS))
        val r = Running(start, options)
        fun tags(lux: List<Int?>): List<String> = r.finalTags(lux.map { Sample(start, 15, Phase.UNKNOWN, lux = it) }, emptyList())
        assertTrue(tags(listOf(null, null, 3)).isEmpty())
        assertTrue(tags(listOf(0, 1)).isEmpty())
        assertEquals(listOf("Dim room"), tags(listOf(3, 3, 3)))
        assertEquals(listOf("Bright room"), tags(listOf(20, 20, 20)))
        assertEquals(listOf("Dark room"), tags(listOf(2, 0, 3000)))
        assertEquals(listOf("Dim room"), tags(listOf(3, 4, 20)))
        assertEquals(listOf("Dim room"), tags(listOf(19, 19, 19)))
        assertEquals(listOf("Bright room"), tags(listOf(20, 40, 1)))
        assertEquals(listOf("Bluetooth"), r.finalTags(listOf(Sample(start, 30, Phase.UNKNOWN, oxygen = 99)), emptyList()))
        val sound = r.copy(prefs = Preferences(autoTags = setOf(TagSource.SOUNDS)))
        assertEquals(listOf("Snoring", "Speech", "Loud sound"), sound.finalTags(emptyList(), events))
        assertTrue(sound.finalTags(samples, listOf(Event(start, EventType.NUDGE))).isEmpty())
    }

    @Test fun lunarCycleWrapsAndUsesOnlyTheInstant() {
        val epoch = Instant.parse("2000-01-06T18:14:00Z").toEpochMilli()
        val cycle = 29.530588853 * DAY
        val phases = listOf("New moon", "Waxing crescent", "First quarter", "Waxing gibbous",
            "Full moon", "Waning gibbous", "Last quarter", "Waning crescent")
        for (i in -16..16) assertEquals(phases[i.mod(8)], moonTag(epoch + (i * cycle / 8).toLong()))
        assertEquals("Full moon", moonTag(Instant.parse("2024-03-25T07:00:00Z").toEpochMilli()))
    }

    @Test fun hashtagParsingAndSuggestionOrderPreserveSpellingAndAvoidDuplicates() {
        assertEquals(listOf("Reading", "Yoga_2x", "गहरीनींद", "🍃", "早睡", "rain-day"),
            hashtags("#Reading #READING. (#Yoga_2x), #गहरीनींद #🍃 #早睡 #rain-day!"))
        assertEquals(emptyList<String>(), hashtags("No tags or # here."))
        assertEquals(listOf("a".repeat(40)), hashtags("#" + "a".repeat(55)))
        assertEquals(32, hashtags((0..35).joinToString(" ") { "#day$it" }).size)
        val history = listOf(listOf("Coffee", "Tea", "tea"), listOf("coffee", "Rain"), listOf("RAIN", "Tea"), listOf("Coffee"))
            .map { Night(start, start + HOUR, tags = it) }
        assertEquals(listOf("tea", "Favorite", "Coffee", "Rain"), suggestedTags(listOf("tea", "Favorite"), history))
        assertEquals(listOf("Coffee", "Tea", "Rain"), suggestedTags(emptyList(), history))
        assertTrue(suggestedTags(emptyList(), history.take(1)).isEmpty())
        assertEquals(listOf("Coffee"), suggestedTags(emptyList(), history.take(2)))
        assertEquals(listOf("Just me"), suggestedTags(listOf("Just me"), emptyList()))
        assertEquals(listOf("Tea", "Coffee"), suggestedTags(listOf("Tea"), history, limit = 1))
    }

    @Test fun eventFiltersShowOnlyRelevantChoicesAndPreserveTimeOrdering() {
        val note = Event(start, EventType.NOTE, "Settling in")
        val snore = events.first().copy(clip = "a", starred = true)
        val vitals = Event(start + 123, EventType.IMPORT, "HR:${start + 123}:65")
        val alarm = Event(start + 5 * MINUTE, EventType.SNOOZE)
        val index = EventIndex(listOf(alarm, vitals, note, snore, Event(start, EventType.GAP)) + events)
        assertEquals(listOf("All", "Clips", "Starred", "Markers", "Alarms", "Snoring", "Speech",
            "Loud sounds", "Interruptions", "Imported readings", "Other events"), index.choices)
        assertEquals(listOf(snore), index.forFilter("Starred"))
        assertEquals(listOf(note), index.forFilter("Markers"))
        assertEquals(listOf(events[3], alarm), index.forFilter("Alarms"))
        assertEquals(listOf(vitals), index.forFilter("Imported readings"))
        assertFalse(vitals in index.forFilter("Other events"))
        assertEquals(index.forFilter("All"), index.forFilter("No longer exists"))
        assertEquals(listOf("All"), EventIndex(emptyList()).choices)
        val rest = listOf(EventType.UNLOCK, EventType.WAKE, EventType.DREAM, EventType.NUDGE)
        val extra = EventIndex(rest.map { Event(start, it) })
        assertEquals(listOf("All", "Awake", "Snore cues", "Dream cues"), extra.choices)
    }
}
