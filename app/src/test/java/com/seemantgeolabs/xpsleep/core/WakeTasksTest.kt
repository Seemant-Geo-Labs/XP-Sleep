package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class WakeTasksTest {
    private val clock = Timebase(5, 1_790_000_000_000L)
    private val start = 100_000L
    private val at = clock.at(start)
    private val options = WakeOptions(ringMin = 1, extraTasks = listOf(Challenge.ORDER, Challenge.MATH), lowerDuringTask = true)
    private val alarm = Alarm(challenge = Challenge.MATH, options = options, volume = 80, fadeSec = 20)
    private val ring = Ring(Due(alarm, at), at, clock = clock)

    @Test fun oldAndNewSettingsKeepTheOrderAndAnOptionalHold() {
        val single = json.decodeFromString<Alarm>("""{"challenge":"MEMORY","options":{}}""").checked()
        assertEquals(listOf(Challenge.MEMORY), single.tasks)
        assertEquals("Memory", single.taskLabel)
        assertFalse(single.options.lowerDuringTask)
        val off = single.firstTask(Challenge.NONE)
        assertEquals(emptyList<Challenge>(), off.tasks)
        assertEquals("Off", off.taskLabel)
        assertEquals("Hold to dismiss", off.copy(options = WakeOptions(hold = true)).taskLabel)
        assertEquals("3 tasks · Math first", alarm.taskLabel)
        assertEquals(listOf(Challenge.MATH, Challenge.ORDER, Challenge.MATH), alarm.tasks)
        assertEquals(alarm, json.decodeFromString<Alarm>(json.encodeToString(alarm.checked())).checked())
        assertEquals(alarm.tasks, alarm.followUp(at, true)?.tasks)
        assertEquals(alarm.tasks, alarm.copy(checkMin = 10).followUp(at, false)?.tasks)
        assertEquals(alarm.tasks, Preferences(alarmDefaults = alarm).newAlarm().tasks)
    }

    @Test fun changingTheFirstTaskClearsItsTokenAndTurningItOffRemovesAllFurtherTasks() {
        val saved = alarm.copy(challenge = Challenge.QR, token = "fixture")
        assertSame(saved, saved.firstTask(Challenge.QR))
        val next = saved.firstTask(Challenge.SHAKE)
        assertEquals("", next.token)
        assertEquals(listOf(Challenge.SHAKE, Challenge.ORDER, Challenge.MATH), next.checked().tasks)
        assertEquals(listOf(Challenge.QR, Challenge.ORDER, Challenge.MATH), saved.checked().tasks)
        val off = next.firstTask(Challenge.NONE)
        assertEquals(emptyList<Challenge>(), off.checked().options.extraTasks)
        assertFalse(off.options.lowerDuringTask)
        assertEquals(listOf(Challenge.MATH), off.firstTask(Challenge.MATH).tasks)
    }

    @Test fun rejectUnplayableImportedSequences() {
        val noFollowUp = setOf(Challenge.QR, Challenge.NFC, Challenge.BARCODE, Challenge.NONE)
        assertEquals(Challenge.entries - noFollowUp, additionalTasks)
        for (second in additionalTasks) {
            val one = alarm.copy(options = options.copy(extraTasks = listOf(second)))
            assertEquals(listOf(Challenge.MATH, second), one.checked().tasks)
        }
        for (invalid in noFollowUp) assertThrows(IllegalArgumentException::class.java) {
            alarm.copy(options = options.copy(extraTasks = listOf(Challenge.TYPE, invalid))).checked()
        }
        assertThrows(IllegalArgumentException::class.java) { alarm.copy(challenge = Challenge.NONE).checked() }
        assertThrows(IllegalArgumentException::class.java) {
            alarm.copy(options = options.copy(extraTasks = List(3) { Challenge.MATH })).checked()
        }
    }

    @Test fun aTemporaryReductionStaysBoundToTheOccurrenceAndElapsedClock() {
        val shifted = clock.copy(origin = clock.origin + 10 * HOUR)
        val quiet = requireNotNull(ring.lowerForTask(shifted, start + 1000))
        assertEquals(ring.occurrence, quiet.occurrence)
        assertEquals(start + 31_000, quiet.untilElapsed)
        assertEquals(30_000L, quiet.remaining(ring, start + 1000))
        assertEquals(1L, quiet.remaining(ring, start + 30_999))
        assertEquals(0L, quiet.remaining(ring, start + 31_000))
        assertEquals(0L, quiet.remaining(ring, start + 40_000))
        assertEquals(0L, quiet.remaining(ring.copy(occurrence = newId()), start + 2000))
        assertEquals(0.1f, alarm.taskGain(10_000, 21_000), 0f)
        assertEquals(0.2f, alarm.taskGain(30_999, 1), 0f)
        assertEquals(0.8f, alarm.taskGain(31_000, 0), 0f)
        assertEquals(0.8f, alarm.taskGain(31_000, -1), 0f)
    }

    @Test fun theFinalFiveSecondsAndAllBackupAttemptsAlwaysUseNormalGain() {
        val backup = requireNotNull(alarm.copy(options = options.copy(backupAfterMin = 1)).backup(at))
        val noReduction = listOf(
            backup, alarm.copy(tone = Tone.SILENT), alarm.copy(options = options.copy(lowerDuringTask = false)),
            alarm.copy(challenge = Challenge.NONE, options = WakeOptions(lowerDuringTask = true)),
        )
        for (item in noReduction) {
            assertEquals(0L, item.lowerDuration(20_000))
            assertEquals(item.gainAt(20_000), item.taskGain(20_000, 2000), 0f)
        }
        assertEquals(1f, backup.taskGain(20_000, 1000), 0f)
        val delayed = alarm.copy(options = options.copy(soundDelaySec = 120))
        assertEquals(0L, delayed.lowerDuration(49_999))
        assertEquals(5000L, delayed.lowerDuration(50_000))
        assertEquals(1L, alarm.lowerDuration(54_999))
        assertEquals(0L, alarm.lowerDuration(55_000))
        assertEquals(0L, alarm.lowerDuration(65_000))
        assertEquals(0.8f, alarm.taskGain(55_000, 1), 0f)
        assertNull(ring.lowerForTask(clock, start - 1))
        assertNull(ring.lowerForTask(clock, start + 54_001))
        assertEquals(start + 55_000, ring.lowerForTask(clock, start + 54_000)?.untilElapsed)
        assertEquals(start + 55_000, ring.lowerForTask(clock, start + 25_000)?.untilElapsed)
    }
}
