package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Recovery

@Composable
internal fun RecoveryActions(vm: SleepModel, run: Running, at: Long, reminder: String) {
    val expired = run.prefs.endRule.expires(run, at)
    val resumable = run.canResume(at)
    val checkpoint = !run.prefs.timerOnly && !run.finishesDuringPause
    Section(if (resumable) "Session in progress" else "Interrupted session")
    when {
        expired -> ExpiredHint(run, checkpoint)
        resumable -> ResumeHint(run, at)
        else -> Hint("This session is outside the 48-hour tracking window. You can still save it.")
    }
    if (reminder.isNotBlank()) {
        Gap()
        Hint(if (run.napAlarmId != null) "Saving or discarding this session cancels the nap alarm."
            else reminder.trim(), color = palette.tertiary)
    }
    Gap()
    when {
        expired -> Primary("Save at time limit", Icons.Rounded.Save) { vm.recover(run, Recovery.LIMIT) }
        resumable -> Primary("Resume tracking", Icons.Rounded.PlayArrow) { vm.requestStart(resume = run) }
        else -> Primary("Save to journal", Icons.Rounded.Save) { vm.recover(run, Recovery.CHECKPOINT) }
    }
    if (resumable || expired && checkpoint) {
        Gap()
        val label = if (expired) "Save to last checkpoint" else "Save to journal"
        Secondary(label, Icons.Rounded.Save, Modifier.fillMaxWidth()) { vm.recover(run, Recovery.CHECKPOINT) }
    }
}

@Composable
private fun ExpiredHint(run: Running, checkpoint: Boolean) {
    val duration = minutesText(run.prefs.endRule.limitMin)
    Hint(when {
        run.prefs.timerOnly -> "The timer reached its $duration limit. Save it and confirm sleep time in the report."
        checkpoint -> "The $duration limit has passed. Save the full interval with gaps for missing readings, or stop at the last checkpoint."
        else -> "The $duration limit passed during your break. Saving keeps the pause up to that limit."
    })
}

@Composable
private fun ResumeHint(run: Running, at: Long) {
    Hint(when {
        run.prefs.timerOnly -> "Resume the timer or save elapsed time up to now. You can confirm sleep time in your report."
        run.resumeAt != null -> "Save the last readings and the time already spent on this break. Any later markers stay in the journal."
        else -> "If tracking was interrupted, resume it or save the readings up to the last checkpoint."
    })
    when {
        run.finishesDuringPause -> Hint("The session will finish during this break unless you resume early.")
        run.resumeDue(at) -> Hint("The timed pause has ended.")
        run.resumeAt != null -> Hint("Resuming this session keeps the rest of your timed pause.")
    }
}
