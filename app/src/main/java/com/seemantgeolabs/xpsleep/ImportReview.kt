package com.seemantgeolabs.xpsleep

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.seemantgeolabs.xpsleep.core.Alarm
import com.seemantgeolabs.xpsleep.core.ImportBatch
import com.seemantgeolabs.xpsleep.core.RestoreOptions
import com.seemantgeolabs.xpsleep.core.RestorePlan
import com.seemantgeolabs.xpsleep.data.Library

/** Consent belongs to one preview. The view model retains it across rotation only. */
class ImportReview(val batch: ImportBatch, val original: Library) {
    val plan = RestorePlan(original.history, batch)
    var options by mutableStateOf(RestoreOptions())
        private set
    var reviewedAlarms by mutableStateOf<List<Alarm>?>(null)
        private set

    fun preferences(enabled: Boolean) {
        options = options.copy(preferences = enabled, sensors = false, recordClips = false, automation = false)
    }

    fun alarms(current: List<Alarm>?) {
        reviewedAlarms = current
        options = options.copy(alarms = current != null, automation = false)
    }

    fun sensors(enabled: Boolean) {
        options = options.copy(sensors = enabled, recordClips = false, automation = false)
    }

    fun recordClips(enabled: Boolean) { options = options.copy(recordClips = enabled) }
    fun automation(enabled: Boolean) { options = options.copy(automation = enabled) }
    fun replace(enabled: Boolean) { options = options.copy(replaceMatches = enabled) }
    fun audio(enabled: Boolean) { options = options.copy(audio = enabled) }

    fun alarmsChanged(current: List<Alarm>) = options.alarms && reviewedAlarms != current

    fun canImport(current: Library, alarms: List<Alarm>): Boolean {
        if (current.active != null || current.changedSince(original, options.preferences) || alarmsChanged(alarms)) return false
        return plan.additions.isNotEmpty() || options.preferences || options.alarms ||
            options.replaceMatches && plan.matches.isNotEmpty()
    }
}
