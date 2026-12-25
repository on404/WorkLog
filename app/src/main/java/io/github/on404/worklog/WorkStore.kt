package io.github.on404.worklog

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import androidx.core.util.AtomicFile
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

/** A check-in older than this without a check-out is treated as "missing check-out", not "at work". */
const val ACTIVE_WINDOW_MS = 24L * 60 * 60 * 1000

/**
 * One work entry. Normally it has both times, but either one may be missing
 * (check-in only / check-out only). At least one of them is always set.
 */
data class WorkSession(
    val id: Long,
    val checkIn: Long?,
    val checkOut: Long?,
    /** Optional note, e.g. "client visit" (shown in the app and in Excel/CSV, never in the PDF). */
    val note: String? = null,
    /** Which job this time belongs to (0 = the main job). */
    val job: Int = 0
) {
    /** The moment that places this entry on a day: check-in, or check-out if there is no check-in. */
    val time: Long get() = checkIn ?: checkOut ?: 0L
    val isComplete: Boolean get() = checkIn != null && checkOut != null
    val hasOnlyCheckIn: Boolean get() = checkIn != null && checkOut == null
    val hasOnlyCheckOut: Boolean get() = checkIn == null && checkOut != null

    /** Worked time: full span if complete, running time if checked in, else 0. */
    fun duration(now: Long = System.currentTimeMillis()): Long = when {
        checkIn != null && checkOut != null -> checkOut - checkIn
        checkIn != null -> now - checkIn
        else -> 0L
    }

    /** True while the user is at work: check-in only, started within the last 24 hours. */
    fun isActive(now: Long = System.currentTimeMillis()): Boolean =
        checkIn != null && checkOut == null && now - checkIn in 0 until ACTIVE_WINDOW_MS
}

data class MonthSummary(val workDays: Int, val totalMillis: Long, val incomplete: Int)

/** Work days = distinct dates with a complete entry. Total = sum of complete entries. */
fun List<WorkSession>.summarize(): MonthSummary {
    val done = filter { it.isComplete }
    return MonthSummary(
        workDays = done.map { it.time.toLocalDate() }.distinct().size,
        totalMillis = done.sumOf { it.duration() },
        incomplete = count { !it.isComplete }
    )
}

fun List<WorkSession>.activeSession(now: Long = System.currentTimeMillis()): WorkSession? =
    filter { it.isActive(now) }.maxByOrNull { it.time }

// ---- time helpers ----
fun Long.toLocalDateTime(): LocalDateTime =
    Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDateTime()

fun Long.toLocalDate(): LocalDate = toLocalDateTime().toLocalDate()

fun LocalDateTime.toEpochMillis(): Long =
    atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** How durations are written: "8h 05m" in English, "8 ש׳ 05 ד׳" in Hebrew. */
object Durations {
    @Volatile var hebrew = false
    fun useLocale(locale: Locale) { hebrew = AppLanguage.isHebrew(locale) }
}

/** e.g. "8h 05m" */
fun formatDuration(millis: Long): String {
    val minutes = millis.coerceAtLeast(0) / 60_000
    return if (Durations.hebrew) String.format(Locale.US, "%d ש׳ %02d ד׳", minutes / 60, minutes % 60)
    else String.format(Locale.US, "%dh %02dm", minutes / 60, minutes % 60)
}

/** Like [formatDuration] but rounds up: for time still left to work. */
fun formatDurationUp(millis: Long): String = formatDuration((millis.coerceAtLeast(0) + 59_999) / 60_000 * 60_000)

/** e.g. "03:12:45" */
fun formatStopwatch(millis: Long): String {
    val s = millis.coerceAtLeast(0) / 1000
    return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
}

/** e.g. "8.25" */
fun formatDecimalHours(millis: Long): String =
    String.format(Locale.US, "%.2f", millis.coerceAtLeast(0) / 3_600_000.0)

/**
 * Stores all entries in one small binary file (see [SessionCodec]), written safely
 * (a crash mid-write never leaves half a file). Entries are read once and kept in memory:
 * the many screens, widgets and notifications that ask for them don't re-read the file.
 * Older versions kept JSON in SharedPreferences; that is moved over automatically on first use.
 */
class WorkStore(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("work_log", Context.MODE_PRIVATE)
    private val file = File(app.filesDir, FILE_NAME)
    private val atomic = AtomicFile(file)

    fun all(): List<WorkSession> = synchronized(LOCK) {
        val stamp = fileStamp()
        cache?.let { if (cacheStamp == stamp) return it }
        val list = load()
        cache = list
        cacheStamp = fileStamp()
        list
    }

    private fun fileStamp() = if (file.exists()) "${file.lastModified()}:${file.length()}" else "none"

    private fun load(): List<WorkSession> {
        if (!file.exists()) return migrateFromPrefs()
        val bytes = try {
            atomic.readFully()
        } catch (e: Exception) {
            return emptyList()
        }
        return try {
            SessionCodec.decode(bytes).sortedBy { it.time }
        } catch (e: SessionCodec.Corrupt) {
            // Never silently lose data: keep a copy of the unreadable file before it can be overwritten.
            val copy = File(app.filesDir, CORRUPT_NAME)
            if (!copy.exists()) copy.writeBytes(bytes)
            emptyList()
        }
    }

    /** One-time move from the old storage (JSON text inside SharedPreferences). */
    private fun migrateFromPrefs(): List<WorkSession> {
        val raw = prefs.getString(KEY_SESSIONS, null) ?: return emptyList()
        val list = try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val s = WorkSession(
                    id = o.getLong("id"),
                    checkIn = if (o.has("in")) o.getLong("in") else null,
                    checkOut = if (o.has("out")) o.getLong("out") else null
                )
                if (s.checkIn == null && s.checkOut == null) null else s
            }.sortedBy { it.time }
        } catch (e: Exception) {
            // Unreadable: keep it where it is (and a copy), don't move anything.
            if (!prefs.contains(KEY_CORRUPT_BACKUP)) prefs.edit { putString(KEY_CORRUPT_BACKUP, raw) }
            return emptyList()
        }
        write(list)
        prefs.edit(commit = true) { remove(KEY_SESSIONS) }      // only after the file is safely written
        return list
    }

    private fun write(list: List<WorkSession>) {
        val sorted = list.sortedBy { it.time }
        val out = atomic.startWrite()
        try {
            out.write(SessionCodec.encode(sorted))
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
        writes++
        cache = sorted
        cacheStamp = fileStamp()
    }

    private fun saveAll(list: List<WorkSession>) = synchronized(LOCK) { write(list) }

    /** Size of the entries file in bytes (shown nowhere; used by tests and to check the savings). */
    fun fileSize(): Long = if (file.exists()) file.length() else 0L

    private fun nextId(list: List<WorkSession>) = (list.maxOfOrNull { it.id } ?: 0L) + 1

    // Every change reads and writes inside the same lock: a check-in from the watch
    // (another thread) can't get lost between the two.
    private fun insert(checkIn: Long?, checkOut: Long?): WorkSession = synchronized(LOCK) {
        val list = all()
        val s = WorkSession(nextId(list), checkIn, checkOut)
        write(list + s)
        s
    }

    fun activeSession(): WorkSession? = all().activeSession()

    /** Changes whenever any entry changes (to skip redrawing widgets when nothing changed). */
    fun dataStamp(): String = synchronized(LOCK) { "$writes:${fileStamp()}" }

    /** Main button: check in now. */
    fun checkIn(now: Long = System.currentTimeMillis()): WorkSession = insert(now, null)

    /** Main button: close the current session. */
    fun checkOut(now: Long = System.currentTimeMillis()): WorkSession? {
        val open = activeSession() ?: return null
        val closed = open.copy(checkOut = now)
        update(closed)
        return closed
    }

    fun addFull(checkIn: Long, checkOut: Long): WorkSession = insert(checkIn, checkOut)

    /**
     * Adds a check-in only. If the same day already has a check-out-only entry later
     * than this time, the two are joined into one complete entry.
     * Returns true when it was joined.
     */
    fun addCheckInOnly(time: Long): Boolean {
        val day = time.toLocalDate()
        val partner = all()
            .filter { it.hasOnlyCheckOut && it.checkOut!!.toLocalDate() == day && it.checkOut > time }
            .minByOrNull { it.checkOut!! }
        return if (partner != null) {
            update(partner.copy(checkIn = time)); true
        } else {
            insert(time, null); false
        }
    }

    /**
     * Adds a check-out only. If there is a check-in-only entry up to 24 hours before
     * this time, the check-out is added to it. Returns true when it was joined.
     */
    fun addCheckOutOnly(time: Long): Boolean {
        val partner = all()
            .filter { it.hasOnlyCheckIn && time - it.checkIn!! in 1 until ACTIVE_WINDOW_MS }
            .maxByOrNull { it.checkIn!! }
        return if (partner != null) {
            update(partner.copy(checkOut = time)); true
        } else {
            insert(null, time); false
        }
    }

    /** Replaces every entry (restore from a backup). Ids are given again in order. */
    fun replaceAll(list: List<WorkSession>) =
        saveAll(list.sortedBy { it.time }.mapIndexed { i, s -> s.copy(id = i + 1L) })

    /** Adds entries that are not already there (same check-in and check-out). Returns how many were added. */
    fun merge(list: List<WorkSession>): Int = synchronized(LOCK) {
        val current = all()
        val known = current.map { it.checkIn to it.checkOut }.toHashSet()
        var id = nextId(current)
        val added = list.filter { known.add(it.checkIn to it.checkOut) }.map { it.copy(id = id++) }
        if (added.isNotEmpty()) write(current + added)
        added.size
    }

    /** Saves an entry: new (id 0) gets the next id; an existing id is replaced. */
    fun put(s: WorkSession): WorkSession = synchronized(LOCK) {
        val list = all()
        val saved = if (s.id == 0L) s.copy(id = nextId(list)) else s
        write(list.filterNot { it.id == saved.id } + saved)
        saved
    }

    /**
     * Undo of a delete: puts the entry back. The number of a deleted last entry is given to the next
     * new one, so if a newer entry has it by now, this one gets a new number and nothing is replaced.
     */
    fun putBack(s: WorkSession): WorkSession = synchronized(LOCK) {
        val list = all()
        val saved = if (list.any { it.id == s.id }) s.copy(id = nextId(list)) else s
        write(list + saved)
        saved
    }

    /** Check in now, for a job. */
    fun checkIn(now: Long, job: Int): WorkSession = put(WorkSession(0, now, null, job = job))

    fun update(session: WorkSession) = synchronized(LOCK) {
        write(all().map { if (it.id == session.id) session else it })
    }

    fun delete(id: Long) = synchronized(LOCK) { write(all().filterNot { it.id == id }) }

    /** Entries belong to the month of their check-in (or check-out, if no check-in). */
    fun sessionsIn(month: YearMonth): List<WorkSession> =
        all().filter { YearMonth.from(it.time.toLocalDate()) == month }

    fun isReportExported(month: YearMonth) = prefs.getBoolean("exported_$month", false)

    /** Remembers the last few months only (the banner asks about last month). */
    fun markReportExported(month: YearMonth) = prefs.edit {
        val oldest = YearMonth.now().minusMonths(3)
        prefs.all.keys.filter { it.startsWith("exported_") }
            .filter { k -> runCatching { YearMonth.parse(k.removePrefix("exported_")) < oldest }.getOrDefault(true) }
            .forEach { remove(it) }
        putBoolean("exported_$month", true)
    }

    companion object {
        private const val KEY_SESSIONS = "sessions"
        private const val KEY_CORRUPT_BACKUP = "sessions_corrupt_backup"
        const val FILE_NAME = "entries.wlog"
        const val CORRUPT_NAME = "entries_unreadable.wlog"
        private val LOCK = Any()
        @Volatile private var cache: List<WorkSession>? = null
        @Volatile private var cacheStamp = ""
        @Volatile private var writes = 0

        /** Tests that change the file directly make the next read go to the file. */
        fun forgetCache() = synchronized(LOCK) { cache = null; cacheStamp = "" }
    }
}
