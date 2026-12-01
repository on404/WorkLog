package com.example.worklog

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

/** One check-in / check-out pair. [checkOut] is null while the user is still at work. */
data class WorkSession(val id: Long, val checkIn: Long, val checkOut: Long?) {
    val isOpen: Boolean get() = checkOut == null
    fun duration(now: Long = System.currentTimeMillis()): Long = (checkOut ?: now) - checkIn
}

data class MonthSummary(val workDays: Int, val totalMillis: Long)

/** Work days = distinct dates with a completed session. Total = sum of completed sessions. */
fun List<WorkSession>.summarize(): MonthSummary {
    val done = filter { !it.isOpen }
    return MonthSummary(
        workDays = done.map { it.checkIn.toLocalDate() }.distinct().size,
        totalMillis = done.sumOf { it.duration() }
    )
}

// ---- time helpers ----
fun Long.toLocalDateTime(): LocalDateTime =
    Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDateTime()

fun Long.toLocalDate(): LocalDate = toLocalDateTime().toLocalDate()

fun LocalDateTime.toEpochMillis(): Long =
    atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** e.g. "8h 05m" */
fun formatDuration(millis: Long): String {
    val minutes = millis.coerceAtLeast(0) / 60_000
    return String.format(Locale.getDefault(), "%dh %02dm", minutes / 60, minutes % 60)
}

/** e.g. "03:12:45" */
fun formatStopwatch(millis: Long): String {
    val s = millis.coerceAtLeast(0) / 1000
    return String.format(Locale.getDefault(), "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
}

/** e.g. "8.25" */
fun formatDecimalHours(millis: Long): String =
    String.format(Locale.US, "%.2f", millis.coerceAtLeast(0) / 3_600_000.0)

/** Stores all sessions as a small JSON list in SharedPreferences. */
class WorkStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("work_log", Context.MODE_PRIVATE)

    fun all(): List<WorkSession> {
        val raw = prefs.getString(KEY_SESSIONS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                WorkSession(
                    id = o.getLong("id"),
                    checkIn = o.getLong("in"),
                    checkOut = if (o.has("out")) o.getLong("out") else null
                )
            }.sortedBy { it.checkIn }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveAll(list: List<WorkSession>) {
        val arr = JSONArray()
        list.sortedBy { it.checkIn }.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("in", s.checkIn)
                s.checkOut?.let { put("out", it) }
            })
        }
        prefs.edit().putString(KEY_SESSIONS, arr.toString()).apply()
    }

    private fun nextId(list: List<WorkSession>) = (list.maxOfOrNull { it.id } ?: 0L) + 1

    fun openSession(): WorkSession? = all().lastOrNull { it.isOpen }

    fun checkIn(now: Long = System.currentTimeMillis()): WorkSession {
        val list = all()
        val s = WorkSession(nextId(list), now, null)
        saveAll(list + s)
        return s
    }

    fun checkOut(now: Long = System.currentTimeMillis()): WorkSession? {
        val open = openSession() ?: return null
        val closed = open.copy(checkOut = now)
        update(closed)
        return closed
    }

    fun add(checkIn: Long, checkOut: Long): WorkSession {
        val list = all()
        val s = WorkSession(nextId(list), checkIn, checkOut)
        saveAll(list + s)
        return s
    }

    fun update(session: WorkSession) =
        saveAll(all().map { if (it.id == session.id) session else it })

    fun delete(id: Long) = saveAll(all().filterNot { it.id == id })

    /** Sessions belong to the month of their check-in date. */
    fun sessionsIn(month: YearMonth): List<WorkSession> =
        all().filter { YearMonth.from(it.checkIn.toLocalDate()) == month }

    fun isReportExported(month: YearMonth) = prefs.getBoolean("exported_$month", false)

    fun markReportExported(month: YearMonth) =
        prefs.edit().putBoolean("exported_$month", true).apply()

    companion object {
        private const val KEY_SESSIONS = "sessions"
    }
}
