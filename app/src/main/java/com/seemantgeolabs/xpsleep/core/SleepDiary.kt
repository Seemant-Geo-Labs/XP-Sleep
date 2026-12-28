package com.seemantgeolabs.xpsleep.core

import java.time.LocalDate

/** A printable snapshot. Private journal text, tag names, record IDs and audio never enter it. */
data class SleepDiary(
    val start: LocalDate,
    val until: LocalDate,
    val sleepDay: SleepDay,
    val filtered: Boolean,
    val goal: Int,
    val average: Int,
    val debt: Int,
    val met: Int,
    val recorded: Int,
    val includeReadings: Boolean,
    val includeRating: Boolean,
    val rows: List<DiaryRow>,
) {
    val pages get() = rows.chunked(14)
    val filename get() = "XP-Sleep-$start-$until.pdf"
}

data class DiaryRow(
    val day: LocalDate,
    val overlap: Boolean,
    val minutes: Int?,
    val naps: Int,
    val main: Source?,
    val bed: Int?,
    val wake: Int?,
    val efficiency: Int?,
    val unmeasuredSec: Int?,
    val rating: Double?,
    val readings: DiaryReadings?,
    val spans: List<ClockSpan>,
)

data class DiaryReadings(
    val bpm: Int?,
    val oxygen: Int?,
    val rmssd: Int?,
    val breaths: Int?,
    val snoringSec: Int?,
) {
    val available get() = listOfNotNull(bpm, oxygen, rmssd, breaths, snoringSec).isNotEmpty()
}

private fun Night.diaryReadings() = DiaryReadings(avgBpm, avgOxygen, avgRmssd, avgBreaths, snoreSec)
    .takeIf { it.available }

fun Trends.diary(includeReadings: Boolean = false, includeRating: Boolean = false): SleepDiary {
    val average = requireNotNull(average) { "Select a period with at least one recorded sleep day." }
    val rows = calendar.map { day ->
        val n = day.main
        DiaryRow(
            day.date, day.date in overlapDates, day.minutes.takeIf { day.nights.isNotEmpty() }, day.naps,
            n?.source, n?.bedMinute, n?.wakeMinute, n?.efficiency, n?.unknownSec,
            if (includeRating) n?.morningRating else null,
            if (includeReadings) n?.diaryReadings() else null,
            n?.clockSpans().orEmpty(),
        )
    }
    return SleepDiary(start, until, sleepDay, tag != null, goal, average, debt, met, logged.size,
        includeReadings, includeRating, rows)
}
