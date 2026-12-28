package com.seemantgeolabs.xpsleep

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.SleepStore
import com.seemantgeolabs.xpsleep.platform.*
import com.seemantgeolabs.xpsleep.tracking.TrackingService
import com.seemantgeolabs.xpsleep.ui.countdown
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.Serializable
import java.io.IOException

@Serializable
enum class Page(val title: String) {
    SLEEP("Tonight"), ALARMS("Alarms"), SOUNDS("Wind down"), JOURNAL("Journal"), TRENDS("Trends"),
    SETTINGS("Settings"), SENSORS("Tracking setup"), GOALS("Sleep schedule"), DATA("Your data"),
    HEALTH("Alarm check"), ALARM_EDIT("Alarm"), DETAIL("Sleep report"), EDIT("Sleep entry"),
    BREATH("Breathe"), TRAVEL("Travel plan"), ABOUT("About XP-Sleep"),
    ALARM_DEFAULTS("Alarm defaults"), COPY_ALARM("Copy alarm"),
    PERSONAL_GOAL("Sleep challenge"), OVERLAPS("Overlapping entries"), SEARCH("Search"), RECORDINGS("Recordings"),
    TAGS("Manage tags"),
}

@Serializable
data class Route(
    val page: Page, val id: String? = null, val target: String? = null, val alarmRequest: AlarmRequest? = null,
) {
    val key get() = "${page.name}:${id.orEmpty()}:${target.orEmpty()}" + if (alarmRequest != null) ":request" else ""
}
class StartRequest(
    val nap: NapSettings?, val tags: List<String>, val goal: GoalAlarm?, val prefs: Preferences, val version: ByteArray,
)
private class TimelineRequest(val id: String, val version: ByteArray, val format: TimelineCsv)

class SleepModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    val context: Context get() = getApplication<Application>()
    val store = SleepStore.get(app)
    val clock = AlarmClock.get(app)
    val library = store.state
    private var stack by mutableStateOf(
        saved.get<String>("pages")?.let { json.decodeFromString<List<Route>>(it) } ?: listOf(Route(Page.SLEEP))
    )
    val nestedKeys get() = stack.drop(1).map { it.key }
    val route get() = stack.last()
    val nested get() = stack.size > 1
    var query by mutableStateOf("")
        private set
    private val feedback = Channel<String>(Channel.BUFFERED)
    val messages = feedback.receiveAsFlow()
    private val serial = Dispatchers.IO.limitedParallelism(1)
    var operation by mutableStateOf<String?>(null)
        private set
    var loadError by mutableStateOf(false)
        private set
    var review by mutableStateOf<ImportReview?>(null)
        private set
    var importError by mutableStateOf("")
        private set
    private var protectedFile by mutableStateOf<Uri?>(null)
    val needsPassphrase get() = protectedFile != null
    var unlockError by mutableStateOf("")
        private set
    private var exportPassword: CharArray? = null
    private var timelineRequest: TimelineRequest? = null
    var pendingDiary: SleepDiary? = null
    var needsRefresh by mutableIntStateOf(0)
        private set
    var startRequest by mutableStateOf<StartRequest?>(null)
        private set
    internal var requestingPermissions = false
    internal var shortcutStart by mutableStateOf<TrackingShortcut?>(null)
    internal var timerReview by mutableStateOf<TimerReview?>(null)
    var openBedside by mutableStateOf(false)
    var userAction by mutableStateOf<(() -> Unit)?>(null)
    private var startTime = 0L
    private var openingLauncher = false
    private val editingAlarm get() = stack.any { it.page in setOf(Page.ALARM_EDIT, Page.ALARM_DEFAULTS, Page.COPY_ALARM) }
    internal val audioDraft = AudioDraft()

    init {
        audioDraft.editing(editingAlarm)
        load()
    }

    fun load() {
        loadError = false
        viewModelScope.launch {
            runCatching {
                withContext(serial) {
                    context.channels()
                    val data = store.open()
                    clock.setBedtime(data.prefs)
                    clock.reschedule(foreground = true)
                }
            }.onSuccess { initialScreen(); cleanAudio() }.onFailure { loadError = true }
        }
    }

    fun refresh() { needsRefresh++ }
    fun show(text: String) { feedback.trySend(text) }
    /** A draft may need its file while a permission panel or the alarm test is on top. */
    private fun cleanAudio() {
        if (!AudioDraft.inUse) work(job = { context.releaseUnusedAudio() })
    }

    private fun navigate(pages: List<Route>) {
        val hadEditor = editingAlarm
        openingLauncher = false
        shortcutStart = null
        timerReview = null
        if (pages.last() != route) {
            timelineRequest = null
            userAction = null
        }
        if (pages.none { it.page == Page.SEARCH }) query = ""
        stack = pages
        audioDraft.editing(editingAlarm)
        saved["pages"] = json.encodeToString(pages)
        if (hadEditor) cleanAudio()
    }
    fun home(page: Page = Page.SLEEP) = navigate(listOf(Route(page)))
    fun go(page: Page, id: String? = null, target: String? = null) {
        val destination = Route(page, id, target)
        if (destination != route) navigate(stack + destination)
    }
    fun search(text: String) { query = text.limitedTo(128) }
    internal fun openTopic(topic: Topic) {
        if (topic.target == null && topic.page in listOf(Page.ALARMS, Page.SOUNDS, Page.JOURNAL, Page.TRENDS)) home(topic.page)
        else go(topic.page, target = topic.target)
    }
    fun back() { if (nested) navigate(stack.dropLast(1)) }
    fun open(intent: Intent) {
        if (intent.component?.className == CLOCK_ALIAS) {
            openClock(intent)
            return
        }
        if (intent.component?.className == SleepWidget.START_ALIAS) {
            home()
            if (intent.hasExtra("timerOnly")) {
                shortcutStart = if (intent.getBooleanExtra("timerOnly", false)) TrackingShortcut.TIMER else TrackingShortcut.TRACK
            }
            return
        }
        if (intent.action == Intent.ACTION_MAIN && !intent.hasExtra("page") && !saved.contains("pages")) {
            openingLauncher = true
            initialScreen()
            return
        }
        when (intent.getStringExtra("page")) {
            "sleep" -> home()
            "alarms" -> home(Page.ALARMS)
            "journal" -> home(Page.JOURNAL)
            "trends" -> home(Page.TRENDS)
            "add_alarm" -> { home(Page.ALARMS); go(Page.ALARM_EDIT) }
            "nap" -> { home(); timerReview = TimerReview.NAP }
            "goal_alarm" -> { home(); timerReview = TimerReview.GOAL }
            "bedtime" -> { home(); go(Page.GOALS) }
            "sounds" -> home(Page.SOUNDS)
            "detail" -> intent.getStringExtra("id")?.takeIf { it.isId() }?.let { report(it) }
        }
    }

    private fun openClock(intent: Intent) {
        if (nested || operation != null) {
            show("Finish this screen, then ask for the alarm again.")
            return
        }
        home(Page.ALARMS)
        if (intent.action == android.provider.AlarmClock.ACTION_SHOW_ALARMS) return
        val request = intent.alarmRequest()
        if (request == null) show("Couldn’t read the alarm request. Set the time in Alarms.")
        else navigate(stack + Route(Page.ALARM_EDIT, alarmRequest = request))
    }

    private fun initialScreen() {
        val data = library.value
        if (!openingLauncher || !data.ready) return
        home(when (data.prefs.screens.firstPage(data.active != null || TrackingService.live.value.waiting != null)) {
            StartScreen.SLEEP -> Page.SLEEP
            StartScreen.ALARMS -> Page.ALARMS
            StartScreen.SOUNDS -> Page.SOUNDS
            StartScreen.JOURNAL -> Page.JOURNAL
            StartScreen.TRENDS -> Page.TRENDS
        })
    }

    fun afterTracking(id: String) {
        if (route.page != Page.SLEEP || timerReview != null || shortcutStart != null || startRequest != null) return
        val data = library.value
        if (data.active != null || data.history.none { it.id == id }) return
        when (data.prefs.screens.morning) {
            MorningScreen.REPORT -> report(id)
            MorningScreen.JOURNAL -> home(Page.JOURNAL)
            MorningScreen.TRENDS -> home(Page.TRENDS)
            MorningScreen.SLEEP -> Unit
        }
    }
    fun report(id: String) {
        home(Page.JOURNAL)
        go(Page.DETAIL, id)
        context.notifications().cancel(RESULT_ID)
    }

    fun work(title: String? = null, job: () -> Unit, failed: (String) -> Unit = ::show, done: () -> Unit = {}) {
        if (title != null && operation != null) return
        if (title != null) operation = title
        viewModelScope.launch {
            try {
                withContext(serial) { job() }
                done()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed(explain(e)) }
            finally { if (title != null) operation = null }
        }
    }

    private fun explain(e: Exception) = when (e) {
        is SecurityException -> "Access denied. Check app permissions and try again."
        is IOException -> "Couldn’t read or write the file. Check the file and free space."
        is kotlinx.serialization.SerializationException -> "This data is incomplete or uses an unsupported format."
        is IllegalArgumentException -> e.message?.takeIf { it.length < 155 && !it.contains("requirement", true) }
            ?: "Invalid data. Check the file format, dates and values."
        else -> "Couldn’t complete the operation. Check available storage and try again."
    }

    fun settings(change: (Preferences) -> Preferences) = work(job = {
        val wasTimer = library.value.prefs.timerOnly
        val prefs = store.configure(change)
        clock.setBedtime(prefs)
        if (wasTimer != prefs.timerOnly) HomeWidget.refresh(context)
    })

    internal fun requestStart(
        nap: NapSettings? = null, tags: List<String> = emptyList(), goal: GoalAlarm? = null, resume: Running? = null,
        shortcut: TrackingShortcut? = null,
    ) {
        val data = library.value
        if (!data.ready || data.active != resume) { show("Review the current session before starting."); return }
        if (shortcut != null && (!shortcut.starts || shortcut != trackingShortcut(data, TrackingService.live.value) ||
                context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)) return
        if ((nap != null || goal != null) && !clock.exact) { go(Page.HEALTH); return }
        val time = android.os.SystemClock.elapsedRealtime()
        if (time - startTime < 1500 || startRequest != null || requestingPermissions || TrackingService.live.value.starting) return
        startTime = time
        startRequest = StartRequest(nap, tags, goal, resume?.prefs ?: data.prefs, data.startVersion())
    }

    fun begin(request: StartRequest) {
        if (request !== startRequest) return
        startRequest = null
        val data = library.value
        if (!request.version.contentEquals(data.startVersion())) {
            show("The session or tracking setup changed. Review it before starting.")
            return
        }
        runCatching {
            openBedside = data.active == null && data.prefs.bedside.autoOpen
            TrackingService.start(context, request.nap, tags = request.tags, goal = request.goal, review = request.version)
            home()
        }.onFailure { show("Open XP-Sleep and check permissions to start tracking.") }
    }

    fun recover(expected: Running, discard: Boolean) {
        var saved: String? = null
        work("Recovering session", {
            val current = TrackingService.live.value
            require(current.running == null && !current.starting) { "Tracking is already running." }
            val cp = requireNotNull(store.checkpoint())
            require(cp.run == expected) { "The session changed. Check the current session and try again." }
            val result = if (discard) null else {
                val elapsed = android.os.SystemClock.elapsedRealtime()
                val last = cp.lastTime
                val at = context.timebase().resume(cp.run.clock, elapsed, last).at(elapsed)
                Analysis.finish(cp.run, cp.run.recoveryStop(at, last), cp.samples, cp.events)
            }
            store.end(cp.run.id, result)
            cp.run.napAlarmId?.let { clock.finishNap(it, discard) }
            saved = result?.night?.id
        }) { HomeWidget.refresh(context); saved?.let(::report) }
    }

    fun save(session: Session, original: Session?, exit: Boolean = true) {
        val editor = route
        work("Saving", { store.save(session, original) }) {
            if (exit && route == editor) {
                back()
                if (route.page != Page.DETAIL) go(Page.DETAIL, session.night.id)
            }
        }
    }

    fun delete(entry: Session) = work("Deleting", { store.delete(entry.night.id, entry) }) {
        if (route.page == Page.DETAIL && route.id == entry.night.id) back()
        show("Entry deleted")
    }

    fun split(session: Session, index: Int) = work("Splitting recording", { store.split(session, index) })

    fun changeClip(clip: Recording, remove: Boolean) = work(if (remove) "Deleting clip" else "Saving clip", {
        val current = requireNotNull(store.session(clip.night.id)) { "This sleep entry is no longer available." }
        store.save(clip.update(current, remove), current)
    })

    fun merge(first: Session, second: Session) {
        val original = route
        work("Joining recordings", { store.merge(first, second) }) {
            if (route == original) report(first.night.id)
            show("Recordings joined")
        }
    }

    fun protectExport(password: CharArray) {
        exportPassword?.fill('\u0000')
        exportPassword = password
    }

    internal fun prepareTimeline(id: String, version: ByteArray, format: TimelineCsv) {
        timelineRequest = TimelineRequest(id, version.copyOf(), format)
    }

    internal fun exportTimeline(uri: Uri?) {
        val request = timelineRequest
        timelineRequest = null
        if (uri == null) return
        if (request == null || route.page != Page.DETAIL || route.id != request.id) {
            show("Open the report and choose the timeline options again.")
            return
        }
        work("Writing timeline", {
            val entry = store.entry(request.id)
            require(entry != null && entry.version.contentEquals(request.version)) {
                "This entry changed. Check the report before exporting."
            }
            val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
            output.use { request.format.write(entry.session, it) }
        }) { show("Timeline saved") }
    }

    fun exportDiary(uri: Uri?) {
        val diary = pendingDiary
        pendingDiary = null
        if (uri == null) return
        if (diary == null) {
            show("Select your dates again and save a new PDF.")
            return
        }
        work("Writing PDF", {
            val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
            output.use { diary.writePdf(it) }
        }) { show("Sleep diary saved") }
    }

    fun exportProtected(uri: Uri?, audio: Boolean) {
        val password = exportPassword
        exportPassword = null
        when {
            uri == null || operation != null -> password?.fill('\u0000')
            password == null -> show("Enter your passphrase again and save a new backup.")
            else -> export(uri, csv = false, audio = audio, password = password)
        }
    }

    fun export(uri: Uri, csv: Boolean, audio: Boolean, password: CharArray? = null) {
        work("Writing ${if (csv) "CSV" else "backup"}", {
            try {
                val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                out.use {
                    when {
                        password != null -> ProtectedBackup.write(it, password) { stream -> store.backup(stream, clock.book.alarms, audio) }
                        csv -> SleepCsv.write(store.open().history, it)
                        else -> store.backup(it, clock.book.alarms, audio)
                    }
                }
            } finally { password?.fill('\u0000') }
        }) { show(if (csv) "CSV exported" else "Backup saved") }
    }

    fun prepare(uri: Uri) {
        var ready: ImportReview? = null
        work("Checking file", {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
            input.buffered().use {
                if (!ProtectedBackup.matches(it)) ready = ImportReview(Archive.prepare(it, context.cacheDir), library.value)
            }
        }) {
            if (ready == null) protectedFile = uri else review = ready
        }
    }

    fun unlock(password: CharArray) {
        val uri = protectedFile
        if (uri == null || operation != null) {
            password.fill('\u0000')
            return
        }
        var ready: ImportReview? = null
        unlockError = ""
        work("Opening backup", {
            try {
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
                input.use { ready = ImportReview(ProtectedBackup.prepare(it, context.cacheDir, password), library.value) }
            } finally { password.fill('\u0000') }
        }, failed = { unlockError = it }) {
            protectedFile = null
            review = ready
        }
    }

    fun cancelImport() {
        protectedFile = null
        unlockError = ""
        importError = ""
        val old = review?.batch
        review = null
        if (old != null) work(job = { old.close() })
    }

    fun refreshReview() {
        val file = review?.batch ?: return
        importError = ""
        review = ImportReview(file, library.value)
    }

    fun applyImport() {
        val current = review ?: return
        val pending = current.batch
        val options = current.options
        val expected = current.reviewedAlarms
        importError = ""
        var added = 0
        work("Importing", {
            require(!options.alarms || expected != null) { "Review your current alarm schedule before replacing it." }
            require(!options.alarms || clock.exact || pending.info?.alarms.orEmpty().none { it.enabled }) {
                "Allow alarms and reminders before restoring alarms."
            }
            added = store.applyBatch(pending, options, expected ?: clock.book.alarms, current.original)
            if (options.preferences) HomeWidget.refresh(context)
        }, failed = { importError = it }) {
            cancelImport()
            if (options.preferences || options.alarms) cleanAudio()
            show("$added imported · ${pending.nights.size - added + pending.repeated} duplicates skipped")
        }
    }

    fun editAlarm(alarm: Alarm, expected: Alarm? = null) {
        val editor = route
        work("Saving alarm", { clock.schedule(alarm, expected) }) {
            if (route == editor && editor.page in listOf(Page.ALARM_EDIT, Page.COPY_ALARM)) back()
            val at = clock.book.deadlines[alarm.id]
            if (at != null) show(Due(alarm, at).countdown(now()))
        }
    }

    fun saveDefaults(alarm: Alarm, expected: Alarm) = work("Saving defaults", {
        store.configure {
            require(it.alarmDefaults == expected) { "Alarm defaults changed. Reopen them and try again." }
            it.copy(alarmDefaults = alarm.checked())
        }
    }) {
        if (route.page == Page.ALARM_DEFAULTS) back()
        show("New alarms will use these settings.")
    }

    fun deleteAlarm(alarm: Alarm) = work(job = { clock.remove(alarm.id, alarm) }) {
        if (route.page == Page.ALARM_EDIT && route.id == alarm.id) back()
        else cleanAudio()
        show("Alarm removed")
    }

    fun test(alarm: Alarm) {
        runCatching { clock.test(alarm) }.onFailure { show("Couldn’t start the alarm test.") }
    }

    override fun onCleared() {
        audioDraft.editing(false)
        exportPassword?.fill('\u0000')
        val batch = review?.batch
        val release = editingAlarm && !AudioDraft.inUse
        if (release || batch != null) kotlin.concurrent.thread {
            batch?.close()
            if (release) context.releaseUnusedAudio()
        }
        super.onCleared()
    }
}
