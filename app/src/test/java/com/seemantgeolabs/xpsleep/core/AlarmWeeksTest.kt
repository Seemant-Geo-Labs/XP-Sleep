package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AlarmWeeksTest {
    private val zone = ZoneId.of("Europe/Paris")
    private val lastMonday = LocalDate.of(2026, 12, 28) // ISO week 53
    private val weekOne = lastMonday.plusWeeks(1)
    private val weekTwo = lastMonday.plusWeeks(2)
    private val first = lastMonday.at(390, zone)
    private val base = Alarm(days = 1, minute = 390, options = WakeOptions(durationMin = 480, smartStart = true))
    private val odd = base.copy(repeat = RepeatRule(weeks = AlarmWeeks.ODD))
    private val even = base.copy(repeat = RepeatRule(weeks = AlarmWeeks.EVEN))
    private val alternate = base.copy(repeat = RepeatRule(weeks = AlarmWeeks.ALTERNATE,
        firstWeek = lastMonday.plusDays(4).toEpochDay()))

    @Test fun aMaskWithNoRecognizableWeekdaysCannotScheduleAnOccurrence() {
        val broken = base.copy(days = 128)
        assertThrows(IllegalArgumentException::class.java) { broken.checked() }
        assertNull(broken.next(first, zone))
        assertNull(broken.nextReminder(first, true, zone))
        assertTrue(listOf(broken).weekAhead(first, zone).values.all { it.isEmpty() })
    }

    @Test fun oldSchedulesKeepTheirWeekdaysAndOldBackupsUseEveryWeek() {
        assertEquals(RepeatRule(), json.decodeFromString<RepeatRule>("{}"))
        assertEquals(AlarmWeeks.EVERY, base.repeat.weeks)
        for (i in 0L..54L) {
            val date = lastMonday.plusWeeks(i)
            assertEquals(390, base.minuteOn(date))
            assertNull(base.minuteOn(date.plusDays(1)))
            assertEquals(date.at(390, zone), base.next(date.at(389, zone), zone))
        }
        for (alarm in listOf(base, odd, even, alternate)) {
            assertEquals(alarm, json.decodeFromString<Alarm>(json.encodeToString(alarm.checked())).checked())
            assertEquals(RepeatRule(), requireNotNull(alarm.followUp(first, true)).repeat)
        }
    }

    @Test fun isoNumbersAndAlternatingWeeksDifferAcrossWeekFiftyThree() {
        assertEquals(first, odd.next(first - 1, zone))
        assertEquals(weekOne.at(390, zone), odd.next(first, zone))
        assertEquals(weekTwo.at(390, zone), even.next(first - 7 * DAY, zone))
        assertEquals(weekTwo.at(390, zone), alternate.next(first, zone))
        assertEquals(first, alternate.next(first - 90 * DAY, zone))
        assertNull(alternate.minuteOn(lastMonday.minusWeeks(2)))
        assertNull(alternate.usualMinute(lastMonday.minusWeeks(2)))
        assertNull(odd.minuteOn(weekTwo))
        assertNull(even.minuteOn(weekOne))
        val sunday = lastMonday.plusDays(6)
        assertEquals(390, odd.copy(days = 64).minuteOn(sunday))
        assertEquals(390, alternate.copy(days = 64).minuteOn(sunday))
        assertNull(even.copy(days = 64).minuteOn(sunday))
        assertEquals(weekTwo.at(390, zone) - 495 * MINUTE, even.nextReminder(first, false, zone)?.at)
        assertEquals(weekTwo.at(390, zone) - 65 * MINUTE, alternate.nextReminder(first, true, zone)?.at)
    }

    @Test fun previewOverridesAndBreaksUseTheSameCalendarAsDelivery() {
        val extra = alternate.changeDate(weekOne, 725, first, zone).checked()
        val moved = extra.changeDate(weekTwo, 422, first, zone)
        val skipped = moved.changeDate(weekTwo.plusWeeks(2), null, first, zone)
        val at = weekOne.at(0, zone)
        assertEquals(weekOne.at(725, zone), skipped.next(first, zone))
        assertEquals(weekTwo.at(422, zone), skipped.next(weekOne.at(725, zone), zone))
        assertEquals(weekTwo.plusWeeks(4).at(390, zone), skipped.next(weekTwo.at(422, zone), zone))
        val slots = listOf(skipped, odd, even).weekAhead(at, zone).values.flatten()
        assertEquals(listOf(odd.id, skipped.id), slots.map { it.alarm.id })
        assertEquals(listOf(weekOne.at(390, zone), weekOne.at(725, zone)), slots.map { it.at })
        val paused = skipped.copy(repeat = skipped.repeat.copy(resumeDay = weekTwo.toEpochDay()))
        assertEquals(weekTwo.at(422, zone), paused.next(first, zone))
        assertFalse(paused.canChange(weekOne))
        assertEquals(alternate, extra.changeDate(weekOne, null, first, zone))
        assertEquals(weekTwo.at(390, zone), alternate.copy(skipDay = lastMonday.toEpochDay()).next(first - 1, zone))
    }

    @Test fun sparseSchedulesStillFindTheFirstActiveDateAfterSixtySkips() {
        for (alarm in listOf(odd, even, alternate)) {
            val due = generateSequence(first - DAY) { after -> alarm.next(after, zone) }.drop(1).take(63).toList()
            val dates = due.map { it.local(zone).toLocalDate().toEpochDay() }
            val skipped = dates.take(60).associateWith { null }
            val updated = alarm.copy(repeat = alarm.repeat.copy(exceptions = skipped),
                skipDay = dates[60], consumedDay = dates[61]).checked()
            assertEquals(due[62], updated.next(first - DAY, zone))
        }
    }

    @Test fun aPassedTimeAndEveryKindOfSkipCanPushTheNextAlarmToTheLastSearchDay() {
        for ((alarm, weeks) in listOf(base to 1L, alternate to 2L)) {
            fun monday(index: Int) = lastMonday.plusWeeks(index * weeks)
            val changes = (3..62).associate { monday(it).toEpochDay() to null }
            val schedule = alarm.copy(consumedDay = monday(1).toEpochDay(), skipDay = monday(2).toEpochDay(),
                repeat = alarm.repeat.copy(exceptions = changes)).checked()
            assertEquals(first, schedule.next(first - 1, zone))
            val expected = monday(63).at(390, zone)
            assertEquals(expected, schedule.next(first, zone))
            assertEquals(expected - 65 * MINUTE, schedule.nextReminder(first, true, zone)?.at)
            assertEquals(expected - 495 * MINUTE, schedule.nextReminder(first, false, zone)?.at)
        }
    }

    @Test fun weekAnchorsSurviveDaylightSavingAndTravel() {
        val march = LocalDate.of(2027, 3, 22)
        val rule = alternate.repeat.copy(firstWeek = march.toEpochDay())
        val alarm = alternate.copy(repeat = rule)
        val expected = march.plusWeeks(2)
        val firstMonday = march.at(390, zone)
        assertEquals(firstMonday + 14 * DAY - HOUR, alarm.next(firstMonday, zone))
        val travel = ZoneId.of("Pacific/Auckland")
        assertEquals(expected.at(390, travel), alarm.next(march.at(390, travel), travel))
        assertEquals(390, alarm.minuteOn(expected))
        assertNull(alarm.minuteOn(march.plusWeeks(1)))
        assertFalse(alarm.canChange(march.minusDays(1)))
    }

    @Test fun weekRulesCannotBeAttachedToOneTimeAlarmsOrShiftRotations() {
        val noAnchor = alternate.repeat.copy(firstWeek = null)
        assertThrows(IllegalArgumentException::class.java) { noAnchor.enabled(lastMonday, 127) }
        for (a in listOf(odd, even, alternate)) {
            assertThrows(IllegalArgumentException::class.java) { a.copy(days = 0).checked() }
            assertThrows(IllegalArgumentException::class.java) { a.copy(days = 127, repeat = a.repeat.copy(firstShift = 0)).checked() }
        }
        for (rule in listOf(odd.repeat, even.repeat, RepeatRule())) {
            assertThrows(IllegalArgumentException::class.java) { rule.copy(firstWeek = 0).validate(1) }
        }
        for (day in listOf(null, -1L, 47_501L)) {
            assertThrows(IllegalArgumentException::class.java) { alternate.repeat.copy(firstWeek = day).validate(127) }
        }
        alternate.repeat.copy(firstWeek = 0L).validate(1)
        alternate.repeat.copy(firstWeek = 47_500L).validate(127)
    }
}
