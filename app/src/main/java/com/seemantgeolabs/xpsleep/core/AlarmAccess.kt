package com.seemantgeolabs.xpsleep.core

/** What the app can verify before bed. Priority mode may allow alarms on the owner's device. */
enum class AlarmInterruption { ALLOWED, CHECK_PRIORITY, SILENCED }

enum class AlarmIssue(val message: String) {
    SCHEDULING("This alarm isn’t scheduled. Allow exact alarms."),
    VIBRATION("This alarm uses vibration only. The device has no vibrator. Choose a sound."),
    DELAY("This device has no vibrator. Sound will start late. Choose Together under Sound and light."),
    MUTED("Your phone’s alarm volume is muted."),
    SILENCED("Do Not Disturb is set to silence alarms."),
    NOTIFICATIONS("Allow alarm notifications and pop-ups to see the alarm."),
    LOCK_SCREEN("Full-screen alarms are off. Check lock-screen access."),
    AUDIO_FILE("Select the alarm file again. If it can’t open, a built-in tone will play."),
    PRIORITY("Do Not Disturb is on. Check that alarms can interrupt it."),
}

data class AlarmAccess(
    val exact: Boolean,
    val notifications: Boolean,
    val fullScreen: Boolean,
    val volume: Int,
    val maximum: Int,
    val vibrator: Boolean,
    val interruption: AlarmInterruption,
    val files: Set<String>,
) {
    /** Show the most urgent issue first. Never unmute a phone or turn on sound without permission. */
    fun warning(alarm: Alarm): AlarmIssue? = when {
        !alarm.enabled -> null
        !exact -> AlarmIssue.SCHEDULING
        alarm.tone == Tone.SILENT && !vibrator -> AlarmIssue.VIBRATION
        alarm.tone != Tone.SILENT && volume == 0 -> AlarmIssue.MUTED
        interruption == AlarmInterruption.SILENCED -> AlarmIssue.SILENCED
        !vibrator && alarm.delaySound > 0 -> AlarmIssue.DELAY
        !notifications -> AlarmIssue.NOTIFICATIONS
        !fullScreen -> AlarmIssue.LOCK_SCREEN
        alarm.tone == Tone.LOCAL && alarm.audioUri !in files -> AlarmIssue.AUDIO_FILE
        interruption == AlarmInterruption.CHECK_PRIORITY -> AlarmIssue.PRIORITY
        else -> null
    }
}
