package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seemantgeolabs.xpsleep.*
import com.seemantgeolabs.xpsleep.core.*
import java.time.LocalDate

@Composable
fun DetailScreen(vm: SleepModel, id: String) = LoadSession(vm, id) { session, version ->
    val night = session.night
    val library by vm.library.collectAsStateWithLifecycle()
    var delete by rememberSaveable { mutableStateOf<ByteArray?>(null) }
    var revealed by rememberSaveable(id) { mutableStateOf(false) }
    if (!revealed && library.prefs.screens.askForRating(night)) {
        RateFirst(vm, session) { revealed = true }
        return@LoadSession
    }
    Body {
        ReportHeading(session)
        if (night.source == Source.TIMER) TimerSummary(vm, session, version)
        if (session.events.any { it.type == EventType.CLOCK }) {
            Gap()
            Hint("Your phone clock changed. This report keeps the starting clock and time zone so the duration stays accurate.")
        }
        OverlapHint(night, library.history)
        if (!night.pendingTimer) MorningSummary(night, library.history)
        ReportNotes(vm, session) { revealed = true }
        ActivityTimeline(vm, session, version)
        night.wakeHistory?.let { WakeSummary(it) }
        Metrics(night, session.samples)
        night.quietHrv?.let { QuietHeartRate(night, it) }
        BatterySummary(session.events)
        SignalChart(session)
        TimelineExport(vm, session, version)
        if (session.events.isNotEmpty()) EventList(vm, session)
        Gap()
        ListRow(Icons.Rounded.Info, "How estimates work", "Scoring, movement and sound levels") { vm.go(Page.ABOUT) }
        TextButton({ delete = version }) { Text("Delete this entry", color = palette.error) }
    }
    if (delete.contentEquals(version)) Confirm("Delete this entry?", "The timeline, notes and any recordings will be removed permanently.",
        "Delete", { delete = null }, true) { delete = null; vm.delete(session) }
}

@Composable
private fun QuietHeartRate(n: Night, reading: QuietHrv) {
    val change = reading.changeMs
    val label = when {
        change > 0 -> "Up $change ms"
        change < 0 -> "Down ${-change} ms"
        else -> "No change"
    }
    Fold(Icons.Rounded.MonitorHeart, "Quiet HRV change", label) {
        val early = timeLabel(reading.firstAt, n.zoneId)
        val late = timeLabel(reading.lastAt, n.zoneId)
        StatLine("First window · $early", "${reading.firstMs} ms")
        StatLine("Last window · $late", "${reading.lastMs} ms")
        Hint("Each value averages five continuous minutes of RMSSD readings during quiet rest. The first window falls in the first half of the session and the last in the second half.")
        Gap(8)
        Hint("Sensor fit, movement and timing can affect HRV. A change alone can’t tell you how well you recovered.")
        Gap()
    }
}

@Composable
private fun ReportNotes(vm: SleepModel, session: Session, reveal: () -> Unit) {
    val night = session.night
    Section("How do you feel?")
    Ratings(night.morningRating) { rating ->
        reveal()
        vm.save(session.copy(night = night.rated(rating)), session, exit = false)
    }
    if (night.tags.isNotEmpty()) Text(night.tags.joinToString(" · "), color = palette.primary, style = face.titleSmall)
    if (night.note.isNotBlank()) { Gap(); Text(night.note) }
    if (night.dream.isNotBlank()) { Gap(); Text("Dream", style = face.titleSmall); Text(night.dream) }
    Gap()
    Secondary("Edit times, notes and tags", Icons.Rounded.Edit, Modifier.fillMaxWidth()) { vm.go(Page.EDIT, night.id) }
}

@Composable
private fun ActivityTimeline(vm: SleepModel, session: Session, version: ByteArray) {
    val n = session.night
    if (n.source == Source.SLEEP_AS_ANDROID) ImportedStages(session)
    if (session.samples.any { it.phase != Phase.UNKNOWN }) {
        Section("Activity timeline")
        PhaseStrip(session.samples, n.start, n.end)
        Gap()
        Hint("Activity estimates can’t confirm deep or REM sleep.")
        val corrected = session.samples.filter { it.estimatedPhase != null }.sumOf { it.seconds }
        if (corrected > 0) Hint("${secondsText(corrected)} adjusted by hand.", color = palette.primary)
    }
    if (n.source == Source.TRACKED && session.samples.isNotEmpty()) {
        RestDetails(session)
        TimelineTools(vm, session, version)
    }
}

@Composable
private fun ReportHeading(session: Session) {
    val night = session.night
    val pulseOnly = remember(session) { session.pulseOnlyRestSeconds() }
    val caption = when (night.source) {
        Source.MANUAL -> "Entered by hand"
        Source.TRACKED -> when {
            !night.hasSleepEstimate -> "Tracking session"
            night.nap -> "Estimated nap"
            else -> "Estimated sleep"
        }
        Source.SLEEP_AS_ANDROID -> "Imported from Sleep as Android"
        Source.TIMER -> if (night.pendingTimer) "Time in bed · timer only" else "Sleep time confirmed by you"
    }
    Text(night.date.format(stamp("EEEE, MMMM d")), style = face.titleLarge)
    Gap()
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val value = when {
                night.pendingTimer -> secondsText(night.totalSec)
                !night.hasSleepEstimate -> "Unmeasured"
                pulseOnly > 0 -> exactSecondsText(night.sleepSec)
                else -> secondsText(night.sleepSec)
            }
            Text(value, style = face.headlineLarge)
            Hint(caption)
        }
        SleepScore(night)
    }
    Gap()
    Text("${timeLabel(night.start, night.zoneId)} – ${timeLabel(night.end, night.zoneId)} · ${night.zone}",
        style = face.bodyMedium, color = palette.onSurfaceVariant)
    ReportDay(night)
    if (pulseOnly > 0) {
        Gap()
        Hint("XP-Sleep counted ${exactSecondsText(pulseOnly)} of sleep from pulse alone. This can include time awake. Use Edit timeline to correct it.",
            color = palette.tertiary)
    }
    if (night.unknownSec > 0 && !night.pendingTimer) {
        Gap()
        Banner("${secondsText(night.unknownSec)} had no usable activity signal. That time is excluded from the sleep estimate.", warn = true)
    }
}

@Composable
private fun TimerSummary(vm: SleepModel, session: Session, version: ByteArray) {
    val n = session.night
    val paused = remember(session) { session.pausedSeconds() }
    val reviewed = remember(version) { version.toList() }
    var draft by rememberReview<List<Byte>, Int?>(reviewed, null)
    Gap()
    if (paused > 0) StatLine("Paused", secondsText(paused))
    if (n.pendingTimer) Hint("No sensors were active. Confirm your sleep time to include this entry in trends.")
    Gap()
    Secondary(if (n.pendingTimer) "Confirm sleep time" else "Adjust sleep time", Icons.Rounded.Timer) {
        draft = if (n.pendingTimer) paused / 60 else n.awakeMinutes
    }
    val awake = draft ?: return
    AlertDialog(onDismissRequest = { draft = null }, title = { Text("How long were you awake?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Hint("Include the time it took to fall asleep, pauses and any time awake during the night.")
                StatLine("Time in bed", secondsText(n.totalSec))
                if (n.totalSec >= 60) AwakeMinutes(awake, n.totalSec / 60) { draft = it }
                StatLine("Sleep time", secondsText(n.totalSec - awake * 60), palette.primary)
                if (!n.pendingTimer) TextButton({
                    vm.save(session.withTimerEstimate(null), session, exit = false)
                    draft = null
                }) { Text("Remove sleep time") }
            }
        },
        confirmButton = { Button({
            vm.save(session.withTimerEstimate(awake), session, exit = false)
            draft = null
        }) { Text("Confirm") } },
        dismissButton = { TextButton({ draft = null }) { Text("Cancel") } })
}

@Composable
fun AwakeMinutes(awake: Int, maximum: Int, change: (Int) -> Unit) {
    SliderRow("Minutes awake", awake, 0..maximum, 1, minutesText(awake), ::minutesText, change)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        PaddedIcon(Icons.Rounded.Remove, "One minute less awake", awake > 0) { change(awake - 1) }
        PaddedIcon(Icons.Rounded.Add, "One minute more awake", awake < maximum) { change(awake + 1) }
    }
}

@Composable
private fun Metrics(n: Night, samples: List<Sample>) {
    Section("Night summary")
    StatLine("Time in bed", secondsText(n.totalSec))
    StatLine("Goal", minutesText(n.goalMin))
    n.efficiency?.let { StatLine("Efficiency", "$it%") }
    n.latencySec?.let { StatLine("Time to settle", secondsText(it)) }
    n.awakeCount?.let { StatLine("Awakenings", it.toString()) }
    n.snoreSec?.let { StatLine("Likely snoring", secondsText(it)) }
    n.noiseDb?.let { StatLine("Mean sound level", "$it dBFS") }
    n.avgBpm?.let { StatLine("Mean heart rate", "$it bpm") }
    n.avgOxygen?.let { StatLine("Mean oxygen", "$it%") }
    n.avgBreaths?.let { StatLine("Mean breath estimate", "$it / min") }
    (n.avgRmssd ?: samples.mapNotNull { it.rmssd }.mean())?.let { StatLine("Mean HRV · RMSSD", "$it ms") }
    (n.avgLux ?: samples.mapNotNull { it.lux }.mean())?.let { StatLine("Mean light", "$it lx") }
    ImportedMetrics(n)
}

@Composable
private fun ImportedMetrics(n: Night) {
    n.importedCycles?.let { StatLine("Imported cycles", it.toString()) }
    n.importedDeep?.let { StatLine("Imported deep sleep value", it.toString()) }
    n.importedNoise?.let { StatLine("Imported noise value", it.toString()) }
    n.importedSnore?.let { StatLine("Imported snoring value", it.toString()) }
    n.importedScheduledAt?.let {
        val day = it.local(n.zoneId).format(stamp("MMM d"))
        StatLine("Original alarm time", "$day · ${timeLabel(it, n.zoneId)}")
    }
    n.importedLengthAdjustment?.takeIf { it != 0.0 }?.let {
        if (n.importedAdjustmentApplied) {
            StatLine("Time deducted from sleep", minutesText(-it.toInt()))
            Hint("Sleep as Android includes settling, pauses and awake time in this adjustment.")
        } else {
            StatLine("Original LenAdjust value", it.toString())
            Hint("XP-Sleep kept this value for reference. It made no adjustment to sleep time.")
        }
    }
}

@Composable
fun TrendsScreen(vm: SleepModel, history: List<Night>) {
    val prefs = LocalPrefs.current
    val showAverages = LocalSearchTarget.current == "Moving averages"
    var days by rememberSaveable { mutableIntStateOf(if (showAverages) 90 else 7) }
    var endDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    val sleepDay = prefs.reports.sleepDay
    val today = sleepDay.dateAt(tick(MINUTE))
    val until = endDay?.let { LocalDate.ofEpochDay(it).coerceAtMost(today) } ?: today
    val index = remember(history, sleepDay) { JournalDays(history, sleepDay) }
    val data = remember(index, prefs.goalMin, prefs.reports, days, until, tag) {
        Trends(index, prefs.goalMin, days, until, prefs.reports, tag)
    }
    val previous = remember(data) { Trends(index, prefs.goalMin, days, data.start.minusDays(1), prefs.reports, tag) }
    AdaptiveBody(overview = {
        Choices(listOf(7, 14, 30, 90, 365), days, { if (it == 365) "Year" else "$it days" }) { days = it }
        DateRange(data, today, index.first?.isBefore(data.start) == true) { endDay = it.takeIf { day -> day < today }?.toEpochDay() }
        SleepDayCaption(sleepDay)
        TrendOverview(vm, data, index) { tag = it }
    }) {
        WeeklySummary(vm, index, data)
        ComparePeriods(data, previous)
        GoalLink(vm, prefs.personalGoal)
        MilestoneSummary(index, prefs.goalMin, today)
        if (data.logged.isEmpty()) {
            if (LocalSearchTarget.current in listOf("Tags and sleep", "Tag counts")) TagInsights(data)
            if (LocalSearchTarget.current == RATING_PATTERNS) RatingPatterns(data) { vm.go(Page.DETAIL, it) }
            return@AdaptiveBody
        }
        Section("Your patterns")
        StatLine("Goal reached", "${data.met} of ${data.logged.size} days")
        val longest = data.logged.longestRun(data.goal)
        if (longest > 1) StatLine("Longest goal streak", "$longest days")
        data.score?.let { StatLine("Average score", "$it / 100") }
        data.rating?.let { StatLine("Morning rating", "${it.ratingText()} / 5") }
        data.efficiency?.let { StatLine("Efficiency", "$it%") }
        data.pulse?.let { StatLine("Heart rate", "$it bpm") }
        data.snoreSec?.let { StatLine("Mean likely snoring", secondsText(it)) }
        SleepBalance(data)
        RatingPatterns(data) { vm.go(Page.DETAIL, it) }
        WeekPattern(data)
        Timing(data)
        SleepWindows(data) { vm.go(Page.DETAIL, it) }
        Consistency(data.rhythm)
        Section("What might help")
        Banner(advice(data), Icons.Rounded.Lightbulb)
        if (data.tag == null) TagInsights(data)
        Gap()
        ListRow(Icons.Rounded.Flag, "Change sleep goal", minutesText(prefs.goalMin)) { vm.go(Page.GOALS) }
    }
}

@Composable
private fun TrendOverview(vm: SleepModel, data: Trends, index: JournalDays, change: (String?) -> Unit) {
    data.tag?.let { tag ->
        InputChip(true, { change(null) }, label = { Text(tag) },
            trailingIcon = { Icon(Icons.Rounded.Close, "Clear tag filter") })
        Hint("Showing whole sleep days with this tag, including naps.")
    }
    if (data.overlapDates.isNotEmpty()) {
        Banner("Days skipped because entries overlap: ${data.overlapDates.size}.",
            warn = true, action = "Review overlaps") { vm.go(Page.OVERLAPS) }
        Gap()
    }
    if (data.logged.isEmpty()) {
        Section("No results for this period") { TagFilter(index.tags, data.tag, change) }
        if (LocalSearchTarget.current == "Moving averages") {
            Hint("Choose a period with readings on at least 4 of 7 days or 15 of 30 days to see a moving average.")
        }
        Hint(if (data.tag != null) "Try another tag, clear the filter or change the date range."
            else "Trends need at least one minute of tracking and readings for half the session. You can also add sleep by hand or import your history.")
        Gap()
        Secondary("Open journal", Icons.AutoMirrored.Rounded.MenuBook) { vm.home(Page.JOURNAL) }
        return
    }
    TrendChart(data, { TagFilter(index.tags, data.tag, change) }) { vm.go(Page.DETAIL, it) }
    Gap(8)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Stat("Daily average", minutesText(data.average ?: 0), Modifier.weight(1f))
        Stat("Sleep debt", minutesText(data.debt), Modifier.weight(1f), palette.tertiary)
    }
    Gap()
    Hint("Totals include naps. Debt adds shortfalls on recorded days. Missing days are excluded.")
    DiaryExport(vm, data)
}

@Composable
private fun DateRange(data: Trends, today: LocalDate, earlier: Boolean, change: (LocalDate) -> Unit) {
    val context = LocalContext.current
    val from = data.start.format(stamp(if (data.start.year == data.until.year) "MMM d" else "MMM d, yyyy"))
    val until = data.until.format(stamp("MMM d, yyyy"))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        PaddedIcon(Icons.Rounded.ChevronLeft, "Earlier", earlier) { change(data.start.minusDays(1)) }
        TextButton({ context.pickDate(data.until, change) }, Modifier.weight(1f),
            shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(6.dp)) {
            Text("$from – $until", textAlign = TextAlign.Center, style = face.titleSmall.copy(lineBreak = LineBreak.Heading))
        }
        PaddedIcon(Icons.Rounded.ChevronRight, "Later", data.until < today) { change(data.until.plusDays(data.days.toLong())) }
    }
    if (data.until < today) TextButton({ change(today) }) { Text("Back to today") }
}

@Composable
private fun Timing(data: Trends) {
    if (data.nights.isEmpty()) return
    Section("Sleep timing")
    data.bedtime?.let { StatLine("Typical bedtime", clockLabel(it)) }
    data.wake?.let { StatLine("Typical wake time", clockLabel(it)) }
    data.midpoint?.let { StatLine("Midpoint of rest", clockLabel(it)) }
    data.variationMin?.let { StatLine("Bedtime variation", minutesText(it)) }
    data.jetLag?.let { StatLine("Social jet lag", minutesText(it)) }
    if (data.bedtime == null || data.wake == null || data.midpoint == null) {
        Hint("Some times vary too much to show an average. Check individual nights in Sleep windows.")
        Gap(8)
    }
    Hint("The longest night per day sets the timing. Social jet lag compares midpoints on workdays and free days.")
}

private fun advice(t: Trends): String {
    val deficit = t.goal - (t.average ?: 0)
    return when {
        t.logged.size < 3 -> "Log a few more nights to see whether bedtime or sleep duration varies."
        (t.variationMin ?: 0) > 60 -> "Your bedtimes varied by over an hour. Try a regular wind-down reminder for the next week."
        deficit > 20 -> "Your recorded days averaged ${minutesText(deficit)} below your goal. Try starting your evening routine 15 minutes earlier."
        (t.jetLag ?: 0) > 60 -> "Your free days and workdays differ by over an hour. A steadier wake time may help."
        else -> "You reached your goal on ${t.met} recorded days. Tag your routines to see which ones coincide with better mornings."
    }
}
