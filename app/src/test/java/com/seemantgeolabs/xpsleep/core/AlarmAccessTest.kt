package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class AlarmAccessTest {
    private val file = "content://audio/selected"
    private val ready = AlarmAccess(true, true, true, 1, 7, true, AlarmInterruption.ALLOWED, setOf(file))
    private val bell = Alarm()
    private val silent = bell.copy(tone = Tone.SILENT)
    private val music = bell.copy(tone = Tone.LOCAL, audioUri = file)

    @Test fun onlyEnabledAlarmsWithAnIssueNeedAWarning() {
        for (tone in Tone.entries) assertNull(ready.warning(music.copy(tone = tone)))
        val blocked = ready.copy(exact = false, notifications = false, fullScreen = false, volume = 0, vibrator = false)
        assertNull(blocked.warning(bell.copy(enabled = false)))
        assertEquals(AlarmIssue.SCHEDULING, blocked.warning(bell))
        assertEquals(AlarmIssue.SCHEDULING, blocked.warning(silent))
        assertEquals(AlarmIssue.VIBRATION, blocked.copy(exact = true).warning(silent))
        assertEquals(AlarmIssue.MUTED, blocked.copy(exact = true).warning(bell))
        assertNull(ready.copy(volume = 0).warning(silent))
        assertNull(ready.copy(vibrator = false).warning(bell.copy(vibrate = false)))
    }

    @Test fun notificationsAndFullScreenAccessAreIndependentOfTheAlarmChannelVolume() {
        val blocked = ready.copy(notifications = false, fullScreen = false)
        assertEquals(AlarmIssue.NOTIFICATIONS, blocked.warning(bell))
        assertEquals(AlarmIssue.NOTIFICATIONS, blocked.copy(fullScreen = true).warning(bell))
        assertEquals(AlarmIssue.LOCK_SCREEN, blocked.copy(notifications = true).warning(bell))
        val quiet = blocked.copy(interruption = AlarmInterruption.SILENCED)
        assertEquals(AlarmIssue.SILENCED, quiet.warning(bell))
        assertEquals(AlarmIssue.SILENCED, quiet.warning(silent))
        assertEquals(AlarmIssue.PRIORITY, ready.copy(interruption = AlarmInterruption.CHECK_PRIORITY).warning(bell))
    }

    @Test fun aMissingMotorCannotProvideTheFirstSignalDuringASoundDelay() {
        val delayed = bell.copy(options = WakeOptions(soundDelaySec = 1440))
        val noMotor = ready.copy(vibrator = false)
        assertNull(ready.warning(delayed))
        assertEquals(AlarmIssue.DELAY, noMotor.warning(delayed))
        assertNull(noMotor.warning(bell.copy(options = WakeOptions(vibrationDelaySec = 1440))))
        assertNull(noMotor.warning(delayed.copy(enabled = false)))
        assertEquals(AlarmIssue.MUTED, noMotor.copy(volume = 0).warning(delayed))
        assertEquals(AlarmIssue.VIBRATION, noMotor.warning(delayed.copy(tone = Tone.SILENT)))
    }

    @Test fun fileAccessFollowsTheSelectedDocumentAndBuiltInTonesIgnoreIt() {
        val restored = ready.copy(files = setOf("$file-other"))
        assertEquals(AlarmIssue.AUDIO_FILE, restored.warning(music))
        assertEquals(AlarmIssue.AUDIO_FILE, ready.warning(music.copy(audioUri = "")))
        assertNull(restored.warning(music.copy(tone = Tone.SYSTEM)))
        assertNull(ready.warning(music))
        assertEquals(AlarmIssue.entries.size, AlarmIssue.entries.map { it.message }.filter(String::isNotBlank).toSet().size)
    }
}
