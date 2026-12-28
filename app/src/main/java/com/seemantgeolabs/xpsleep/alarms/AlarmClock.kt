package com.seemantgeolabs.xpsleep.alarms

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.seemantgeolabs.xpsleep.XpSleep
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A single system alarm points to the earliest deadline. On receipt the next one
 * is armed before audio starts. Only alarm data lives in device-protected storage,
 * so a reboot before first unlock cannot expose the sleep journal.
 */
class AlarmClock internal constructor(
    private val context: Context,
    private val setWake: (AlarmManager.AlarmClockInfo, PendingIntent) -> Unit =
        context.getSystemService(AlarmManager::class.java)::setAlarmClock,
) {
    companion object {
        fun get(context: Context): AlarmClock = (context.applicationContext as XpSleep).alarmClock
        const val FIRE = "xp.wake"
        const val RESTORE = "xp.restore"
        internal const val RETRY = "xp.retry_occurrence"
        internal const val EARLY = "xp.early_occurrence"
        const val GUARD = "xp.guard"
        const val REMIND = "xp.remind"
        const val AUTO = "xp.auto"
        const val WINDOW = "xp.window"
        const val ROUTINE = "xp.routine"
        const val CONFIRM = "xp.confirm"
        const val CHECK_READY = "xp.check_ready"
    }
    private val prefs = context.createDeviceProtectedStorageContext().getSharedPreferences("alarms", Context.MODE_PRIVATE)
    private val system = context.getSystemService(AlarmManager::class.java)
    private val early = EarlyWake()
    private val mutable = MutableStateFlow(
        prefs.getString("schedule", null)?.let { json.decodeFromString<ClockState>(it) } ?: ClockState(),
    )
    val state = mutable.asStateFlow()
    val book get() = state.value
    val exact get() = Build.VERSION.SDK_INT < 31 || system.canScheduleExactAlarms()

    private fun intent(action: String, due: Due? = null, at: Long? = due?.at, retry: String? = null): PendingIntent {
        val i = Intent(context, AlarmReceiver::class.java).setAction(action)
        if (due != null) i.putExtra("id", due.alarm.id)
        if (at != null) i.putExtra("at", at)
        // Android compares categories, but ignores extras when matching pending intents.
        if (retry != null) i.addCategory(retry).putExtra(RETRY, retry)
        if (action == CONFIRM && due != null) i.addCategory("${due.alarm.id}:${due.at}")
        return PendingIntent.getBroadcast(context, action.hashCode(), i, PI_FLAGS)
    }

    private fun persist(state: ClockState) = prefs.edit().putString("schedule", json.encodeToString(state)).commit()

    private val commit = AlarmCommit(::persist) { planned, at ->
        val operation = intent(FIRE, planned)
        if (planned == null) system.cancel(operation)
        else {
            if (!exact) {
                system.cancel(operation)
                throw SecurityException("Allow exact alarms.")
            }
            val time = maxOf(at + 300, planned.at)
            val info = AlarmManager.AlarmClockInfo(time, context.openApp("alarms"))
            setWake(info, operation)
        }
    }

    private fun arm(
        next: ClockState, at: Long = now(), mode: Replan = Replan.UPDATE, prior: ClockState = book, reversible: Boolean = false,
    ) {
        val current = context.timebase()
        val plan = prior.replan(next.alarms, at, current.changeSince(prior.timebase), mode)
        val target = next.copy(alarms = plan.alarms, planned = plan.next, deadlines = plan.deadlines, timebase = current)
        val outcome = commit.change(prior, target, at, reversible)
        mutable.value = outcome.state
        early.scheduleChanged(book.planned)
        val previous = prior.ringing.firstOrNull()
        if (previous != null && previous != book.ringing.firstOrNull()) {
            clearRetry(previous)
            auxiliary(ScheduleProblem.RECOVERY) { system.cancel(intent(GUARD, retry = previous.occurrence)) }
        }
        auxiliary(ScheduleProblem.RECOVERY) { guardPlayback(book.ringing, current) }
        alarmReminders()
        refreshChecks()
        notifyProblem()
        HomeWidget.refresh(context)
        outcome.rejected?.let { throw ScheduleRejected(it) }
    }

    /** A failed secondary notification or reminder must never interrupt a wake-up. */
    private inline fun auxiliary(issue: ScheduleProblem, action: () -> Unit) {
        try { action() } catch (_: RuntimeException) {
            if (book.problem == null) mutable.value = book.copy(problem = issue)
        }
    }

    private fun notifyProblem() {
        runCatching {
            val issue = book.problem
            if (issue == null) context.notifications().cancel(SCHEDULE_ID)
            else context.post(SCHEDULE_ID, context.notice(INFO, "Check your alarms", issue.message)
                .setContentIntent(context.openApp("alarms")).setAutoCancel(true).build())
        }
    }

    /** AlarmManager can wake a new process if playback dies with another attempt still due. */
    private fun guardPlayback(rings: List<Ring>, current: Timebase) {
        val head = rings.firstOrNull() ?: return
        val guard = intent(GUARD, retry = head.occurrence)
        if (!exact || rings.size == 1 && !head.due.alarm.hasBackup) {
            system.cancel(guard)
            return
        }
        val deadline = head.startElapsed(current) + head.due.alarm.ringDuration + 2000
        system.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, guard)
    }

    /** The exact wake-up deadline is already armed, even if Android blocks the earlier prompt. */
    @Synchronized internal fun refreshChecks() {
        val checks = PendingChecks(book.alarms, now())
        auxiliary(ScheduleProblem.REMINDERS) { timed(CHECK_READY, checks.nextPrompt) }
        auxiliary(ScheduleProblem.REMINDERS) { showChecks(checks) }
    }

    private fun showChecks(checks: PendingChecks) {
        val next = checks.first
        if (next == null) {
            context.notifications().cancel(CHECK_ID)
            return
        }
        if (!context.unlocked()) return
        val message = if (checks.count == 1) "Confirm to cancel the follow-up alarm."
            else "${checks.count} wake-up checks pending. Confirm to cancel the next one."
        val deadline = requireNotNull(next.fixed)
        val action = intent(CONFIRM, Due(next, deadline))
        context.post(CHECK_ID, context.notice(CHECK_CHANNEL, "Are you up?", message)
            .setWhen(deadline).setUsesChronometer(true).setChronometerCountDown(true)
            .setContentIntent(context.openApp("alarms")).addAction(0, "I’m up", action).build())
    }

    private fun checkCurrent(id: String, expected: Alarm?) {
        if (expected == null) return
        require(expected.id == id && expected in book.alarms) {
            "This alarm changed. Reopen it to see the current schedule."
        }
    }

    @Synchronized fun schedule(alarm: Alarm, expected: Alarm? = null) {
        checkCurrent(alarm.id, expected)
        val at = now()
        require(!alarm.enabled || exact) { "Allow alarms and reminders first." }
        val updated = book.alarms.withAlarm(alarm, book.planned?.at, at)
        arm(book.copy(alarms = updated), at, reversible = alarm.enabled || exact)
    }

    /** The journal owns the outer lock. Keep edits out until its short commit has completed. */
    @Synchronized internal fun startCountdown(alarm: Alarm, commitJournal: () -> Unit) {
        require(alarm.kind == AlarmKind.GOAL || alarm.kind == AlarmKind.NAP)
        require(alarm.enabled && requireNotNull(alarm.fixed) > now()) { "The alarm time has passed. Try again." }
        val previous = book
        schedule(alarm)
        withRollback(previous) {
            require(alarm in book.alarms) { "Check the alarm time and try again." }
            commitJournal()
        }
    }

    @Synchronized fun remove(id: String, expected: Alarm? = null) {
        checkCurrent(id, expected)
        arm(book.copy(alarms = book.alarms.filterNot { it.id == id || it.parent == id }), reversible = exact)
    }

    /** A detected rest period can shorten a nap only while its original timer is still pending. */
    @Synchronized fun advanceNap(expected: Alarm, deadline: Long): Boolean {
        if (expected.kind != AlarmKind.NAP || expected !in book.alarms || !exact) return false
        val time = now()
        if (deadline <= time || deadline >= requireNotNull(expected.fixed)) return false
        if (context.timebase().changeSince(book.timebase) != 0L) return false
        val adjusted = book.alarms.map { if (it == expected) expected.copy(fixed = deadline) else it }
        return try {
            arm(book.copy(alarms = adjusted), time, reversible = true)
            true
        } catch (_: ScheduleRejected) {
            false
        }
    }

    /** A wake check belongs to the dismissed alarm and must outlive its tracking session. */
    @Synchronized fun finishNap(id: String, discard: Boolean) {
        val kept = book.alarms.filterNot {
            it.kind == AlarmKind.NAP && it.id == id || discard && it.kind == AlarmKind.SNOOZE && it.parent == id
        }
        if (kept.size != book.alarms.size) arm(book.copy(alarms = kept))
    }

    @Synchronized fun checkReplacement(expected: List<Alarm>) {
        require(book.alarms == expected) { "Your alarms changed during import. Review them before trying again." }
        require(book.planned?.let { it.at > now() + 2000 } != false) { "An alarm is due. Try again after it rings." }
    }

    /** Copying records and audio runs before this short critical section, so alarms can still ring. */
    @Synchronized fun restore(
        alarms: List<Alarm>?, settings: Preferences?, expectedAlarms: List<Alarm> = book.alarms, commitJournal: () -> Unit,
    ) {
        require(book.ringing.isEmpty()) { "Dismiss the current alarm first." }
        val previous = book
        val configured = settings?.let { previous.withBedtime(it) } ?: previous
        val target = if (alarms == null) configured else {
            checkReplacement(expectedAlarms)
            require(alarms.size <= 300 && alarms.all { it.checked().kind == AlarmKind.REGULAR })
            require(alarms.map { it.id }.toSet().size == alarms.size)
            require(exact || alarms.none { it.enabled }) { "Allow alarms and reminders before restoring alarms." }
            configured.copy(alarms = alarms)
        }
        if (target == previous) return commitJournal()
        withRollback(previous) {
            arm(target, mode = if (alarms == null) Replan.UPDATE else Replan.RESET, reversible = true)
            reminders()
            book.problem?.let { throw ScheduleRejected(it) }
            commitJournal()
        }
    }

    private inline fun withRollback(previous: ClockState, action: () -> Unit) {
        try {
            action()
        } catch (failure: Throwable) {
            runCatching {
                if (book != previous) {
                    arm(previous, prior = previous)
                    reminders()
                }
            }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    @Synchronized fun confirm(id: String, deadline: Long) {
        if (context.timebase().changeSince(book.timebase) != 0L) return reschedule(clockChanged = true)
        val at = now()
        val check = book.alarms.firstOrNull {
            it.id == id && it.fixed == deadline && it.canConfirm(at)
        } ?: return
        arm(book.copy(alarms = book.alarms - check))
    }

    @Synchronized fun reschedule(clockChanged: Boolean = false, foreground: Boolean = false) {
        val time = now()
        arm(recovered(), time, if (clockChanged) Replan.CLOCK_CHANGE else Replan.UPDATE)
        val head = book.ringing.firstOrNull()
        if (head != null && AlarmService.active.value == null) {
            if (foreground) startRinging() else requestRestore(head.occurrence)
        }
        reminders()
    }

    private fun recovered(): ClockState {
        if (AlarmService.active.value != null || book.ringing.isEmpty()) return book
        val current = context.timebase()
        val fresh = book.ringing.resumeRings(SystemClock.elapsedRealtime(), current, exact)
        return book.copy(ringing = fresh.ringing, alarms = book.alarms + listOfNotNull(fresh.timer))
    }

    @Synchronized fun recoverPlayback() {
        val fresh = recovered()
        if (fresh != book) arm(fresh)
    }

    private fun ClockState.withBedtime(prefs: Preferences) =
        copy(bedtime = prefs.bedtime, remindMin = prefs.remindMin, autoTrack = prefs.autoTrack,
            schedule = prefs.schedule, use24h = prefs.use24h, privacyScreen = prefs.privacyScreen,
            bedtimeInputs = prefs.bedtimeInputs())

    @Synchronized fun setBedtime(prefs: Preferences) {
        val next = book.withBedtime(prefs)
        if (book == next) return
        arm(next)
        reminders()
    }

    private fun timed(action: String, at: Long?, due: Due? = null) {
        val receiver = intent(action, due, at)
        when {
            at == null -> system.cancel(receiver)
            exact -> system.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, receiver)
            else -> system.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, receiver)
        }
    }

    @Synchronized fun alarmReminders() = auxiliary(ScheduleProblem.REMINDERS) {
        val at = now()
        for (action in listOf(WINDOW, ROUTINE)) {
            val first = book.nextAlarmReminder(at, action == WINDOW)
            timed(action, first?.at, first)
        }
    }

    @Synchronized fun reminders() {
        val at = now()
        val s = book
        val reminder = if (s.bedtimePrompt) s.schedule.next(at, s.bedtime, s.remindMin) else null
        val automatic = if (s.autoTrack) s.schedule.next(at, s.bedtime) else null
        auxiliary(ScheduleProblem.REMINDERS) { timed(REMIND, reminder) }
        auxiliary(ScheduleProblem.REMINDERS) { timed(AUTO, automatic) }
        notifyProblem()
    }

    @Synchronized fun fire(id: String, deadline: Long, smart: Boolean): Boolean {
        val due = book.planned ?: return false
        val at = now()
        if (due.alarm.id != id || due.at != deadline) return false
        val base = context.timebase()
        if (base.changeSince(book.timebase) != 0L || due.alarm.next(deadline - 1) != deadline) {
            arm(book, at, Replan.CLOCK_CHANGE)
            return false
        }
        if (smart) return early.request(book, at, base) { launchPlayback(EARLY, it) }
        if (due.at !in at - DELIVERY_GRACE..at + 2000) { arm(book); return false }
        deliver(Ring(due, at, clock = base))
        startRinging()
        return true
    }

    /** Only the active tracker can propose an early alarm. A pause ends that sensor interval. */
    @Synchronized internal fun cancelEarly() = early.cancel()

    /** Leave the original exact alarm untouched until Android has accepted the service. */
    @Synchronized internal fun acceptEarly(occurrence: String, promote: (Ring) -> Boolean): Ring? {
        val ring = early.take(occurrence, book, now(), context.timebase()) ?: return null
        if (!promote(ring)) return null
        deliver(ring)
        return ring
    }

    private fun deliver(ring: Ring) {
        val concurrent = book.alarms.arrivals(ring.due, ring.started, ring.smart, deadlines = book.deadlines)
        val deadlines = concurrent.associate { it.alarm.id to it.at }
        val state = recovered()
        val after = state.alarms.mapNotNull { if (it.id in deadlines) it.consumed(deadlines.getValue(it.id)) else it }
        val rings = concurrent.map { if (it == ring.due) ring else Ring(it, ring.started, clock = ring.clock) }
        arm(state.copy(alarms = after, ringing = state.ringing.enqueue(rings)), ring.started, Replan.RESET)
    }

    @Synchronized fun test(alarm: Alarm) {
        require(book.ringing.isEmpty()) { "An alarm is already ringing." }
        val time = now()
        val sample = alarm.copy(id = newId(), kind = AlarmKind.TEST, fixed = time, snoozes = 0, checkMin = 0).checked()
        arm(book.copy(ringing = listOf(Ring(Due(sample, time), time, clock = context.timebase()))))
        startRinging()
    }

    private fun requestRestore(retry: String) = auxiliary(ScheduleProblem.RECOVERY) {
        if (exact) {
            val info = AlarmManager.AlarmClockInfo(now() + 2000, context.openApp("alarms"))
            setWake(info, intent(RESTORE, retry = retry))
        }
    }

    private fun clearRetry(ring: Ring) {
        auxiliary(ScheduleProblem.RECOVERY) { system.cancel(intent(RESTORE, retry = ring.occurrence)) }
        auxiliary(ScheduleProblem.RECOVERY) { context.notifications().cancel(BLOCKED_ID) }
    }

    /** A tap can start playback before Android delivers the pending retry. */
    @Synchronized internal fun playbackStarted(ring: Ring) {
        if (book.ringing.firstOrNull() == ring) clearRetry(ring)
    }

    private fun startRinging(retry: String? = null) {
        if (!launchPlayback(RETRY, retry)) playbackBlocked(book.ringing.first(), retry)
    }

    private fun launchPlayback(key: String, occurrence: String?): Boolean {
        val request = Intent(context, AlarmService::class.java).putExtra(key, occurrence)
        return try { context.startForegroundService(request) != null } catch (_: RuntimeException) { false }
    }

    /** An accepted alarm gets one exact-alarm retry if Android blocks playback. */
    @Synchronized internal fun playbackBlocked(ring: Ring, retry: String?) {
        if (book.ringing.firstOrNull() != ring || AlarmService.active.value == ring) return
        if (retry != ring.occurrence) requestRestore(ring.occurrence)
        auxiliary(ScheduleProblem.RECOVERY) { context.alarmBlocked(ring) }
    }

    @Synchronized fun resumeRinging(retry: String? = null) {
        if (retry != null && retry != book.ringing.firstOrNull()?.occurrence) return
        recoverPlayback()
        if (book.ringing.isNotEmpty() && AlarmService.active.value == null) startRinging(retry)
    }

    @Synchronized internal fun timeout(ring: Ring): RingTimeout {
        if (book.ringing.firstOrNull() != ring) return RingTimeout.STALE
        val at = now()
        val backup = ring.due.alarm.backup(at)
        val base = context.timebase()
        val remaining = book.ringing.nextRing(at, base)
        if (backup == null) {
            arm(book.copy(ringing = remaining))
            return RingTimeout.MISSED
        }
        if (requireNotNull(backup.fixed) > at && exact) {
            arm(book.copy(alarms = book.alarms + backup, ringing = remaining))
        } else {
            arm(book.copy(ringing = remaining + Ring(Due(backup, at), at, clock = base)))
        }
        return RingTimeout.ESCALATED
    }

    @Synchronized fun resolve(occurrence: String, deadline: Long, snooze: Boolean, minutes: Int? = null): AlarmResponse? {
        val current = book.ringing.firstOrNull() ?: return null
        if (current.occurrence != occurrence || current.due.at != deadline) return null
        val at = now()
        val base = context.timebase()
        val due = current.deadlineAt(base)
        val next = due.alarm.followUp(at, snooze, due.at, minutes)
        if (snooze && (next == null || !exact)) return null
        val updated = book.copy(alarms = book.alarms + listOfNotNull(next), ringing = book.ringing.nextRing(at, base))
        try {
            arm(updated, reversible = snooze)
        } catch (_: ScheduleRejected) {
            mutable.value = book.copy(snoozeFailed = true)
            return null
        }
        return AlarmResponse(current, next)
    }
}

internal enum class RingTimeout { STALE, MISSED, ESCALATED }

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.channels()
        val clock = AlarmClock.get(context)
        when (intent.action) {
            AlarmClock.FIRE -> clock.fire(intent.getStringExtra("id").orEmpty(), intent.getLongExtra("at", 0), smart = false)
            AlarmClock.RESTORE, AlarmClock.GUARD ->
                intent.getStringExtra(AlarmClock.RETRY)?.let { clock.resumeRinging(it) }
            AlarmClock.CONFIRM -> clock.confirm(intent.getStringExtra("id").orEmpty(), intent.getLongExtra("at", 0))
            AlarmClock.CHECK_READY -> clock.refreshChecks()
            AlarmClock.WINDOW, AlarmClock.ROUTINE -> early(context, clock, intent)
            AlarmClock.REMIND, AlarmClock.AUTO -> bedtime(context, clock, intent)
            else -> clock.reschedule(intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED)
        }
    }

    private fun bedtime(context: Context, clock: AlarmClock, intent: Intent) {
        clock.reminders()
        val live = TrackingService.live.value
        if (!context.unlocked() || live.running != null || live.waiting != null || live.starting) return
        val automatic = intent.action == AlarmClock.AUTO
        if (!clock.book.acceptsBedtime(intent.getLongExtra("at", 0), now(), automatic)) return
        if (automatic && runCatching { TrackingService.start(context, auto = true) }.isSuccess) return
        bedtimeNotification(context)
    }

    private fun early(context: Context, clock: AlarmClock, intent: Intent) {
        val id = intent.getStringExtra("id")
        val at = intent.getLongExtra("at", 0)
        val window = intent.action == AlarmClock.WINDOW
        clock.alarmReminders()
        if (!context.unlocked() || TrackingService.live.value.running != null) return
        val book = clock.book
        val alarm = book.alarmForReminder(id, at, now(), window) ?: return
        if (window && runCatching { TrackingService.start(context, auto = true, smart = true) }.isSuccess) return
        val name = if (book.privacyScreen || alarm.title.isBlank()) "Your alarm" else alarm.label
        val message = if (window) "Open the app to track your smart wake-up window."
        else "$name is coming up. Get ready for bed."
        bedtimeNotification(context, message)
    }
}

fun bedtimeNotification(context: Context, text: String = "Open XP-Sleep to start tracking.") {
    context.post(BED_ID, context.notice(BED, "Time to wind down", text)
        .setAutoCancel(true).setContentIntent(context.openApp()).build())
}
