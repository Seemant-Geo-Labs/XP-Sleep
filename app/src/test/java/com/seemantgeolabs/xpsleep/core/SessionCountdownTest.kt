package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class SessionCountdownTest {
    private val start = 1_798_215_600_789L
    private val nap = NapSettings(20, true, 10, true)
    private val defaults = Alarm(tone = Tone.HARP, smartMin = 30, challenge = Challenge.MATH, snoozeMin = 7,
        options = WakeOptions(goalFirst = true, backupAfterMin = 2, stopOnDismiss = false))
    private val room = Preferences(motion = false, light = true, noise = true, delayMin = 15,
        oximeter = BleSensor("Oxygen", "11:22:33:44:55:66"), napDefaults = nap, alarmDefaults = defaults)
    private val sonar = room.copy(sonar = true)
    private val strap = room.copy(bleAddress = "11:22:33:44:55:77")
    private val motion = room.copy(motion = true)
    private val denied = SensorAccess(motion = false, microphone = false, speaker = false, bluetooth = false)

    @Test fun anAccessibleSelectedActivitySourceIsEnoughAndRoomSensorsNeverQualify() {
        val selections = listOf(room, motion, sonar, strap, strap.copy(sonar = true, motion = true))
        for (mask in 0..15) {
            val access = SensorAccess(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0)
            val expected = listOf(false, mask and 1 != 0, mask and 6 == 6, mask and 8 != 0, mask !in setOf(0, 2, 4))
            assertEquals(expected, selections.map { access.supportsActivity(it.checked()) })
            for ((prefs, available) in selections.zip(expected)) {
                val alarm = requireNotNull(prefs.sessionCountdown(start, nap, null, access))
                assertEquals(available, alarm.waitForRest)
                assertEquals(if (available) 10 else 0, alarm.alarm.smartMin)
                assertEquals(start + (if (available) 45 else 20) * MINUTE, alarm.alarm.fixed)
                assertEquals(prefs != room && !available, alarm.fixedWithoutSensor)
                val goal = requireNotNull(prefs.sessionCountdown(start, null, prefs.goalAlarm(10), access))
                assertFalse(goal.waitForRest)
                assertEquals(available, goal.alarm.options.goalFirst)
                assertEquals(if (available) 30 else 0, goal.alarm.smartMin)
                assertEquals(start + (if (available) 535 else 505) * MINUTE, goal.alarm.fixed)
                assertEquals(alarm.fixedWithoutSensor, goal.fixedWithoutSensor)
            }
        }
    }

    @Test fun aNapWithoutAccessUsesOnlyItsDurationAndKeepsPlaybackAndDismissalSettings() {
        for (choice in listOf(nap, nap.copy(waitForRest = false), nap.copy(smartMin = 0))) {
            val resolved = requireNotNull(sonar.sessionCountdown(start, choice, null, denied))
            val expected = choice.copy(waitForRest = false, smartMin = 0).toAlarm(start, sonar)
            assertTrue(resolved.fixedWithoutSensor)
            assertFalse(resolved.waitForRest)
            assertEquals(expected, resolved.alarm.checked().copy(id = expected.id))
            assertEquals(start + 20 * MINUTE, resolved.alarm.fixed)
            assertEquals(nap, sonar.napDefaults)
        }
        val fixed = nap.copy(waitForRest = false, smartMin = 0)
        assertFalse(requireNotNull(sonar.sessionCountdown(start, fixed, null, denied)).fixedWithoutSensor)
        val granted = requireNotNull(sonar.sessionCountdown(start, nap, null, SensorAccess.all))
        assertTrue(granted.waitForRest)
        assertEquals(nap.deadline(start), granted.alarm.fixed)
    }

    @Test fun withoutAStrapTheGoalStillIncludesTheSelectedSettlingAndExtraRest() {
        val requested = strap.goalAlarm(45)
        val resolved = requireNotNull(strap.sessionCountdown(start, null, requested, denied))
        val expected = strap.goalAlarm(45, smart = false).toAlarm(start, strap)
        assertEquals(expected, resolved.alarm.checked().copy(id = expected.id))
        assertTrue(resolved.fixedWithoutSensor)
        assertEquals(start + 540 * MINUTE, resolved.alarm.fixed)
        assertEquals(requested.earliest(start), resolved.alarm.fixed)
        assertEquals(30, requested.window)
        assertFalse(requireNotNull(strap.sessionCountdown(start, null, requested.copy(smart = false), denied)).fixedWithoutSensor)
    }

    @Test fun batteryReserveAtTheStartSkipsTheWindowButKeepsSensorsSelectedForCharging() {
        val prefs = motion.copy(batteryReserve = 10)
        val access = SensorAccess.all
        for (battery in listOf(Battery(10, false), Battery(9, false), Battery(11, false), Battery(10, true), null)) {
            val suspended = battery != null && !battery.charging && battery.percent <= 10
            val timer = requireNotNull(prefs.sessionCountdown(start, nap, null, access, battery))
            val goal = requireNotNull(prefs.sessionCountdown(start, null, prefs.goalAlarm(5), access, battery))
            assertEquals(suspended, timer.fixedWithoutSensor)
            assertEquals(suspended, goal.fixedWithoutSensor)
            assertEquals(!suspended, timer.waitForRest)
            assertEquals(start + (if (suspended) 20 else 45) * MINUTE, timer.alarm.fixed)
            assertEquals(start + (if (suspended) 500 else 530) * MINUTE, goal.alarm.fixed)
        }
        assertTrue(access.supportsActivity(prefs.copy(batteryReserve = 0), Battery(0, false)))
        assertTrue(prefs.hasActivitySensor)
    }

    @Test fun onlyAReviewedCountdownThatDependsOnSonarOpensTheMicrophoneEarly() {
        var starts = 0
        fun check(): Boolean { starts++; return false }
        val all = SensorAccess.all
        val fixed = nap.copy(waitForRest = false, smartMin = 0)
        assertNull(sonar.sessionCountdown(start, null, null, all, checkSonar = ::check))
        assertFalse(requireNotNull(sonar.sessionCountdown(start, fixed, null, all, checkSonar = ::check)).fixedWithoutSensor)
        val others = listOf(sonar.copy(motion = true), sonar.copy(bleAddress = strap.bleAddress))
        for (prefs in others) assertTrue(requireNotNull(prefs.sessionCountdown(start, nap, null, all, checkSonar = ::check)).waitForRest)
        for (access in listOf(all.copy(microphone = false), all.copy(speaker = false))) {
            assertTrue(requireNotNull(sonar.sessionCountdown(start, nap, null, access, checkSonar = ::check)).fixedWithoutSensor)
        }
        val low = sonar.copy(batteryReserve = 15)
        assertTrue(requireNotNull(low.sessionCountdown(start, nap, null, all, Battery(15, false), ::check)).fixedWithoutSensor)
        assertThrows(IllegalArgumentException::class.java) {
            sonar.sessionCountdown(start, null, sonar.copy(delayMin = 0).goalAlarm(), all, checkSonar = ::check)
        }
        assertEquals(0, starts)
        val blockedNap = requireNotNull(sonar.sessionCountdown(start, nap, null, all, checkSonar = ::check))
        assertEquals(1, starts)
        assertTrue(blockedNap.fixedWithoutSensor)
        assertFalse(blockedNap.waitForRest)
        assertEquals(start + 20 * MINUTE, blockedNap.alarm.fixed)
        val goal = sonar.goalAlarm(10)
        val blockedGoal = requireNotNull(sonar.sessionCountdown(start, null, goal, all, checkSonar = ::check))
        assertEquals(2, starts)
        assertEquals(goal.earliest(start), blockedGoal.alarm.fixed)
        assertEquals(0, blockedGoal.alarm.smartMin)
        val working = requireNotNull(sonar.sessionCountdown(start, nap, null, all) { starts++; true })
        assertEquals(3, starts)
        assertEquals(nap.deadline(start), working.alarm.fixed)
        assertTrue(working.waitForRest)
    }

    @Test fun ordinaryTrackingTimersAndChangedReviewsCannotAcquireASmartWindow() {
        assertNull(motion.sessionCountdown(start, null, null, SensorAccess.all))
        val timer = motion.copy(timerOnly = true)
        for (access in listOf(denied, SensorAccess.all)) {
            val goal = requireNotNull(timer.sessionCountdown(start, null, timer.goalAlarm(), access))
            assertEquals(start + 480 * MINUTE, goal.alarm.fixed)
            val brief = requireNotNull(timer.sessionCountdown(start, nap, null, access))
            assertEquals(start + 20 * MINUTE, brief.alarm.fixed)
            assertFalse(goal.fixedWithoutSensor || brief.fixedWithoutSensor || brief.waitForRest)
            assertThrows(IllegalArgumentException::class.java) { motion.sessionCountdown(start, nap, motion.goalAlarm(), access) }
            assertThrows(IllegalArgumentException::class.java) {
                motion.copy(delayMin = 0).sessionCountdown(start, null, motion.goalAlarm(), access)
            }
        }
    }
}
