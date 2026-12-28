package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.ZoneId

@Serializable
enum class Challenge(val label: String) {
    NONE("Off"), MATH("Math"), MEMORY("Memory"), SHAKE("Shake"), ORDER("Number order"),
    TYPE("Type a phrase"), RANDOM("Surprise me"), QR("QR code"), NFC("NFC tag"), BARCODE("Barcode");

    val usesCamera get() = this == QR || this == BARCODE
    val needsScan get() = usesCamera || this == NFC
}

@Serializable
enum class Tone(val label: String) {
    CHIME("Morning bells"), BIRDS("Birdsong"), TIDE("Rising tide"), PULSE("Pulse"),
    HARP("Harp"), FLUTE("Flute"), SHUFFLE("Shuffle"), SYSTEM("System alarm"), LOCAL("Audio file"), SILENT("Vibrate only")
}

@Serializable
enum class AlarmKind { REGULAR, NAP, SNOOZE, CHECK, BACKUP, TEST, GOAL }

@Serializable
data class WakeOptions(
    val vibrationDelaySec: Int = 0,
    val flip: Boolean = false,
    val volumeKeys: Boolean = false,
    val hold: Boolean = false,
    val difficulty: Int = 2,
    val backupAfterMin: Int = 0,
    val backupLengthMin: Int = 2,
    val backupCount: Int = 1,
    val durationMin: Int = 0,
    val reminderMin: Int = 15,
    val smartStart: Boolean = false,
    val goalFirst: Boolean = false,
    val soundDelaySec: Int = 0,
    val snooze: SnoozeRule = SnoozeRule(),
    val vibration: VibrationPattern = VibrationPattern.DOUBLE,
    val ringMin: Int = 30,
    /** Null follows the tracking session's preference. Snoozes and backups inherit the choice. */
    val stopOnDismiss: Boolean? = null,
    val removeOnce: Boolean = false,
    val bedtimeRule: BedtimeRule = BedtimeRule.CUSTOM,
    val extraRestMin: Int = 0,
    val extraTasks: List<Challenge> = emptyList(),
    val lowerDuringTask: Boolean = false,
    val check: WakeCheck = WakeCheck(),
    val beat: WakeBeat = WakeBeat.OFF,
) {
    val hasReminder get() = bedtimeRule != BedtimeRule.CUSTOM || durationMin > 0

    fun checked() {
        validatePlayback()
        validateBackups()
        validateBedtime()
        snooze.validate()
        check.checked()
        require(difficulty in 1..3)
        require(extraTasks.size <= MAX_EXTRA_TASKS && extraTasks.all { it in additionalTasks })
    }

    private fun validatePlayback() {
        require(vibrationDelaySec in 0..MAX_WAKE_SECONDS)
        require(soundDelaySec in 0..MAX_WAKE_SECONDS)
        require(ringMin in 1..30)
    }

    private fun validateBackups() {
        require(backupAfterMin in 0..30 && backupLengthMin in 1..10 && backupCount in 1..3)
    }

    private fun validateBedtime() {
        require(durationMin == 0 || durationMin in 10..960)
        require(durationMin == 0 || bedtimeRule == BedtimeRule.CUSTOM)
        require(extraRestMin in 0..45 && (extraRestMin == 0 || bedtimeRule == BedtimeRule.SMART))
        require(reminderMin in 0..180)
    }
}

/** Monday is bit zero. One-time wall-clock alarms pin a local date, timers pin an instant. */
@Serializable
data class Alarm(
    val id: String = newId(),
    val title: String = "",
    val minute: Int = 420,
    val days: Int = 0,
    val date: Long? = null,
    val enabled: Boolean = true,
    val smartMin: Int = 20,
    val tone: Tone = Tone.CHIME,
    val audioUri: String = "",
    val volume: Int = 80,
    val fadeSec: Int = 30,
    val vibrate: Boolean = true,
    val sunrise: Boolean = false,
    val challenge: Challenge = Challenge.NONE,
    val token: String = "",
    val snoozeMin: Int = 5,
    val snoozes: Int = 3,
    val shorten: Boolean = false,
    val checkMin: Int = 0,
    val skipDay: Long? = null,
    val kind: AlarmKind = AlarmKind.REGULAR,
    val fixed: Long? = null,
    val parent: String? = null,
    val count: Int = 0,
    val options: WakeOptions = WakeOptions(),
    val backupTurn: Int = 0,
    val consumedDay: Long? = null,
    val repeat: RepeatRule = RepeatRule(),
    val snoozedMin: Int = 0,
    val stopSnoozeAt: Long? = null,
    /** Keep the stored name for snoozes created before goal alarms were added. */
    @SerialName("napDeadline") val countdownDeadline: Boolean = false,
    val checkNumber: Int = 0,
    val adjacentConsumedDay: Long? = null,
    val pairedSkipDay: Long? = null,
) {
    val label get() = when (kind) {
        AlarmKind.NAP -> "Nap"
        AlarmKind.TEST -> "Test alarm"
        AlarmKind.CHECK -> "Wake-up check"
        AlarmKind.BACKUP -> "Backup · ${title.ifBlank { "Alarm" }}"
        AlarmKind.SNOOZE -> "Snooze · ${title.ifBlank { "Alarm" }}"
        else -> title.ifBlank { "Alarm" }
    }
    val snoozeLength get() = options.snooze.duration(snoozeMin, count, shorten)
        .coerceAtMost(options.snooze.remaining(snoozedMin))
    val canSnooze get() = count < snoozes && kind != AlarmKind.TEST && snoozeLength > 0
    fun snoozeLimit(at: Long, deadline: Long): Int {
        if (!canSnooze) return 0
        val remaining = options.snooze.remaining(snoozedMin)
        if (options.snooze.pastDeadline) return remaining
        val until = stopSnoozeAt ?: deadline
        return ((until - at) / MINUTE).coerceIn(0, remaining.toLong()).toInt()
    }
    val ringDuration get() = when {
        kind == AlarmKind.TEST -> MINUTE
        kind == AlarmKind.BACKUP -> options.backupLengthMin * MINUTE
        options.backupAfterMin > 0 -> options.backupAfterMin * MINUTE
        else -> options.ringMin * MINUTE
    }

    fun checked(): Alarm = apply {
        require(id.isId() && title.length <= 80 && minute in 0..1439 && days in 0..127)
        validateDates()
        validatePlayback()
        validateDismissal()
        validateFollowUp()
        options.checked()
    }

    private fun validatePlayback() {
        require(volume in 1..100 && fadeSec in 0..MAX_WAKE_SECONDS)
        require(tone != Tone.SILENT || vibrate)
        require(options.beat == WakeBeat.OFF || tone.supportsBeat)
        require(options.soundDelaySec == 0 || vibrate && options.vibrationDelaySec == 0)
        validateAudioFile()
    }

    private fun validateAudioFile() {
        require(audioUri.length < 2048 && (audioUri.isBlank() || audioUri.startsWith("content://")))
        require(tone != Tone.LOCAL || audioUri.isDocument())
    }

    private fun validateDismissal() {
        require(token.length <= 128 && (!challenge.needsScan || token.isNotBlank()))
        require(challenge != Challenge.NONE || options.extraTasks.isEmpty())
        require(snoozeMin in 1..60 && snoozes in 0..20 && checkMin in 0..60)
    }

    private fun validateFollowUp() {
        require(parent == null || parent.isId())
        require(count in 0..20)
        require(backupTurn in 0..3)
        require(snoozedMin in 0..1200)
        require(checkNumber in 0..options.check.attempts)
        require(checkNumber == 0 || kind == AlarmKind.CHECK || kind == AlarmKind.BACKUP)
    }

    private fun validateDates() {
        require(smartMin in 0..120)
        date.checkDay()
        checkSkippedDays(skipDay, pairedSkipDay)
        consumedDay.checkDay()
        adjacentConsumedDay.checkDay()
        require(adjacentConsumedDay == null || consumedDay != null && kotlin.math.abs(adjacentConsumedDay - consumedDay) == 1L)
        require((kind == AlarmKind.REGULAR) == (fixed == null))
        fixed.checkDeadline()
        stopSnoozeAt.checkDeadline()
        require(!countdownDeadline || kind == AlarmKind.SNOOZE && stopSnoozeAt != null)
        repeat.validate(days)
    }

    fun next(after: Long, zone: ZoneId = ZoneId.systemDefault()) = occurrence(after, zone, after)

    /** A reminder's lead time may pass the first occurrence while the alarm is still in the future. */
    private fun occurrence(after: Long, zone: ZoneId, selectedAt: Long): Long? {
        if (!enabled) return null
        if (fixed != null) return fixed.takeIf { it > after }
        if (days == 0) {
            val due = date?.let { LocalDate.ofEpochDay(it).alarmAt(minute, selectedAt, zone) }
                ?: nextOneTime(selectedAt, zone).at
            return due.takeIf { it > after }
        }
        val today = repeat.begin(after.local(zone).toLocalDate())
        return today.firstAfter(after, -1L..repeat.searchDays) { day ->
            minuteOn(day)?.let { day.alarmAt(it, selectedAt, zone) }
        }?.at
    }

    fun prepared(at: Long, zone: ZoneId = ZoneId.systemDefault()): Alarm {
        if (kind != AlarmKind.REGULAR) return copy(date = null)
        if (days != 0) {
            val first = firstScheduleDate(at, zone).toEpochDay()
            return copy(date = null, repeat = repeat.copy(exceptions = repeat.exceptions.filterKeys { it >= first }))
        }
        return if (date == null || LocalDate.ofEpochDay(date).alarmAt(minute, at, zone) <= at) {
            val day = nextOneTime(at, zone).day
            restarted().copy(enabled = enabled, date = day.toEpochDay())
        } else this
    }

    fun consumed(due: Long, zone: ZoneId = ZoneId.systemDefault()): Alarm? = when {
        kind != AlarmKind.REGULAR -> null
        days == 0 && options.removeOnce -> null
        days == 0 -> copy(enabled = false)
        else -> consumeRepeat(due, zone)
    }

    fun followUp(at: Long, snooze: Boolean, deadline: Long = at, minutes: Int? = null): Alarm? {
        if (kind == AlarmKind.TEST) return null
        if (!snooze) return checkAfterDismissal(at)
        val limit = snoozeLimit(at, deadline)
        if (limit == 0) return null
        val chosen = if (options.snooze.editable && minutes != null) minutes else snoozeLength
        val delay = chosen.coerceIn(1, limit)
        return timer(AlarmKind.SNOOZE, at + delay * MINUTE).copy(
            count = count + 1, snoozedMin = snoozedMin + delay,
            stopSnoozeAt = if (options.snooze.pastDeadline) null else stopSnoozeAt ?: deadline,
            countdownDeadline = !options.snooze.pastDeadline && (kind == AlarmKind.NAP || kind == AlarmKind.GOAL || countdownDeadline),
        )
    }

    internal fun timer(type: AlarmKind, whenNext: Long) = copy(
        id = newId(), days = 0, date = null, skipDay = null, pairedSkipDay = null,
        consumedDay = null, adjacentConsumedDay = null, smartMin = 0,
        repeat = RepeatRule(), parent = parent ?: id, kind = type, fixed = whenNext,
    )

    val hasBackup get() = kind != AlarmKind.TEST && options.backupAfterMin > 0 && backupTurn < options.backupCount

    /** An ignored alarm escalates once, then repeats at bounded intervals. Dismissal never escalates. */
    fun backup(at: Long): Alarm? {
        if (!hasBackup) return null
        val whenNext = if (backupTurn == 0) at else at + maxOf(10, snoozeMin) * MINUTE
        return timer(AlarmKind.BACKUP, whenNext).copy(
            tone = Tone.PULSE, audioUri = "", volume = 100, fadeSec = 0, vibrate = true,
            count = snoozes, backupTurn = backupTurn + 1, countdownDeadline = false, stopSnoozeAt = null,
            options = options.copy(vibrationDelaySec = 0, soundDelaySec = 0, beat = WakeBeat.OFF),
        )
    }

    private fun reminderLead(startTracking: Boolean, inputs: BedtimeInputs): Long? {
        if (!startTracking) return bedtimePlan(inputs)?.lead
        if (kind != AlarmKind.REGULAR || !options.smartStart || smartMin == 0 || inputs.timerOnly) return null
        return (smartMin + 45) * MINUTE
    }

    fun nextReminder(
        after: Long, startTracking: Boolean, zone: ZoneId = ZoneId.systemDefault(), inputs: BedtimeInputs = BedtimeInputs(),
        pending: Long? = null,
    ): Due? {
        val lead = reminderLead(startTracking, inputs) ?: return null
        return reminderWake(after, lead, zone, pending)?.let { Due(this, it - lead) }
    }

    /** The sender and receiver must select the same occurrence, even during a delayed first ring. */
    private fun reminderWake(after: Long, lead: Long, zone: ZoneId, pending: Long?): Long? {
        val beforeWake = pending?.minus(1) ?: after
        return occurrence(maxOf(after + lead, beforeWake), zone, minOf(after, beforeWake))
    }

    fun acceptsReminder(
        deadline: Long, at: Long, startTracking: Boolean, zone: ZoneId = ZoneId.systemDefault(),
        inputs: BedtimeInputs = BedtimeInputs(), pending: Long? = null,
    ): Boolean {
        if (deadline !in at - DELIVERY_GRACE..at + 2000) return false
        val lead = reminderLead(startTracking, inputs) ?: return false
        val wake = deadline + lead
        return wake > at && reminderWake(deadline - 1, lead, zone, pending) == wake
    }
}

@Serializable
data class Due(val alarm: Alarm, val at: Long)

fun List<Alarm>.upcoming(after: Long, zone: ZoneId = ZoneId.systemDefault()) =
    mapNotNull { alarm -> alarm.next(after, zone)?.let { Due(alarm, it) } }.sortedBy { it.at }
