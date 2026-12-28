package com.seemantgeolabs.xpsleep.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.SaveLocalDocument

@Composable
internal fun TimelineExport(vm: SleepModel, session: Session, version: ByteArray) {
    if (session.samples.isEmpty() && session.events.isEmpty()) return
    val id = session.night.id
    var reviewed by rememberSaveable(id) { mutableStateOf<ByteArray?>(null) }
    val picker = rememberLauncherForActivityResult(SaveLocalDocument("text/csv"), vm::exportTimeline)
    Gap()
    Secondary("Export timeline (CSV)", Icons.Rounded.Download, Modifier.fillMaxWidth(),
        enabled = vm.operation == null) { reviewed = version }
    if (!version.contentEquals(reviewed)) return
    val intervals = session.samples.size
    val stages = remember(session) {
        if (session.night.source == Source.SLEEP_AS_ANDROID) session.events.importedStages().size else 0
    }
    var clock by rememberSaveable { mutableStateOf(false) }
    var events by rememberSaveable { mutableStateOf(false) }
    val ready = intervals > 0 || stages > 0 || events
    AlertDialog(onDismissRequest = { reviewed = null }, title = { Text("Export timeline") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (intervals > 0) Hint("Includes ${quantity(intervals, "interval")} with elapsed time, available readings and activity. Missing readings stay blank.")
                if (stages > 0) Hint("Includes ${quantity(stages, "imported stage interval")}.")
                if (intervals + stages == 0) Hint("This entry has events only. Select event types to export them.")
                if (session.events.isNotEmpty()) Toggle("Include event types", events,
                    "${quantity(session.events.size, "event")}, including any sound labels and alarm responses.") { events = it }
                Toggle("Include dates and times", clock, "Use the local clock and UTC offset for each row.") { clock = it }
                Gap()
                Hint("Notes, dreams, tags, ratings and audio stay private. This spreadsheet is for analysis. Use a full backup to restore the timeline.")
                Gap(8)
                Hint("Anyone with the file can read it. Choose a private folder on this device.", color = palette.tertiary)
            }
        },
        confirmButton = {
            Button({
                vm.prepareTimeline(id, version, TimelineCsv(clock, events))
                reviewed = null
                picker.launch("XP-Sleep-timeline.csv")
            }, enabled = ready && vm.operation == null) { Text("Save CSV") }
        },
        dismissButton = { TextButton({ reviewed = null }) { Text("Cancel") } })
}
