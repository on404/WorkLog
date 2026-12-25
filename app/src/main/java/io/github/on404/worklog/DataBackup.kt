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
import kotlin.math.roundToLong

/**
 * Backup file: every entry, the settings, payslip numbers and the auto check-in workplaces, as JSON.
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

    class Contents(
        val sessions: List<WorkSession>, val settings: GoalSettings?, val skipped: Int, val profile: Profile? = null,
        /** Payslip numbers and tax-year answers (not the payslip pictures). */
        val payslips: Pair<List<Payslip>, Map<Int, TaxYear>>? = null,
        /** The auto check-in workplaces (null: the backup is from a version without them). */
        val workplaces: List<AutoCheckIn.Workplace>? = null
    )

    /** The file is protected with a password and none (or a wrong one) was given. */
    class NeedPassword(val wrong: Boolean) : Exception()

    /** The reason a file could not be read, shown to the user. */
    class BadBackup(val reason: Int) : Exception()

    fun toJson(
        sessions: List<WorkSession>, settings: GoalSettings, profile: Profile? = null,
        payslips: Pair<List<Payslip>, Map<Int, TaxYear>>? = null, workplaces: List<AutoCheckIn.Workplace>? = null
    ): String {
        val list = JSONArray()
        sessions.sortedBy { it.time }.forEach { s ->
            list.put(JSONObject().apply {
                s.checkIn?.let { put("in", it) }
                s.checkOut?.let { put("out", it) }
                s.note?.takeIf { it.isNotBlank() }?.let { put("note", it) }
                if (s.job != 0) put("job", s.job)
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
                put("daysOff", DayOff.encode(settings.daysOff))
                put("israeliHolidays", settings.israeliHolidays)
            })
            profile?.let { p ->
                put("profile", JSONObject().apply {
                    put("name", p.name)
                    put("employer", p.employer)
                    put("hourlyRate", p.hourlyRate)
                    put("weeklyTotals", p.weeklyTotals)
                    put("jobs", JSONArray().apply {
                        p.jobs.forEach { j -> put(JSONObject().apply { put("id", j.id); put("name", j.name); put("rate", j.hourlyRate) }) }
                    })
                    put("jobScope", p.jobScope)
                    put("fullWeekHours", p.fullWeekHours)
                    put("dayLimitHours", p.dayLimitHours)
                    put("restDay", p.restDay)
                    put("travelFare", p.travelFare)
                    put("vacationPerYear", p.vacationPerYear)
                    put("sickPerMonth", p.sickPerMonth)
                    put("leaveFrom", p.leaveFrom)
                    put("vacationStart", p.vacationStart)
                    put("sickStart", p.sickStart)
                    put("monthly", p.monthly)
                    put("monthlySalary", p.monthlySalary)
                    put("globalOvertime", p.globalOvertime)
                    put("shiftPercent", p.shiftPercent)
                    put("eveningFrom", p.eveningFrom)
                    put("eveningTo", p.eveningTo)
                    put("eveningRate", p.eveningRate)
                    put("nightFrom", p.nightFrom)
                    put("nightTo", p.nightTo)
                    put("nightRate", p.nightRate)
                })
            }
            payslips?.let { put("pay", PayslipStore.toJson(it.first, it.second)) }
            workplaces?.let { put("workplaces", placesJson(it)) }
            put("sessions", list)
        }.toString(1)
    }

    private fun placesJson(list: List<AutoCheckIn.Workplace>) = JSONArray().apply {
        list.forEach { w ->
            put(JSONObject().apply {
                put("id", w.id); put("name", w.name); put("radius", w.radius); put("job", w.job)
                put("spots", JSONArray().apply { w.spots.forEach { s -> put(JSONObject().apply { put("lat", s.lat); put("lng", s.lng) }) } })
            })
        }
    }

    private fun parsePlaces(a: JSONArray): List<AutoCheckIn.Workplace> =
        (0 until minOf(a.length(), AutoCheckIn.MAX_PLACES)).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val list = o.optJSONArray("spots") ?: return@mapNotNull null
            val spots = (0 until minOf(list.length(), AutoCheckIn.MAX_SPOTS)).mapNotNull { k ->
                val s = list.optJSONObject(k)
                val lat = s?.optDouble("lat", Double.NaN) ?: Double.NaN
                val lng = s?.optDouble("lng", Double.NaN) ?: Double.NaN
                if (AutoCheckIn.validLatLng(lat, lng)) AutoCheckIn.Spot(lat, lng) else null
            }
            // whole steps of 50 m: what the size slider can show
            val radius = o.optInt("radius", 200).coerceIn(AutoCheckIn.MIN_RADIUS, AutoCheckIn.MAX_RADIUS) / 50 * 50
            AutoCheckIn.Workplace(i + 1, o.optString("name", "").trim().take(40), spots, radius, o.optInt("job", 0).takeIf { it in 0..1000 } ?: 0)
        }

    /** A real backup nests 4 levels deep; a hostile file nested thousands deep would crash the parser. */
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
            if (ok) {
                val note = o!!.optString("note", "").trim().take(SessionCodec.MAX_NOTE).ifEmpty { null }
                val job = o.optInt("job", 0).takeIf { it in 0..1000 } ?: 0
                sessions += WorkSession(i + 1L, cin, cout, note, job)
            } else skipped++
        }
        return Contents(sessions, root.optJSONObject("settings")?.let(::parseSettings), skipped,
            root.optJSONObject("profile")?.let(::parseProfile),
            root.optJSONObject("pay")?.let { runCatching { PayslipStore.parse(it) }.getOrNull() },
            root.optJSONArray("workplaces")?.let(::parsePlaces))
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
            reminderHours = o.optInt("reminderHours", d.reminderHours).coerceIn(0, 20),
            daysOff = DayOff.decode(o.optString("daysOff", "")),
            israeliHolidays = o.optBoolean("israeliHolidays", false)
        )
    }

    private fun parseProfile(o: JSONObject): Profile {
        val jobs = o.optJSONArray("jobs")
        val list = (0 until (jobs?.length() ?: 0)).mapNotNull { i ->
            val j = jobs!!.optJSONObject(i) ?: return@mapNotNull null
            val id = j.optInt("id", 0).takeIf { it in 1..1000 } ?: return@mapNotNull null
            Job(id, j.optString("name", "").take(40), j.optDouble("rate", 0.0).takeIf { it.isFinite() && it in 0.0..100000.0 } ?: 0.0)
        }.take(20)
        val rate = o.optDouble("hourlyRate", 0.0)
        fun num(key: String, def: Double, range: ClosedFloatingPointRange<Double>) =
            o.optDouble(key, def).takeIf { it.isFinite() && it in range } ?: def
        val d = Profile()
        return Profile(
            name = o.optString("name", "").take(80),
            employer = o.optString("employer", "").take(80),
            hourlyRate = if (rate.isFinite() && rate in 0.0..100000.0) rate else 0.0,
            weeklyTotals = o.optBoolean("weeklyTotals", false),
            jobs = list,
            jobScope = o.optInt("jobScope", 100).coerceIn(1, 100),
            fullWeekHours = num("fullWeekHours", d.fullWeekHours, 1.0..80.0),
            dayLimitHours = num("dayLimitHours", d.dayLimitHours, 1.0..16.0),
            restDay = o.optInt("restDay", d.restDay).coerceIn(1, 7),
            travelFare = num("travelFare", 0.0, 0.0..1000.0),
            vacationPerYear = num("vacationPerYear", 0.0, 0.0..60.0),
            sickPerMonth = num("sickPerMonth", d.sickPerMonth, 0.0..5.0),
            leaveFrom = o.optString("leaveFrom", "").takeIf { runCatching { LocalDate.parse(it) }.isSuccess } ?: "",
            vacationStart = num("vacationStart", 0.0, -365.0..365.0),
            sickStart = num("sickStart", 0.0, -365.0..365.0),
            monthly = o.optBoolean("monthly", false),
            monthlySalary = num("monthlySalary", 0.0, 0.0..10_000_000.0),
            globalOvertime = num("globalOvertime", 0.0, 0.0..1_000_000.0),
            shiftPercent = o.optBoolean("shiftPercent", true),
            eveningFrom = o.optInt("eveningFrom", d.eveningFrom).coerceIn(0, 1439),
            eveningTo = o.optInt("eveningTo", d.eveningTo).coerceIn(0, 1439),
            eveningRate = num("eveningRate", 0.0, 0.0..100_000.0),
            nightFrom = o.optInt("nightFrom", d.nightFrom).coerceIn(0, 1439),
            nightTo = o.optInt("nightTo", d.nightTo).coerceIn(0, 1439),
            nightRate = num("nightRate", 0.0, 0.0..100_000.0)
        )
    }

    private fun everything(context: Context): String {
        val pay = PayslipStore(context)
        val settings = SettingsStore(context)
        return toJson(WorkStore(context).all(), settings.load(), settings.profile, pay.all() to pay.years(), AutoCheckIn.places(context))
    }

    /** Everything as backup bytes; protected with the backup password when one is set. */
    fun backupBytes(context: Context): ByteArray {
        val json = everything(context)
        val password = BackupPassword.get(context)
        return if (password.isNullOrEmpty()) json.toByteArray() else CryptoBox.encrypt(json.toByteArray(), password)
    }

    fun write(context: Context, uri: Uri) {
        val bytes = backupBytes(context)
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
            ?: throw IllegalStateException("Could not write the file")
    }

    /** Reads a backup; a protected one needs [password] (or the saved backup password). */
    fun read(context: Context, uri: Uri, password: String? = null): Contents {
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
        if (CryptoBox.isEncrypted(bytes)) {
            val pw = password ?: BackupPassword.get(context) ?: throw NeedPassword(wrong = false)
            val plain = CryptoBox.decrypt(bytes, pw) ?: throw NeedPassword(wrong = password != null)
            return parse(String(plain, Charsets.UTF_8))
        }
        return parse(String(bytes, Charsets.UTF_8))
    }

    // ---- one-step undo for a restore ----

    private fun undoFile(context: Context) = File(context.filesDir, "before_restore.json")

    /** Keeps the current data so a restore can be undone. */
    fun saveUndo(context: Context) =
        undoFile(context).writeText(everything(context))

    fun undoRestore(context: Context): Boolean {
        val f = undoFile(context)
        if (!f.exists()) return false
        val c = parse(f.readText())
        WorkStore(context).replaceAll(c.sessions)
        c.settings?.let { SettingsStore(context).save(it) }
        c.profile?.let { restoreProfile(context, it) }
        // the pictures of the payslips are still in the app's folder: keep the links to them
        c.payslips?.let { (slips, years) -> PayslipStore(context).replaceAll(slips, years) }
        c.workplaces?.let {
            AutoCheckIn.savePlaces(context, it)
            AutoCheckIn.register(context)
        }
        f.delete()
        return true
    }

    /** Restore: [replace] = the backup replaces everything; otherwise its entries are added. Returns entries added. */
    fun apply(context: Context, contents: Contents, replace: Boolean): Int {
        saveUndo(context)
        val store = WorkStore(context)
        contents.payslips?.let { (slips, years) ->
            val pay = PayslipStore(context)
            if (replace) pay.replaceAll(slips.map { it.copy(file = "") }, years)
            else {
                val have = pay.all().map { Triple(it.year, it.month, it.employer.trim().lowercase()) }.toSet()
                slips.filter { Triple(it.year, it.month, it.employer.trim().lowercase()) !in have }.forEach { pay.put(it.copy(id = 0, file = "")) }
                years.values.forEach { y -> if (y.year !in pay.years()) pay.putYear(y) }
            }
        }
        val added = if (replace) {
            store.replaceAll(contents.sessions)
            contents.settings?.let { SettingsStore(context).save(it) }
            contents.profile?.let { restoreProfile(context, it) }
            contents.sessions.size
        } else {
            store.merge(contents.sessions)
        }
        contents.workplaces?.let { restorePlaces(context, it, replace) }
        return added
    }

    /** The backup's name, jobs and pay rules; this phone's own choices (app lock, backup folder...) stay. */
    private fun restoreProfile(context: Context, p: Profile) {
        val store = SettingsStore(context)
        store.saveProfile(store.profile.copy(name = p.name, employer = p.employer, hourlyRate = p.hourlyRate,
            weeklyTotals = p.weeklyTotals, jobs = p.jobs, jobScope = p.jobScope, fullWeekHours = p.fullWeekHours,
            dayLimitHours = p.dayLimitHours, restDay = p.restDay, travelFare = p.travelFare,
            vacationPerYear = p.vacationPerYear, sickPerMonth = p.sickPerMonth, leaveFrom = p.leaveFrom,
            vacationStart = p.vacationStart, sickStart = p.sickStart, monthly = p.monthly,
            monthlySalary = p.monthlySalary, globalOvertime = p.globalOvertime, shiftPercent = p.shiftPercent,
            eveningFrom = p.eveningFrom, eveningTo = p.eveningTo, eveningRate = p.eveningRate,
            nightFrom = p.nightFrom, nightTo = p.nightTo, nightRate = p.nightRate))
    }

    /**
     * The backup's workplaces: they replace this phone's, or the missing ones are added. A backup without any
     * never removes yours. Auto check-in itself is not turned on: that needs the user's yes on each phone.
     */
    private fun restorePlaces(context: Context, list: List<AutoCheckIn.Workplace>, replace: Boolean) {
        if (list.isEmpty()) return
        val jobs = SettingsStore(context).profile.jobs.map { it.id }
        val known = list.map { if (it.job in jobs) it else it.copy(job = 0) }
        fun key(w: AutoCheckIn.Workplace) = w.spots.map { (it.lat * 10_000).roundToLong() to (it.lng * 10_000).roundToLong() }.toSet()
        if (replace) AutoCheckIn.savePlaces(context, known)
        else {
            val current = AutoCheckIn.places(context)
            val have = current.map(::key).toSet()
            var id = current.maxOfOrNull { it.id } ?: 0
            val more = known.filter { it.spots.isNotEmpty() && key(it) !in have }.map { it.copy(id = ++id) }
            if (more.isEmpty()) return
            AutoCheckIn.savePlaces(context, current + more)
        }
        AutoCheckIn.register(context)           // does nothing while auto check-in is off
    }
}
