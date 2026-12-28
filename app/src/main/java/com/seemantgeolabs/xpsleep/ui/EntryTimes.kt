package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.core.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

@Composable
internal fun EntryTimes(n: Night, editable: Boolean, update: (Night) -> Unit) {
    val zone = n.zoneId
    if (zone != LocalZone.current) Hint("Times in ${zone.id.replace('_', ' ')}")
    if (editable) {
        EntryTime("Start", n.start, zone) { update(n.copy(start = it)) }
        EntryTime("End", n.end, zone) { update(n.copy(end = it)) }
    } else {
        val date = stamp("MMM d, yyyy")
        StatLine("Start", "${n.start.local(zone).format(date)} · ${timeLabel(n.start, zone)}")
        StatLine("End", "${n.end.local(zone).format(date)} · ${timeLabel(n.end, zone)}")
        if (n.source != Source.TIMER) Hint("The original times preserve this entry’s readings and estimates.")
    }
}

@Composable
private fun EntryTime(name: String, time: Long, zone: ZoneId, update: (Long) -> Unit) {
    val context = LocalContext.current
    val use24 = Local24.current
    val local = time.local(zone)
    val day = local.toLocalDate()
    val minute = local.toLocalTime().minutes()
    val date = day.format(stamp("MMM d, yyyy"))
    val clock = clockLabel(minute)
    var skipped by rememberSaveable(time, zone.id) { mutableStateOf<LocalDateTime?>(null) }
    fun choose(date: LocalDate, value: Int) {
        val result = local.editJournalTime(date, value)
        if (result == null) skipped = date.atTime(value.clock()) else update(result)
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, Modifier.align(Alignment.CenterVertically).padding(end = 8.dp), style = face.titleMedium)
        TextButton({ context.pickDate(day) { choose(it, minute) } },
            Modifier.semantics { contentDescription = "$name date: $date" }) {
            Text(date, style = face.titleSmall)
        }
        TextButton({ context.pickTime(minute, use24) { choose(day, it) } },
            Modifier.semantics { contentDescription = "$name time: $clock" }) {
            Text(clock, style = face.titleSmall)
        }
    }
    if (local.repeatedTime) RepeatedTime(name, local, update)
    skipped?.let { requested ->
        val adjusted = requested.atZone(zone)
        val pattern = stamp(if (use24) "MMM d, yyyy 'at' HH:mm" else "MMM d, yyyy 'at' h:mm a")
        val message = "The clock in ${zone.id.replace('_', ' ')} skipped ${requested.format(pattern)}. " +
            "Use ${adjusted.format(pattern)} instead?"
        Confirm("This time was skipped", message, "Use adjusted time", { skipped = null }) {
            skipped = null
            update(adjusted.toInstant().toEpochMilli())
        }
    }
}

@Composable
private fun RepeatedTime(name: String, local: ZonedDateTime, update: (Long) -> Unit) {
    Hint("$name time occurs twice on this date.")
    val first = local.withEarlierOffsetAtOverlap()
    val second = local.withLaterOffsetAtOverlap()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (choice in listOf(first, second)) {
            val label = (if (choice == first) "First" else "Second") + choice.alarmOffset()
            val selected = local == choice
            FilterChip(selected, { update(choice.toInstant().toEpochMilli()) },
                label = { Text(label) }, modifier = Modifier.semantics { contentDescription = "$name: $label" },
                leadingIcon = if (selected) {
                    { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                } else null)
        }
    }
}
