package com.seemantgeolabs.xpsleep

import com.seemantgeolabs.xpsleep.core.*
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Links to settings, never actions. Opening a result cannot start a service or grant permission. */
internal data class Topic(
    val page: Page,
    val title: String,
    val aliases: String,
    val target: String? = title,
)

internal val topics = listOf(
    Topic(Page.HEALTH, "Alarm check", "test exact notifications volume do not disturb full screen lock battery access", null),
    Topic(Page.SENSORS, "Tracking setup", "test sensors compare reception microphone calibration", null),
    Topic(Page.GOALS, "Sleep schedule", "nightly goal duration bedtime time to settle delay", null),
    Topic(Page.DATA, "Import or restore", "sleep as android history old records csv zip file backup transfer"),
    Topic(Page.SETTINGS, "Score and trends", "weight duration efficiency sleep day starts cutoff free days weekends"),
    Topic(Page.SENSORS, "Timer only", "without sensors manual confirm"),
    Topic(Page.SENSORS, "Battery reserve", "pause low power saving unplugged"),
    Topic(Page.SENSORS, "Phone sensors", "motion movement mattress room light lux notice unlocks"),
    Topic(Page.SENSORS, "Flip to pause", "motion turn phone over five minutes timed pause tracking resume"),
    Topic(Page.SENSORS, "Sonar", "contactless echo breathing respiration frequency carrier ultrasound 18 19 20 khz"),
    Topic(Page.SENSORS, "Analyze sounds", "microphone noise night audio clips record snore snoring categories sensitivity speech cough"),
    Topic(Page.SENSORS, "Bluetooth sensor", "find ble band strap heart rate pulse hr hrv rr rmssd oxygen spo2 add oximeter battery skin contact"),
    Topic(Page.SENSORS, "Detection", "motion sensitivity"),
    Topic(Page.SENSORS, "Awake detection", "sensitivity movement light pulse noise snoozes unlock"),
    Topic(Page.GOALS, "Bedtime schedule", "second alternate days skip weekdays weekend"),
    Topic(Page.GOALS, "Evening routine", "reminder start at bedtime automatic charging wait screen off delay"),
    Topic(Page.GOALS, "Automatic finish", "end stop tracking after waking limit"),
    Topic(Page.GOALS, "Lucid dream cue", "vibration sound"),
    Topic(Page.GOALS, "Favorite tags", "hashtag labels"),
    Topic(Page.GOALS, "Automatic tags", "moon phase sensor sounds light brightness hashtag"),
    Topic(Page.PERSONAL_GOAL, "Sleep challenge", "goal motivation habit progress bedtime duration streak", null),
    Topic(Page.SETTINGS, "Home and mornings", "launch start screen rate before results sort alarms report notification quick settings tile widgets bedtime and timers"),
    Topic(Page.SETTINGS, "Theme", "night day system black dark light appearance"),
    Topic(Page.SETTINGS, "Clock format", "12 hour 24 hour time am pm"),
    Topic(Page.SETTINGS, "Bedside clock", "brightness digital analog nightstand battery dial"),
    Topic(Page.SETTINGS, "Hide screen contents", "privacy screenshot casting recent apps"),
    Topic(Page.ALARM_DEFAULTS, "Smart wake-up", "window movement tracking goal early"),
    Topic(Page.ALARM_DEFAULTS, "Sound and light", "tone ringing ringtone audio file gentle volume vibration fade delay sunrise shuffle binaural beat stereo 20 Hz 40 Hz"),
    Topic(Page.ALARM_DEFAULTS, "Snooze and wake-up check", "flip volume keys number minutes shorten confirm awake delay repeat follow-up notifications"),
    Topic(Page.ALARM_DEFAULTS, "Dismissal task", "captcha qr nfc barcode scan ean upc math memory shake order phrase hold multiple tasks lower sound quieter"),
    Topic(Page.ALARM_DEFAULTS, "Backup alarm", "escalate retry repeat ignored"),
    Topic(Page.ALARM_DEFAULTS, "Bedtime reminder", "nap duration notification smart bedtime extra rest nightly goal"),
    Topic(Page.ALARM_DEFAULTS, "After ringing", "end stop keep tracking dismiss remove one time delete"),
    Topic(Page.ALARM_EDIT, "New alarm", "add create repeat weekly odd even shift cycle date exceptions", null),
    Topic(Page.ALARMS, "Alarm calendar", "next 7 days skip pause change schedule", null),
    Topic(Page.ALARMS, "Sleep goal alarm", "start tracking now wake duration countdown extra rest", null),
    Topic(Page.DATA, "Full backup", "save encrypt passphrase zip xpsleep export clips settings"),
    Topic(Page.DATA, "Export CSV", "spreadsheet summary file history", "Spreadsheet"),
    Topic(Page.DATA, "Storage", "erase delete recordings clips history"),
    Topic(Page.RECORDINGS, "Recordings", "play listen audio saved starred clips filter snoring speech coughing wav", null),
    Topic(Page.TAGS, "Manage tags", "rename merge remove delete labels hashtag journal favorites", null),
    Topic(Page.EDIT, "Add sleep", "manual forgot missed night usage access", null),
    Topic(Page.JOURNAL, "Journal", "records nap notes dreams tags starred clips filters overlaps history", null),
    Topic(Page.TRENDS, "Trends", "charts graphs patterns debt compare comparison paired readings balance timing sleep windows diary export pdf print", null),
    Topic(Page.TRENDS, "Moving averages", "rolling trailing mean average chart 7 30 days"),
    Topic(Page.TRENDS, "Tags and sleep", "compare tagged nights habits averages with without"),
    Topic(Page.TRENDS, "Tag counts", "quantity frequency amounts caffeine cups count habits"),
    Topic(Page.TRENDS, "Morning rating patterns", "bedtime sleep duration length wake time stars scatter plot regression rested workdays free days"),
    Topic(Page.TRENDS, "Weekly review", "advice tips suggestions changes seven 7 days previous 60"),
    Topic(Page.SOUNDS, "Wind-down sounds", "mixer music white brown pink noise lullaby rain binaural beat stereo 2 Hz 4 Hz timer fade playlist audio local files volume repeat", null),
    Topic(Page.BREATH, "Guided breathing", "paced relax exercise breathe", null),
    Topic(Page.TRAVEL, "Travel plan", "jet lag time zone destination", null),
    Topic(Page.ABOUT, "About XP-Sleep", "how estimates work privacy local offline help license version", null),
)

internal data class SearchResults(val settings: List<Topic>, val alarms: List<Alarm>, val nights: List<Night>) {
    val empty get() = settings.isEmpty() && alarms.isEmpty() && nights.isEmpty()
}

private val separators = Regex("""\s+|(?<=\p{L})[-–](?=\p{L})""")
private val timeQuery = Regex("""(?<!\d)([01]?\d|2[0-3]):([0-5]\d)(?:\s*(am|pm))?(?![\d\p{L}])""", RegexOption.IGNORE_CASE)

/** Read summaries in memory. No queries, alarm names or note excerpts go into a search index. */
internal class LocalSearch(text: String) {
    private val input = text.trim()
    private val tagsOnly = input.startsWith('#')
    private val terms = words(input)
    private val time = timeQuery.find(input)
    private val otherTerms = time?.let { words(input.removeRange(it.range)) } ?: terms

    suspend fun find(
        alarms: List<Alarm>, history: List<Night>, now: Long, zone: ZoneId = ZoneId.systemDefault(),
    ): SearchResults {
        if (terms.isEmpty()) return SearchResults(emptyList(), emptyList(), emptyList())
        val settings = if (tagsOnly) emptyList() else topics.filter { topic ->
            val labels = "${topic.title} ${topic.aliases} ${topic.page.title}"
            terms.all { labels.contains(it, ignoreCase = true) }
        }.sortedByDescending { it.title.startsWith(input, true) }
        val found = if (tagsOnly) emptyList() else alarms.filter { matches(it, now, zone) }
        return SearchResults(settings, found, journal(history))
    }

    private fun matches(alarm: Alarm, at: Long, zone: ZoneId): Boolean {
        if (alarm.kind != AlarmKind.REGULAR || !otherTerms.all { alarm.label.contains(it, true) }) return false
        val match = time ?: return true
        val next = alarm.next(at, zone)?.local(zone)?.toLocalTime()?.minutes()
        return matchesMinute(match, alarm.minute) || next != null && matchesMinute(match, next)
    }

    private fun matchesMinute(match: MatchResult, value: Int): Boolean {
        val (hour, minute, period) = match.destructured
        if (value % 60 != minute.toInt()) return false
        val h = hour.toInt()
        if (period.isBlank()) {
            if (hour.startsWith("0") || h > 12) return value / 60 == h
            return value / 60 % 12 == h % 12
        }
        if (h !in 1..12) return false
        return value / 60 == h % 12 + if (period.equals("pm", true)) 12 else 0
    }

    private suspend fun journal(history: List<Night>): List<Night> {
        val dates = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.getDefault())
        val context = currentCoroutineContext()
        return history.filter { n ->
            context.ensureActive()
            val date by lazy(LazyThreadSafetyMode.NONE) { n.date.let { "$it ${it.format(dates)}" } }
            val words = if (matchesTime(n)) otherTerms else terms
            words.all { term -> n.tags.any { it.contains(term, true) } ||
                !tagsOnly && (n.note.contains(term, true) || n.dream.contains(term, true) || date.contains(term, true)) }
        }
    }

    private fun matchesTime(night: Night): Boolean {
        val match = time ?: return false
        return !tagsOnly && (matchesMinute(match, night.bedMinute) || matchesMinute(match, night.wakeMinute))
    }

    private fun words(text: String) = text.split(separators).map { it.removePrefix("#") }.filter { it.isNotBlank() }
}
