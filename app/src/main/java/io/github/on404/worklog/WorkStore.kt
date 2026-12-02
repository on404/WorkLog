package io.github.on404.worklog

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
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
data class WorkSession(val id: Long, val checkIn: Long?, val checkOut: Long?) {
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

/** Stores all entries as a small JSON list in SharedPreferences. */
class WorkStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("work_log", Context.MODE_PRIVATE)

    fun all(): List<WorkSession> {
        val raw = prefs.getString(KEY_SESSIONS, null) ?: return emptyList()
        return try {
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
            // Never silently lose data: keep a copy of the unreadable data before it can be overwritten.
            if (!prefs.contains(KEY_CORRUPT_BACKUP)) {
                prefs.edit { putString(KEY_CORRUPT_BACKUP, raw) }
            }
            emptyList()
        }
    }

    private fun saveAll(list: List<WorkSession>) {
        val arr = JSONArray()
        list.sortedBy { it.time }.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                s.checkIn?.let { put("in", it) }
                s.checkOut?.let { put("out", it) }
            })
        }
        prefs.edit { putString(KEY_SESSIONS, arr.toString()) }
    }

    private fun nextId(list: List<WorkSession>) = (list.maxOfOrNull { it.id } ?: 0L) + 1

    private fun insert(checkIn: Long?, checkOut: Long?): WorkSession {
        val list = all()
        val s = WorkSession(nextId(list), checkIn, checkOut)
        saveAll(list + s)
        return s
    }

    fun activeSession(): WorkSession? = all().activeSession()

    /** Changes whenever any entry changes (to skip redrawing widgets when nothing changed). */
    fun dataStamp(): Int = (prefs.getString(KEY_SESSIONS, "") ?: "").hashCode()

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
    fun merge(list: List<WorkSession>): Int {
        val current = all()
        val known = current.map { it.checkIn to it.checkOut }.toHashSet()
        var id = nextId(current)
        val added = list.filter { known.add(it.checkIn to it.checkOut) }.map { it.copy(id = id++) }
        if (added.isNotEmpty()) saveAll(current + added)
        return added.size
    }

    fun update(session: WorkSession) =
        saveAll(all().map { if (it.id == session.id) session else it })

    fun delete(id: Long) = saveAll(all().filterNot { it.id == id })

    /** Entries belong to the month of their check-in (or check-out, if no check-in). */
    fun sessionsIn(month: YearMonth): List<WorkSession> =
        all().filter { YearMonth.from(it.time.toLocalDate()) == month }

    fun isReportExported(month: YearMonth) = prefs.getBoolean("exported_$month", false)

    fun markReportExported(month: YearMonth) =
        prefs.edit { putBoolean("exported_$month", true) }

    companion object {
        private const val KEY_SESSIONS = "sessions"
        private const val KEY_CORRUPT_BACKUP = "sessions_corrupt_backup"
    }
}
