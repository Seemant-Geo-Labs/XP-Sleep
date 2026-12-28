package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class ConfigurationTest {
    private val prefs = Preferences()
    private val alarm = Alarm(id = "weekdays")
    private val wake = WakeOptions()
    private val day = 47_500L
    private val last = 4_102_444_800_000L
    private val tag = "t".repeat(40)

    @Test fun scheduleTimingAndOvernightSafetyLimits() {
        bounds(60..960) { prefs.copy(goalMin = it).checked() }
        bounds(0..1439) { prefs.copy(bedtime = it).checked() }
        bounds(-1..180) { prefs.copy(remindMin = it).checked() }
        bounds(0..120) { prefs.copy(delayMin = it).checked() }
        bounds(1..100) { prefs.copy(sensitivity = it).checked() }
        bounds(1..365) { prefs.copy(clipDays = it).checked() }
        bounds(0..720) { prefs.copy(soundMin = it).checked() }
        bounds(0..720) { prefs.copy(lucidMin = it).checked() }
        for (hz in listOf(18_000, 19_000, 20_000)) prefs.copy(carrierHz = hz).checked()
        invalid { prefs.copy(carrierHz = 19_001).checked() }
        assertFalse(prefs.usesMic)
        assertTrue(prefs.copy(sonar = true).usesMic)
        assertTrue(prefs.copy(noise = true).usesMic)
    }

    @Test fun clipsAndVibrationRequireSoundConsent() {
        invalid { prefs.copy(clips = true).checked() }
        invalid { prefs.copy(nudge = true).checked() }
        invalid { prefs.copy(sonar = true, clips = true).checked() }
        val enabled = prefs.copy(noise = true, clips = true, nudge = true).checked()
        val snoreOff = prefs.soundDetection.adjust(SoundCategory.SNORE, Sensitivity.OFF)
        invalid { enabled.copy(soundDetection = snoreOff).checked() }
        enabled.copy(soundDetection = snoreOff, nudge = false).checked()
        bounds(0..100) { prefs.copy(mix = mapOf("rain" to it)).checked() }
        prefs.copy(mix = SOUNDS.keys.associateWith { 20 }).checked()
        invalid { prefs.copy(mix = mapOf("unsupported" to 55)).checked() }
        invalid { prefs.copy(mix = (1..17).associate { "$it" to 0 }).checked() }
    }

    @Test fun preferencesValidateBluetoothTagAndNestedSettings() {
        val good = prefs.copy(bleAddress = "AA:BB:12:34:59:F0", bleName = "n".repeat(128), favoriteTags = List(32) { tag })
        good.checked()
        invalid { good.copy(bleAddress = "00:11:22:33:44").checked() }
        invalid { good.copy(bleAddress = "aa:11:22:33:44:55").checked() }
        invalid { good.copy(bleName = good.bleName + "x").checked() }
        invalid { good.copy(favoriteTags = good.favoriteTags + "a").checked() }
        invalid { good.copy(favoriteTags = listOf("")).checked() }
        invalid { good.copy(favoriteTags = listOf(tag + "x")).checked() }
        good.copy(favoriteTags = listOf("x")).checked()
        invalid { prefs.copy(alarmDefaults = alarm.copy(kind = AlarmKind.NAP, fixed = 1)).checked() }
        invalid { prefs.copy(napDefaults = NapSettings(4)).checked() }
        invalid { prefs.copy(endRule = EndRule(50)).checked() }
        invalid { prefs.copy(schedule = BedSchedule(0)).checked() }
        invalid { prefs.copy(reports = ReportOptions(101)).checked() }
        invalid { prefs.copy(soundDetection = SoundSettings(clipDb = -90)).checked() }
    }

    @Test fun newAlarmsKeepOnlyConfiguredDefaults() {
        val configured = alarm.copy(title = "Early", minute = 0, days = 31, date = 10, enabled = false, skipDay = 17,
            consumedDay = 18, parent = "parent", count = 1, backupTurn = 1, snoozedMin = 22, stopSnoozeAt = last,
            repeat = RepeatRule(resumeDay = 12), options = WakeOptions(difficulty = 3), challenge = Challenge.MATH)
        val ready = prefs.copy(alarmDefaults = configured, bedtime = 1415, goalMin = 430).newAlarm().checked()
        assertNotEquals(configured.id, ready.id)
        assertEquals(Alarm(id = ready.id, minute = 405, options = configured.options, challenge = Challenge.MATH), ready)
    }

    @Test fun newAlarmClockTimesUseBothTheBedtimeAndTheGoalAcrossMidnight() {
        for (bedtime in listOf(0, 1, 479, 480, 1320, 1439)) {
            for (goal in listOf(60, 61, 420, 480, 960)) {
                val next = prefs.copy(bedtime = bedtime, goalMin = goal).checked().newAlarm()
                assertEquals(bedtime.clock().plusMinutes(goal.toLong()), next.minute.clock())
            }
        }
    }

    @Test fun alarmVolumeAndTimingLimits() {
        bounds(0..1439) { alarm.copy(minute = it).checked() }
        bounds(0..127) { alarm.copy(days = it).checked() }
        bounds(0..120) { alarm.copy(smartMin = it).checked() }
        bounds(1..100) { alarm.copy(volume = it).checked() }
        bounds(0..1440) { alarm.copy(fadeSec = it).checked() }
        bounds(1..60) { alarm.copy(snoozeMin = it).checked() }
        bounds(0..20) { alarm.copy(snoozes = it).checked() }
        bounds(0..60) { alarm.copy(checkMin = it).checked() }
        bounds(0..20) { alarm.copy(count = it).checked() }
        bounds(0..3) { alarm.copy(backupTurn = it).checked() }
        bounds(0..1200) { alarm.copy(snoozedMin = it).checked() }
    }

    @Test fun wakeOptionsKeepTheInitialSignalAudibleOrTactile() {
        bounds(0..1440) { wake.copy(vibrationDelaySec = it).checked() }
        bounds(1..3) { wake.copy(difficulty = it).checked() }
        bounds(0..30) { wake.copy(backupAfterMin = it).checked() }
        bounds(1..10) { wake.copy(backupLengthMin = it).checked() }
        bounds(1..3) { wake.copy(backupCount = it).checked() }
        bounds(10..960) { wake.copy(durationMin = it).checked() }
        bounds(0..180) { wake.copy(reminderMin = it).checked() }
        bounds(0..1440) { wake.copy(soundDelaySec = it).checked() }
        bounds(0..240) { wake.copy(snooze = SnoozeRule(budgetMin = it)).checked() }
        wake.copy(durationMin = 0).checked()
        invalid { alarm.copy(options = wake.copy(soundDelaySec = 30, vibrationDelaySec = 5)).checked() }
        invalid { alarm.copy(vibrate = false, options = wake.copy(soundDelaySec = 1)).checked() }
        invalid { alarm.copy(tone = Tone.SILENT, vibrate = false).checked() }
    }

    @Test fun alarmIdentityAudioAndChallengeLimits() {
        val title = "a".repeat(80)
        val token = "t".repeat(128)
        val uri = "content://" + "x".repeat(2037)
        alarm.copy(title = title, token = token, audioUri = uri, parent = "id", challenge = Challenge.NFC).checked()
        invalid { alarm.copy(id = "").checked() }
        invalid { alarm.copy(title = title + "x").checked() }
        invalid { alarm.copy(token = token + "x").checked() }
        invalid { alarm.copy(audioUri = uri + "x").checked() }
        invalid { alarm.copy(audioUri = "https://example.org/audio").checked() }
        val local = alarm.copy(tone = Tone.LOCAL)
        for (file in listOf("", " ", uri, "content://user@source/audio", "content://source/a\nb")) {
            invalid { local.copy(audioUri = file).checked() }
        }
        local.copy(audioUri = "content://source/audio%20track.wav").checked()
        invalid { alarm.copy(parent = "?").checked() }
        for (challenge in listOf(Challenge.NFC, Challenge.QR, Challenge.BARCODE)) {
            invalid { alarm.copy(challenge = challenge).checked() }
            invalid { alarm.copy(challenge = challenge, token = "   ").checked() }
            alarm.copy(challenge = challenge, token = "x").checked()
        }
    }

    @Test fun datesMustMatchTheAlarmKind() {
        for (d in listOf(0L, day)) alarm.copy(date = d, skipDay = d, consumedDay = d).checked()
        for (d in listOf(-1L, day + 1)) {
            invalid { alarm.copy(date = d).checked() }
            invalid { alarm.copy(skipDay = d).checked() }
            invalid { alarm.copy(consumedDay = d).checked() }
        }
        val timer = alarm.copy(kind = AlarmKind.NAP)
        invalid { timer.checked() }
        invalid { alarm.copy(fixed = 1).checked() }
        for (epoch in listOf(1L, last)) timer.copy(fixed = epoch, stopSnoozeAt = epoch).checked()
        for (epoch in listOf(0L, last + 1)) {
            invalid { timer.copy(fixed = epoch).checked() }
            invalid { alarm.copy(stopSnoozeAt = epoch).checked() }
        }
    }
}
