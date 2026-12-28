package com.seemantgeolabs.xpsleep.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDoneException
import android.database.sqlite.SQLiteOpenHelper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.database.sqlite.transaction
import com.seemantgeolabs.xpsleep.XpSleep
import com.seemantgeolabs.xpsleep.alarms.AlarmClock
import com.seemantgeolabs.xpsleep.alarms.ScheduledStart
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.platform.timebase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class Library(
    val ready: Boolean = false,
    val prefs: Preferences = Preferences(),
    val history: List<Night> = emptyList(),
    val active: Running? = null,
    /** A change to a marker or a timeline need not change the summary. */
    val revision: Long = 0,
) {
    fun changedSince(review: Library, settings: Boolean) =
        revision != review.revision || settings && prefs != review.prefs

    /** A permission result must still refer to the same setup or interrupted session. */
    internal fun startVersion(): ByteArray =
        fingerprint(if (active == null) json.encodeToString(prefs) else json.encodeToString(active))
}

data class Checkpoint(val run: Running, val samples: List<Sample>, val events: List<Event>) {
    val lastTime: Long get() = maxOf(
        run.start, samples.lastOrNull()?.let { it.at + it.seconds * 1000 } ?: 0, events.maxOfOrNull { it.at } ?: 0,
    )
}

private fun fingerprint(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

/** The version lets Android retain a draft without putting the original timeline into saved state. */
internal class LoadedEntry(text: String) {
    val session = json.decodeFromString<Session>(text).withRestEvidence()
    val version: ByteArray = fingerprint(text)
}

/** All disk methods run on an IO dispatcher. Alarms live separately for Direct Boot. */
class SleepStore internal constructor(private val context: Context) : SQLiteOpenHelper(context, "sleep.db", null, 1) {
    companion object {
        fun get(context: Context): SleepStore = (context.applicationContext as XpSleep).journal
    }
    private val mutable = MutableStateFlow(Library())
    val state = mutable.asStateFlow()
    private val clips get() = File(context.filesDir, "clips").apply { mkdirs() }
    fun clip(id: String): File {
        require(id.isId())
        return File(clips, "$id.wav")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE state (k TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL("CREATE TABLE nights (id TEXT PRIMARY KEY, start INTEGER NOT NULL UNIQUE, summary TEXT NOT NULL, detail BLOB NOT NULL)")
        db.execSQL("CREATE TABLE live (seq INTEGER PRIMARY KEY, type TEXT NOT NULL, body TEXT NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = error("Unknown database version $old")

    private fun value(key: String): String? =
        readableDatabase.rawQuery("SELECT value FROM state WHERE k=?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun put(key: String, body: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO state(k,value) VALUES(?,?)", arrayOf(key, body))
    }

    /** Quick Settings can open in a cold process. Leave the journal and clips on disk. */
    @Synchronized internal fun trackingState(): Library {
        if (mutable.value.ready) return mutable.value
        val prefs = value("prefs")?.let { json.decodeFromString<Preferences>(it) } ?: Preferences()
        val active = value("active")?.let { json.decodeFromString<Running>(it) }
        return Library(prefs = prefs, active = active)
    }

    /** Always take the journal lock first, as in begin() and restore(). */
    @Synchronized internal fun syncBedtime() {
        AlarmClock.get(context).setBedtime(trackingState().prefs)
    }

    @Synchronized fun open(): Library {
        if (!mutable.value.ready) {
            val state = trackingState()
            mutable.value = state.copy(ready = true, history = initialHistory())
            context.cacheDir.listFiles()?.filter { it.isDirectory && it.name.startsWith("import-") }
                ?.forEach { it.deleteRecursively() }
            prune(state.prefs.clipDays, orphans = true)
        }
        return mutable.value
    }

    private fun history(): List<Night> = readableDatabase.rawQuery(
        "SELECT summary FROM nights ORDER BY start DESC", null,
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(json.decodeFromString<Night>(cursor.getString(0)))
        }.sortedByDescending { it.end }
    }

    /** Repair only the summary index once. Leave the original timeline and recordings untouched. */
    private fun initialHistory(): List<Night> {
        val entries = history()
        if (value("restEvidence") != null) return entries
        return writableDatabase.transaction {
            val updated = entries.map { night ->
                if (!night.needsEvidenceCheck) return@map night
                if (requireNotNull(session(night.id)).night.awakeCount != null) return@map night
                val verified = night.copy(awakeCount = null)
                execSQL("UPDATE nights SET summary=? WHERE id=?", arrayOf(json.encodeToString(verified), night.id))
                verified
            }
            put("restEvidence", "1")
            updated
        }
    }

    private fun refresh() {
        val list = history()
        mutable.update { it.copy(history = list, revision = it.revision + 1) }
    }

    @Synchronized fun configure(edit: (Preferences) -> Preferences): Preferences {
        val previous = open().prefs
        val updated = edit(previous).checked()
        if (updated == previous) return previous
        put("prefs", json.encodeToString(updated))
        mutable.update { it.copy(prefs = updated) }
        if (updated.clipDays < previous.clipDays) prune(updated.clipDays)
        return updated
    }

    fun session(id: String): Session? = text(id)?.let { json.decodeFromString<Session>(it).withRestEvidence() }

    internal fun entry(id: String): LoadedEntry? = text(id)?.let(::LoadedEntry)

    /** A large backup record can exceed a phone's CursorWindow even after compression. */
    @Synchronized private fun text(id: String): String? {
        val file = readableDatabase.compileStatement("SELECT detail FROM nights WHERE id=?").use { query ->
            query.bindString(1, id)
            try { query.simpleQueryForBlobFileDescriptor() } catch (_: SQLiteDoneException) { return null }
        }
        return ParcelFileDescriptor.AutoCloseInputStream(checkNotNull(file)).use { input ->
            GZIPInputStream(input).bufferedReader().use { it.readText() }
        }
    }

    private fun insert(record: Session, replace: Boolean) {
        val night = record.checked().withRestEvidence().night
        val packed = ByteArrayOutputStream()
        GZIPOutputStream(packed).use { it.write(record.encodedRecord()) }
        val values = ContentValues().apply {
            put("id", night.id); put("start", night.start)
            put("summary", json.encodeToString(night)); put("detail", packed.toByteArray())
        }
        if (!replace || writableDatabase.update("nights", values, "id=?", arrayOf(night.id)) == 0)
            writableDatabase.insertOrThrow("nights", null, values)
    }

    /** Reserve the live session's unique keys until its checkpoint becomes a journal entry. */
    private fun checkAvailable(night: Night) {
        val library = open()
        val active = library.active
        require(active == null || active.start != night.start && active.id != night.id) {
            "Your current session uses this start time. Finish tracking before editing it."
        }
        require(library.history.none { it.start == night.start && it.id != night.id }) {
            "A night already starts at this time."
        }
    }

    /** Compare the whole loaded record, including markers and clips that can expire while editing. */
    @Synchronized fun save(record: Session, expected: Session? = null) {
        checkAvailable(record.night)
        val previous = session(record.night.id)
        require(previous == expected) { "This entry changed. Reopen it before saving." }
        insert(record, replace = previous != null)
        val keep = record.events.mapNotNull { it.clip }.toSet()
        previous?.events?.mapNotNull { it.clip }?.filterNot { it in keep }?.forEach { clip(it).delete() }
        refresh()
    }

    @Synchronized fun delete(id: String, expected: Session? = null) {
        val previous = session(id) ?: return
        require(expected == null || expected == previous) { "This entry changed. Reopen it before deleting." }
        writableDatabase.delete("nights", "id=?", arrayOf(id))
        previous.events.mapNotNull { it.clip }.forEach { clip(it).delete() }
        refresh()
    }

    @Synchronized fun split(original: Session, index: Int): Night {
        val (first, last) = Timeline.split(original, index)
        checkAvailable(last.night)
        writableDatabase.transaction {
            require(session(original.night.id) == original) { "The entry changed. Reopen it and try again." }
            insert(first, true)
            insert(last, false)
        }
        refresh()
        return last.night
    }

    @Synchronized fun merge(first: Session, last: Session): Night {
        val joined = Timeline.merge(first, last)
        writableDatabase.transaction {
            require(session(first.night.id) == first && session(last.night.id) == last) {
                "The entries changed. Reopen them and try again."
            }
            insert(joined, true)
            check(delete("nights", "id=?", arrayOf(last.night.id)) == 1)
        }
        refresh()
        return joined.night
    }

    /** Publish summaries and favorites together, only after every matching record has been saved. */
    @Synchronized internal fun changeTag(reviewed: Library, change: TagChange) {
        val data = open()
        require(data.active == null && reviewed.active == null) { "Finish tracking before changing tags." }
        val favorites = data.prefs.favoriteTags
        require(reviewed.ready && reviewed.revision == data.revision && favorites == reviewed.prefs.favoriteTags) {
            "Your journal or favorites changed. Review the tag again."
        }
        val prefs = data.prefs.copy(favoriteTags = change.applyTo(favorites)).checked()
        val changed = data.history.mapNotNull { night ->
            val tags = change.applyTo(night.tags)
            if (tags == night.tags) null else night.id to night.copy(tags = tags)
        }.toMap()
        require(changed.isNotEmpty() || prefs != data.prefs) { "That tag is no longer in use." }
        writableDatabase.transaction {
            for ((id, updated) in changed) {
                val original = requireNotNull(session(id))
                insert(original.copy(night = updated), true)
            }
            if (prefs != data.prefs) put("prefs", json.encodeToString(prefs))
        }
        val history = data.history.map { changed[it.id] ?: it }
        mutable.value = data.copy(prefs = prefs, history = history, revision = data.revision + 1)
    }

    /** Bulk deletion is valid only for the journal shown when the owner opened the prompt. */
    @Synchronized fun clearHistory(reviewed: Library, audioOnly: Boolean) {
        val current = open()
        require(current.active == null && reviewed.active == null) { "Finish tracking first." }
        require(reviewed.ready && current.revision == reviewed.revision) {
            "Your journal changed. Review the entries before deleting."
        }
        if (audioOnly) {
            pruneClips(0, orphans = true)
            return
        }
        writableDatabase.delete("nights", null, null)
        clips.deleteRecursively()
        refresh()
    }

    @Synchronized fun prune(days: Int, orphans: Boolean = false) {
        require(days in 1..365)
        pruneClips(days, orphans)
    }

    private fun pruneClips(days: Int, orphans: Boolean) {
        val cutoff = now() - days * DAY
        val keep = mutableSetOf<String>()
        val expired = mutableListOf<String>()
        writableDatabase.transaction {
            for (n in mutable.value.history.filter { it.clipCount > 0 }) {
                if (n.end < cutoff || days == 0 || orphans) {
                    val record = session(n.id) ?: continue
                    val ids = record.events.mapNotNull { it.clip }
                    val starred = record.events.filter { it.starred }.mapNotNull { it.clip }.toSet()
                    val remove = ids.filterTo(mutableSetOf()) {
                        val f = clip(it)
                        days == 0 || !f.isFile || (it !in starred && n.end < cutoff && f.lastModified() < cutoff)
                    }
                    if (remove.isNotEmpty()) {
                        insert(record.removeClips(remove), true)
                        expired += remove
                    }
                    keep += ids.filterNot { it in remove }
                }
            }
        }
        if (orphans) {
            keep += checkpoint()?.events.orEmpty().mapNotNull { it.clip }
            clips.listFiles()?.filterNot { it.nameWithoutExtension in keep }?.forEach { it.delete() }
        }
        expired.forEach { clip(it).delete() }
        if (expired.isNotEmpty()) refresh()
    }

    @Synchronized internal fun begin(
        run: Running, alarm: Alarm? = null, expected: Preferences? = null, nap: NapSettings? = null,
        scheduled: ScheduledStart? = null,
    ) {
        val library = open()
        validateStart(library, run, expected, alarm)
        require(scheduled == null || run.auto && alarm == null && nap == null)
        val settings = if (nap == null) library.prefs else library.prefs.copy(napDefaults = nap.checked())
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("live", null, null)
            put("active", json.encodeToString(run))
            if (settings != library.prefs) put("prefs", json.encodeToString(settings))
            when {
                scheduled != null -> AlarmClock.get(context).startScheduled(scheduled, settings) { db.commitJournal() }
                alarm != null -> AlarmClock.get(context).startCountdown(alarm) { db.commitJournal() }
                else -> db.commitJournal()
            }
        } finally {
            if (db.inTransaction()) db.endTransaction()
        }
        mutable.value = library.copy(active = run, prefs = settings)
    }

    private fun validateStart(library: Library, run: Running, expected: Preferences?, alarm: Alarm?) {
        require(library.active == null) { "A session is already active." }
        require(expected == null || expected == library.prefs) { "Tracking settings changed. Review your setup and try again." }
        require(run.start in 0..LAST_START && run.id.isId())
        run.tags.checkTags()
        require(library.history.none { it.start == run.start || it.id == run.id }) {
            "A journal entry already uses this start time. Try again."
        }
        if (alarm != null) {
            val id = if (alarm.kind == AlarmKind.NAP) run.napAlarmId else run.goalAlarmId
            require(alarm.id == id)
        }
    }

    private fun SQLiteDatabase.commitJournal() {
        setTransactionSuccessful()
        endTransaction()
    }

    @Synchronized fun append(run: Running, sample: Sample? = null, events: List<Event> = emptyList()) {
        val active = requireNotNull(open().active)
        require(active.id == run.id && active.start == run.start)
        writableDatabase.transaction {
            if (run != mutable.value.active) put("active", json.encodeToString(run))
            if (sample != null) execSQL("INSERT INTO live(type,body) VALUES('s',?)", arrayOf(json.encodeToString(sample)))
            for (e in events) execSQL("INSERT INTO live(type,body) VALUES('e',?)", arrayOf(json.encodeToString(e)))
        }
        mutable.update { it.copy(active = run) }
    }

    @Synchronized fun checkpoint(): Checkpoint? {
        val run = mutable.value.active ?: return null
        val samples = mutableListOf<Sample>()
        val events = mutableListOf<Event>()
        readableDatabase.rawQuery("SELECT type, body FROM live ORDER BY seq", null).use {
            while (it.moveToNext()) {
                if (it.getString(0) == "s") samples += json.decodeFromString<Sample>(it.getString(1))
                else events += json.decodeFromString<Event>(it.getString(1))
            }
        }
        return Checkpoint(run, samples, events)
    }

    @Synchronized internal fun recover(expected: Running, choice: Recovery): Session? {
        val saved = checkpoint()
        require(saved != null && saved.run == expected) { "The session changed. Check the current session and try again." }
        val elapsed = SystemClock.elapsedRealtime()
        val at = context.timebase().resume(expected.clock, elapsed, saved.lastTime).at(elapsed)
        val result = saved.recover(at, choice)
        end(expected.id, result)
        return result
    }

    @Synchronized fun end(id: String, result: Session?) {
        val active = requireNotNull(open().active)
        require(active.id == id)
        require(result == null || result.night.id == id && result.night.start == active.start)
        val oldClips = checkpoint()?.events.orEmpty().mapNotNull { it.clip }.toSet()
        writableDatabase.transaction {
            if (result != null) insert(result, false)
            delete("live", null, null)
            delete("state", "k='active'", null)
        }
        val keep = result?.events.orEmpty().mapNotNull { it.clip }.toSet()
        (oldClips - keep).forEach { clip(it).delete() }
        mutable.value = mutable.value.copy(history = history(), active = null, revision = mutable.value.revision + 1)
    }

    @Synchronized fun backup(out: OutputStream, alarms: List<Alarm>, audio: Boolean) {
        val snapshot = open()
        require(snapshot.active == null) { "Finish tracking before backing up." }
        val info = BackupInfo(
            records = snapshot.history.size, preferences = snapshot.prefs,
            alarms = alarms.filter { it.kind == AlarmKind.REGULAR }, audio = audio,
        )
        Archive.write(out, info, snapshot.history.asSequence().map { requireNotNull(session(it.id)) }, ::clip)
    }

    /** Merge by ID or start time. New clip names make the file rollback independent of existing data. */
    @Synchronized fun applyBatch(
        batch: ImportBatch, options: RestoreOptions, expectedAlarms: List<Alarm> = AlarmClock.get(context).book.alarms,
        reviewed: Library = open(),
    ): Int {
        val current = open()
        require(current.active == null) { "Finish tracking before importing." }
        require(!current.changedSince(reviewed, options.preferences)) { "Your data changed. Review the import again." }
        val clock = AlarmClock.get(context)
        require(clock.book.ringing.isEmpty()) { "Dismiss the current alarm first." }
        if (options.alarms) clock.checkReplacement(expectedAlarms)
        val plan = RestorePlan(current.history, batch)
        val pending = plan.pending(options)
        val replaced = if (options.replaceMatches) plan.matches.map { it.id }.toSet() else emptySet()
        val files = RestoreFiles(batch, options.audio, ::clip)
        val prefs = if (options.preferences) options.restoredPreferences(requireNotNull(batch.info).preferences).checked() else null
        val alarms = if (options.alarms) options.restoredAlarms(requireNotNull(batch.info).alarms) else null
        val db = writableDatabase
        var changed = false
        db.beginTransaction()
        try {
            for (n in pending) {
                val previous = if (n.id in replaced) requireNotNull(session(n.id)) else null
                val restored = files.prepare(n, previous) ?: continue
                insert(restored, previous != null)
                changed = true
            }
            if (prefs != null) put("prefs", json.encodeToString(prefs))
            // Recheck delivery and permissions after copying. Roll back journal writes if scheduling fails.
            clock.restore(alarms, prefs, expectedAlarms) { db.commitJournal() }
        } catch (e: Throwable) {
            try {
                if (db.inTransaction()) db.endTransaction()
            } finally { files.rollback() }
            throw e
        }
        files.commit()
        val updated = current.copy(prefs = prefs ?: current.prefs)
        mutable.value = if (changed) updated.copy(history = history(), revision = current.revision + 1) else updated
        return pending.size
    }
}
