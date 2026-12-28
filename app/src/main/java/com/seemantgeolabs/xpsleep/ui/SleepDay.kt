package com.seemantgeolabs.xpsleep.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.Night
import com.seemantgeolabs.xpsleep.core.SleepDay
import com.seemantgeolabs.xpsleep.core.eligible

@Composable
fun SleepDaySettings(vm: SleepModel, day: SleepDay) {
    val use24 = Local24.current
    fun update(value: SleepDay) = vm.settings { it.copy(reports = it.reports.copy(sleepDay = value)) }
    fun setTime(minute: Int) {
        val useEnd = if (day.cutoff == 0) minute >= 720 else day.endDate
        update(SleepDay(minute, minute != 0 && useEnd))
    }
    TimeRow("Sleep day starts", day.cutoff, onChange = ::setTime)
    Choices(listOf(0, 240, 720, 1080), day.cutoff, {
        when (it) {
            0 -> "Midnight"
            720 -> "Noon"
            else -> clockText(it, use24)
        }
    }, ::setTime)
    if (day.cutoff == 0) {
        Hint("Each entry counts toward the day you woke up. Change this time to group split sleep or evening naps.")
        return
    }
    Gap()
    Text("Label each sleep day by", style = face.titleMedium)
    Choices(listOf(false, true), day.endDate, { if (it) "End date" else "Start date" }) {
        update(day.copy(endDate = it))
    }
    val time = clockLabel(day.cutoff)
    val date = if (day.endDate) "Tuesday" else "Monday"
    Hint("If you wake between $time Monday and just before $time Tuesday, your entry counts toward $date.")
    Gap(6)
    Hint("Trends, challenges and morning comparisons use each entry’s time zone. Alarm times and journal dates stay the same.")
}

@Composable
fun SleepDayCaption(day: SleepDay) {
    if (day.cutoff == 0) return
    val label = if (day.endDate) "end date" else "start date"
    Hint("Sleep days start at ${clockLabel(day.cutoff)} and use the $label.")
    Gap(6)
}

@Composable
fun ReportDay(night: Night) {
    val day = LocalPrefs.current.reports.sleepDay.date(night)
    if (day != night.date && night.eligible) {
        Hint("Sleep day in trends: ${day.format(stamp("EEE, MMM d yyyy"))}", color = palette.secondary)
    }
}
