package com.seemantgeolabs.xpsleep.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.Trends
import com.seemantgeolabs.xpsleep.core.diary
import com.seemantgeolabs.xpsleep.platform.SaveLocalDocument

@Composable
fun DiaryExport(vm: SleepModel, data: Trends) {
    var open by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(SaveLocalDocument("application/pdf"), vm::exportDiary)
    Gap()
    Secondary("Export sleep diary (PDF)", Icons.Rounded.PictureAsPdf, Modifier.fillMaxWidth(),
        enabled = vm.operation == null) { open = true }
    if (!open) return
    var readings by rememberSaveable { mutableStateOf(false) }
    var ratings by rememberSaveable { mutableStateOf(false) }
    val hasReadings = remember(data) { data.diary(includeReadings = true).rows.any { it.readings != null } }
    val hasRatings = data.logged.any { it.main?.morningRating != null }
    AlertDialog(onDismissRequest = { open = false }, title = { Text("Export sleep diary") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val format = stamp("MMM d, yyyy")
                Text("${data.start.format(format)} – ${data.until.format(format)}", style = face.titleMedium)
                Gap(8)
                Hint("Includes daily totals, naps, time in bed, efficiency and source. Notes, dreams, tags and recordings stay private.")
                if (data.tag != null) Hint("Only matching sleep days appear. The PDF omits the tag name.")
                if (hasReadings) Toggle("Include readings", readings,
                    "Pulse, oxygen, HRV, breathing and possible snoring for the longest night each day.") { readings = it }
                if (hasRatings) Toggle("Include morning ratings", ratings) { ratings = it }
                Gap()
                Hint("Anyone with this PDF can read it. Choose a private folder on this device.", color = palette.tertiary)
            }
        },
        confirmButton = { Button({
            val diary = data.diary(readings && hasReadings, ratings && hasRatings)
            vm.pendingDiary = diary
            open = false
            picker.launch(diary.filename)
        }) { Text("Save PDF") } },
        dismissButton = { TextButton({ open = false }) { Text("Cancel") } })
}
