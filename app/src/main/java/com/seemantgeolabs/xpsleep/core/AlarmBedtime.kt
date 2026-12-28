package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import kotlin.math.roundToInt

@Serializable
enum class BedtimeRule(val label: String) {
    CUSTOM("Custom"), GOAL("Nightly goal"), SMART("Smart bedtime")
}

/** Only the owner's scheduling choices cross into device-protected alarm storage. */
@Serializable
data class BedtimeInputs(val goalMin: Int = 480, val delayMin: Int = 0, val timerOnly: Boolean = false)

fun Preferences.bedtimeInputs() = BedtimeInputs(goalMin, delayMin, timerOnly)

data class BedtimePlan(
    val goal: Int, val settling: Int, val window: Int, val extra: Int, val notice: Int,
) {
    val inBed = goal + settling + window + extra
    val lead = (inBed + notice) * MINUTE

    /** Count real minutes across skipped or repeated wall-clock hours. */
    fun bedtime(wake: Long) = wake - inBed * MINUTE
}

fun Alarm.bedtimePlan(inputs: BedtimeInputs): BedtimePlan? {
    if (kind != AlarmKind.REGULAR || !options.hasReminder) return null
    val smart = options.bedtimeRule == BedtimeRule.SMART
    val sensors = smart && !inputs.timerOnly
    return BedtimePlan(
        goal = options.durationMin.takeIf { it > 0 } ?: inputs.goalMin,
        settling = if (sensors) inputs.delayMin else 0,
        window = if (sensors) smartMin else 0,
        extra = if (smart) options.extraRestMin else 0,
        notice = options.reminderMin,
    )
}

data class RestSuggestion(val days: Int, val extraMin: Int)

/** The owner can apply the suggestion explicitly. Journal edits never reschedule an alarm. */
fun JournalDays.suggestRest(until: LocalDate, goalMin: Int): RestSuggestion? {
    val deficits = (0L..4L).mapNotNull { offset ->
        val date = until.minusDays(offset)
        val total = day(date, ReportOptions().durationWeight)
        if (total.main == null || total.nights.sumOf { it.unknownSec } >= 900) null
        else (goalMin - total.minutes).coerceAtLeast(0)
    }
    if (deficits.size < 3) return null
    val mean = deficits.average()
    val extra = if (mean <= 10) 0 else ((mean / 5).roundToInt() * 5).coerceAtMost(45)
    return RestSuggestion(deficits.size, extra)
}
