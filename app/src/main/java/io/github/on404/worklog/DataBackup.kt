package io.github.on404.worklog

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

/**
 * Backup file: every entry and the work-week settings, as JSON.
 * Restoring checks every value; anything that doesn't make sense is skipped, never trusted.
 */
object DataBackup {
    const val FORMAT = "worklog-backup"
    const val VERSION = 1
    const val MIME = "application/json"
    /** A backup of 10 years of entries is well under 2 MB. */
    private const val MAX_BYTES = 10L * 1024 * 1024
    private const val MAX_ENTRIES = 200_000
    /** Longest believable single entry (a long night shift). */
    private const val MAX_SPAN_MS = 72L * 60 * 60 * 1000
    private val EARLIEST = LocalDate.of(2000, 1, 1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    fun fileName(today: LocalDate = LocalDate.now()) = "worklog-backup-$today.json"

    class Contents(val sessions: List<WorkSession>, val settings: GoalSettings?, val skipped: Int)

    /** The reason a file could not be read, shown to the user. */
    class BadBackup(val reason: Int) : Exception()

    fun toJson(sessions: List<WorkSession>, settings: GoalSettings): String {
        val list = JSONArray()
        sessions.sortedBy { it.time }.forEach { s ->
            list.put(JSONObject().apply {
                s.checkIn?.let { put("in", it) }
                s.checkOut?.let { put("out", it) }
            })
        }
        return JSONObject().apply {
            put("format", FORMAT)
            put("version", VERSION)
            put("exported", System.currentTimeMillis())
            put("settings", JSONObject().apply {
                put("weeklyMinutes", settings.weeklyTargetMinutes)
                put("workDays", settings.workDaysPerWeek)
                put("weekStart", settings.weekStart.name)
                put("goalNotification", settings.notifications)
                put("timerNotification", settings.ongoingNotification)
                put("reminderHours", settings.reminderHours)
            })
            put("sessions", list)
        }.toString(1)
    }

    /** A real backup nests 3 levels deep; a hostile file nested thousands deep would crash the parser. */
    private fun tooDeep(text: String, limit: Int = 16): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (ch in text) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> if (++depth > limit) return true
                '}', ']' -> depth--
            }
        }
        return false
    }

    fun parse(text: String, now: Long = System.currentTimeMillis()): Contents {
        if (tooDeep(text)) throw BadBackup(R.string.backup_err_not_backup)
        val root = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw BadBackup(R.string.backup_err_not_backup)
        } catch (e: StackOverflowError) {
            throw BadBackup(R.string.backup_err_not_backup)
        }
        if (root.optString("format") != FORMAT) throw BadBackup(R.string.backup_err_not_backup)
        if (root.optInt("version", 0) > VERSION) throw BadBackup(R.string.backup_err_newer)
        val arr = root.optJSONArray("sessions") ?: throw BadBackup(R.string.backup_err_not_backup)
        if (arr.length() > MAX_ENTRIES) throw BadBackup(R.string.backup_err_too_big)

        val latest = now + 24L * 60 * 60 * 1000
        fun time(o: JSONObject, key: String): Long? {
            if (!o.has(key) || o.isNull(key)) return null
            val v = o.opt(key) as? Number ?: return -1
            val t = v.toLong()
            return if (t in EARLIEST..latest) t else -1
        }
        var skipped = 0
        val sessions = ArrayList<WorkSession>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            val cin = o?.let { time(it, "in") }
            val cout = o?.let { time(it, "out") }
            val ok = o != null && cin != -1L && cout != -1L && (cin != null || cout != null) &&
                (cin == null || cout == null || (cout > cin && cout - cin <= MAX_SPAN_MS))
            if (ok) sessions += WorkSession(i + 1L, cin, cout) else skipped++
        }
        return Contents(sessions, root.optJSONObject("settings")?.let(::parseSettings), skipped)
    }

    private fun parseSettings(o: JSONObject): GoalSettings? {
        val d = GoalSettings()
        val minutes = o.optInt("weeklyMinutes", -1)
        val days = o.optInt("workDays", -1)
        if (minutes !in 60..6000 || days !in 1..7) return null
        return GoalSettings(
            weeklyTargetMinutes = minutes,
            workDaysPerWeek = days,
            weekStart = runCatching { DayOfWeek.valueOf(o.optString("weekStart")) }.getOrDefault(d.weekStart),
            notifications = o.optBoolean("goalNotification", d.notifications),
            ongoingNotification = o.optBoolean("timerNotification", d.ongoingNotification),
            reminderHours = o.optInt("reminderHours", d.reminderHours).coerceIn(0, 20)
        )
    }

    fun write(context: Context, uri: Uri) {
        val json = toJson(WorkStore(context).all(), SettingsStore(context).load())
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray()) }
            ?: throw IllegalStateException("Could not write the file")
    }

    fun read(context: Context, uri: Uri): Contents {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                buf.write(chunk, 0, n)
                if (buf.size() > MAX_BYTES) throw BadBackup(R.string.backup_err_too_big)
            }
            buf.toByteArray()
        } ?: throw BadBackup(R.string.backup_err_not_backup)
        return parse(String(bytes, Charsets.UTF_8))
    }

    // ---- one-step undo for a restore ----

    private fun undoFile(context: Context) = File(context.filesDir, "before_restore.json")

    /** Keeps the current data so a restore can be undone. */
    fun saveUndo(context: Context) =
        undoFile(context).writeText(toJson(WorkStore(context).all(), SettingsStore(context).load()))

    fun undoRestore(context: Context): Boolean {
        val f = undoFile(context)
        if (!f.exists()) return false
        val c = parse(f.readText())
        WorkStore(context).replaceAll(c.sessions)
        c.settings?.let { SettingsStore(context).save(it) }
        f.delete()
        return true
    }

    /** Restore: [replace] = the backup replaces everything; otherwise its entries are added. Returns entries added. */
    fun apply(context: Context, contents: Contents, replace: Boolean): Int {
        saveUndo(context)
        val store = WorkStore(context)
        return if (replace) {
            store.replaceAll(contents.sessions)
            contents.settings?.let { SettingsStore(context).save(it) }
            contents.sessions.size
        } else {
            store.merge(contents.sessions)
        }
    }
}
