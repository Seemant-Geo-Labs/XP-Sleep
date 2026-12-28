package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

const val MINUTE = 60_000L
const val HOUR = 60 * MINUTE
const val DAY = 24 * HOUR
const val MAX_NIGHT = 48 * HOUR
const val MAX_SAMPLES = 6000
const val MAX_EVENTS = 4000
const val MAX_CLIPS = 60

val json = Json { encodeDefaults = true; ignoreUnknownKeys = true; explicitNulls = false }
fun newId() = UUID.randomUUID().toString()
fun now() = System.currentTimeMillis()
fun Long.local(zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = Instant.ofEpochMilli(this).atZone(zone)
fun Int.clock(): LocalTime = LocalTime.ofSecondOfDay(this * 60L)
fun LocalTime.minutes() = hour * 60 + minute
fun LocalDate.at(minutes: Int, zone: ZoneId = ZoneId.systemDefault()) =
    atTime(minutes.clock()).atZone(zone).toInstant().toEpochMilli()
fun List<Int>.mean(): Int? = if (isEmpty()) null else average().roundToInt()
fun Double.ratingText(locale: Locale = Locale.getDefault()) =
    (if (this * 10 % 1 == 0.0) "%.1f" else "%.2f").format(locale, this)
fun String.isId() = matches(Regex("[a-zA-Z0-9_-]{1,64}"))
/** Respect UTF-16 field limits without leaving half of an emoji at the boundary. */
fun String.limitedTo(limit: Int): String {
    val prefix = take(limit)
    return if (prefix.lastOrNull()?.isHighSurrogate() == true) prefix.dropLast(1) else prefix
}
fun parseTags(s: String) = s.split(',', '#', '\n').map { it.trim().limitedTo(40) }
    .filter(String::isNotEmpty).distinctBy(String::lowercase).take(32)

@Serializable
enum class ThemeMode { NIGHT, DAY, SYSTEM, BLACK }

@Serializable
data class Preferences(
    val goalMin: Int = 480,
    val bedtime: Int = 23 * 60,
    val remindMin: Int = -1,
    val autoTrack: Boolean = false,
    val chargeOnly: Boolean = true,
    val screenOffMin: Int = 0,
    val delayMin: Int = 0,
    val timerOnly: Boolean = false,
    val batteryReserve: Int = 10,
    val motion: Boolean = true,
    val flipPause: Boolean = false,
    val light: Boolean = true,
    val detectUnlock: Boolean = true,
    val sensitivity: Int = 50,
    val awake: AwakeSettings = AwakeSettings(),
    val sonar: Boolean = false,
    val carrierHz: Int = 19_000,
    val noise: Boolean = false,
    val clips: Boolean = false,
    val clipDays: Int = 14,
    val nudge: Boolean = false,
    val bleAddress: String = "",
    val bleName: String = "",
    val oximeter: BleSensor? = null,
    val lucidMin: Int = 0,
    val cues: CueSettings = CueSettings(),
    val stopOnDismiss: Boolean = true,
    val theme: ThemeMode = ThemeMode.NIGHT,
    val mix: Map<String, Int> = mapOf("rain" to 45),
    val soundMin: Int = 30,
    val autoSound: Boolean = false,
    val windDown: WindDown = WindDown(),
    val use24h: Boolean? = null,
    val bedside: BedsideOptions = BedsideOptions(),
    val screens: ScreenOptions = ScreenOptions(),
    val privacyScreen: Boolean = false,
    val alarmDefaults: Alarm = Alarm(id = "defaults"),
    val napDefaults: NapSettings = NapSettings(),
    val schedule: BedSchedule = BedSchedule(),
    val endRule: EndRule = EndRule(),
    val reports: ReportOptions = ReportOptions(),
    val soundDetection: SoundSettings = SoundSettings(),
    val autoTags: Set<TagSource> = emptySet(),
    val personalGoal: SleepGoal? = null,
    val favoriteTags: List<String> = listOf("Exercise", "Caffeine", "Late meal", "Stress", "Alcohol", "Reading"),
) {
    val usesMic get() = !timerOnly && (noise || sonar)
    val bluetoothSelected get() = bleAddress.isNotEmpty() || oximeter != null
    val usesBluetooth get() = !timerOnly && bluetoothSelected
    fun checked(): Preferences = apply {
        checkSchedule()
        checkSensors()
        checkSounds()
        bedside.checked()
        favoriteTags.checkTags()
        reports.checked()
        personalGoal?.checked()
    }

    private fun checkSchedule() {
        require(goalMin in 60..960 && bedtime in 0..1439 && remindMin in -1..180 && delayMin in 0..120)
        require(screenOffMin in BedtimeWindow.delays)
        require(alarmDefaults.checked().kind == AlarmKind.REGULAR)
        napDefaults.checked()
        schedule.checked()
        endRule.checked()
    }

    private fun checkSensors() {
        require(batteryReserve in 0..50)
        require(sensitivity in 1..100 && carrierHz in sonarFrequencies)
        awake.checked()
        checkBluetooth()
        require(clipDays in 1..365 && (noise || (!clips && !nudge)))
        soundDetection.checked()
        require(!nudge || soundDetection.snoreEnabled)
    }

    private fun checkSounds() {
        require(lucidMin in 0..720 && soundMin in 0..720)
        cues.checked()
        mix.checkedMix()
        windDown.checked()
    }

    fun newAlarm() = alarmDefaults.copy(id = newId(), title = "", minute = (bedtime + goalMin).mod(1440),
        date = null, days = 0, enabled = true, skipDay = null, consumedDay = null, parent = null, count = 0, backupTurn = 0,
        repeat = RepeatRule(), snoozedMin = 0, stopSnoozeAt = null)
}

@Serializable
enum class Source { TRACKED, MANUAL, SLEEP_AS_ANDROID, TIMER }

@Serializable
enum class Phase(val label: String) {
    AWAKE("Awake"), MOVING("Restless"), QUIET("Quiet"), STILL("Very still"),
    PAUSED("Paused"), UNKNOWN("Unmeasured")
}

@Serializable
enum class EventType(val label: String) {
    NOTE("Marker"), WAKE("Awake"), UNLOCK("Phone unlocked"), PAUSE("Pause"), RESUME("Resume"),
    START("Tracking started"), STOP("Tracking ended"), ALARM("Alarm"), SNOOZE("Snooze"),
    SNORE("Possible snoring"), TALK("Possible speech"), COUGH("Possible cough"), SNEEZE("Possible sneeze"),
    BABY("Possible crying"), DOG("Possible barking"), NOISE("Loud sound"), NUDGE("Snore cue"),
    DREAM("Dream cue"), IMPORT("Imported event"), GAP("Tracking interrupted"),
    LAUGH("Possible laughter"), CAT("Possible meowing"), STEPS("Possible footsteps"), DOOR("Possible door sound"),
    CLOCK("Phone clock changed"), POWER("Battery reserve"), DISMISS("Alarm dismissed"), TIMEOUT("Alarm timed out")
}

@Serializable
data class Event(
    val at: Long,
    val type: EventType,
    val note: String = "",
    val clip: String? = null,
    val confidence: Int? = null,
    val starred: Boolean = false,
    val battery: Battery? = null,
    val wake: WakeMark? = null,
)

/** A measurement covers [at, at + seconds). Missing sensor values stay null. */
@Serializable
data class Sample(
    val at: Long,
    val seconds: Int,
    val phase: Phase,
    val movement: Int? = null,
    val echo: Int? = null,
    val db: Int? = null,
    val lux: Int? = null,
    val bpm: Int? = null,
    val rmssd: Int? = null,
    val oxygen: Int? = null,
    val breaths: Int? = null,
    val snoreSec: Int = 0,
    val importedMotion: Double? = null,
    val importedNoise: Double? = null,
    val estimatedPhase: Phase? = null,
    val snoreMeasured: Boolean = db != null,
    val awakeCause: AwakeCause? = null,
    val sparse: Set<SignalMetric> = emptySet(),
) {
    val activity get() = listOfNotNull(
        movement.takeUnless { SignalMetric.MOVE in sparse },
        echo.takeUnless { SignalMetric.SONAR in sparse },
    ).maxOrNull()
    val activityPulse get() = bpm.takeUnless { SignalMetric.HEART in sparse }
    val quiet get() = phase == Phase.STILL || phase == Phase.QUIET
    val measured get() = phase != Phase.PAUSED && phase != Phase.UNKNOWN

    fun checked() {
        require(sparse.all { it in activityMetrics && it.read(this) != null })
        movement.checkRange(0..100)
        echo.checkRange(0..100)
        checkReadings(bpm, rmssd, oxygen, breaths, db, lux)
        require(snoreSec in 0..seconds)
        require(if (snoreMeasured) db != null else snoreSec == 0)
        importedMotion.checkFinite()
        importedNoise.checkFinite()
        checkCorrection()
    }

    private fun checkCorrection() {
        require(awakeCause == null || (estimatedPhase ?: phase) == Phase.AWAKE)
        if (estimatedPhase != null) {
            require(estimatedPhase != Phase.PAUSED && estimatedPhase != Phase.UNKNOWN)
            require(phase == Phase.AWAKE || phase == Phase.QUIET)
        }
    }
}

/** Summary only. Large sample and event arrays are read on demand. */
@Serializable
data class Night(
    val start: Long,
    val end: Long,
    val id: String = newId(),
    val zone: String = ZoneId.systemDefault().id,
    val source: Source = Source.MANUAL,
    val nap: Boolean = false,
    val goalMin: Int = 480,
    val sleepSec: Int = ((end - start) / 1000).toInt(),
    val unknownSec: Int = 0,
    val latencySec: Int? = null,
    val awakeCount: Int? = null,
    val snoreSec: Int? = null,
    val noiseDb: Int? = null,
    val avgBpm: Int? = null,
    val avgOxygen: Int? = null,
    val avgBreaths: Int? = null,
    val rating: Double = 0.0,
    val tags: List<String> = emptyList(),
    val note: String = "",
    val dream: String = "",
    val clipCount: Int = 0,
    val importedCycles: Int? = null,
    val importedDeep: Double? = null,
    val importedNoise: Double? = null,
    val importedSnore: Double? = null,
    val excluded: Boolean = false,
    val avgRmssd: Int? = null,
    val avgLux: Int? = null,
    val starredCount: Int = 0,
    val wakeHistory: WakeHistory? = null,
    val quietHrv: QuietHrv? = null,
    val importedScheduledAt: Long? = null,
    val importedLengthAdjustment: Double? = null,
    // Older journals store 0.0 for an unanswered question.
    val ratedZero: Boolean = false,
    val importedAdjustmentApplied: Boolean = false,
) {
    val zoneId get() = ZoneId.of(zone)
    val date get() = end.local(zoneId).toLocalDate()
    val totalSec get() = ((end - start) / 1000).toInt()
    val pendingTimer get() = source == Source.TIMER && unknownSec == totalSec
    /** A tracked zero needs measured activity. Pauses and settling alone have no awakening count. */
    val hasSleepEstimate get() = totalSec > unknownSec && (source != Source.TRACKED || sleepSec > 0 || awakeCount != null)
    val morningRating get() = rating.takeIf { it > 0 || ratedZero }
    fun rated(value: Double?) = copy(rating = value ?: 0.0, ratedZero = value == 0.0)
    val efficiency get() = if (!hasSleepEstimate) null else
        (100.0 * sleepSec / (totalSec - unknownSec)).roundToInt().coerceIn(0, 100)
    fun score(durationWeight: Int = 70) = breakdown(durationWeight)?.total

    fun checked(): Night = apply {
        require(id.isId() && zone.length <= 80)
        ZoneId.of(zone)
        require(start in 0..LAST_START && end - start in 1000..MAX_NIGHT)
        checkSleepSummary()
        checkReadings(avgBpm, avgRmssd, avgOxygen, avgBreaths, noiseDb, avgLux)
        wakeHistory?.checked()
        quietHrv?.checkBounds(start, end)
        checkJournal()
        importedScheduledAt.checkDeadline()
        importedDeep.checkFinite()
        importedNoise.checkFinite()
        importedSnore.checkFinite()
        checkImportedDuration()
    }

    private fun checkJournal() {
        require(!ratedZero || rating == 0.0)
        require(rating in 0.0..5.0)
        tags.checkTags()
        require(note.length <= 16_000 && dream.length <= 16_000 && clipCount in 0..MAX_CLIPS)
        require(starredCount in 0..clipCount)
    }

    private fun checkSleepSummary() {
        require(goalMin in 1..1440 && sleepSec in 0..totalSec && unknownSec in 0..totalSec - sleepSec)
        if (source == Source.TIMER) require(unknownSec == 0 || pendingTimer)
        latencySec.checkRange(0..totalSec)
        awakeCount.checkRange(0..MAX_SAMPLES)
        snoreSec.checkRange(0..totalSec)
    }
}

@Serializable
data class Session(
    val night: Night,
    val samples: List<Sample> = emptyList(),
    val events: List<Event> = emptyList(),
    val requested: Set<SignalMetric> = emptySet(),
) {
    fun checked(): Session = apply {
        night.checked()
        if (night.source == Source.TIMER) require(samples.isEmpty() && requested.isEmpty() && night.clipCount == 0)
        require(samples.size <= MAX_SAMPLES && events.size <= MAX_EVENTS)
        checkIntervals()
        checkRecordings()
        events.forEach { checkEvent(it) }
    }

    private fun checkIntervals() {
        var last = night.start
        for (s in samples) {
            require(s.at in last..night.end && s.seconds in 1..86400 && s.at + s.seconds * 1000 <= night.end + 999)
            last = s.at + s.seconds * 1000
            s.checked()
        }
    }

    private fun checkRecordings() {
        val recordings = events.mapNotNull { it.clip }
        require(recordings.size == night.clipCount && recordings.distinct().size == recordings.size)
        require(events.count { it.starred } == night.starredCount)
    }

    private fun checkEvent(e: Event) {
        require(e.at in night.start..night.end && e.note.length <= 1000)
        require(e.clip == null || e.clip.isId())
        require(!e.starred || e.clip != null)
        e.confidence.checkRange(0..100)
        e.wake?.checked(e.type)
    }

    private fun updateClips(updated: List<Event>): Session {
        val summary = night.copy(clipCount = updated.count { it.clip != null }, starredCount = updated.count { it.starred })
        return copy(night = summary, events = updated)
    }

    fun star(id: String): Session {
        require(events.any { it.clip == id })
        return updateClips(events.map { if (it.clip == id) it.copy(starred = !it.starred) else it })
    }

    fun removeClips(ids: Set<String>) =
        updateClips(events.map { if (it.clip in ids) it.copy(clip = null, starred = false) else it })

    fun withoutClips() = removeClips(events.mapNotNull { it.clip }.toSet())
}

@Serializable
data class Running(
    val start: Long,
    val prefs: Preferences,
    val id: String = newId(),
    val zone: String = ZoneId.systemDefault().id,
    val napMin: Int = 0,
    val napAlarmId: String? = null,
    val powerNap: Boolean = false,
    val paused: Boolean = false,
    val delayUntil: Long = start + prefs.delayMin * MINUTE,
    val auto: Boolean = false,
    val powerAdjusted: Boolean = false,
    val tags: List<String> = emptyList(),
    val clock: Timebase? = null,
    val clockShift: Long = 0,
    val savingPower: Boolean = false,
    /** Pause and resume actions belong to a specific state of this session. */
    val pauseRevision: Int = 0,
    /** Only the session that set a goal alarm can wake it early. Its deadline survives the session. */
    val goalAlarmId: String? = null,
    /** End of a timed pause, on the session's original clock. Null means the user resumes manually. */
    val resumeAt: Long? = null,
    /** The requested settling or wake window was unavailable when the alarm was armed. */
    val fixedWithoutSensor: Boolean = false,
)
