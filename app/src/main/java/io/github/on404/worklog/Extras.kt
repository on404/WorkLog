package io.github.on404.worklog

import android.content.SharedPreferences
import androidx.core.content.edit
import java.time.DayOfWeek
import java.time.LocalDate

/** Why a work day needs no work. */
enum class DayOff(val code: Char) {
    VACATION('V'), SICK('S'), HOLIDAY('H');

    companion object {
        /** "2026-12-24:V;2026-12-25:H" (small: one short item per marked day). */
        fun encode(map: Map<LocalDate, DayOff>): String =
            map.entries.sortedBy { it.key }.joinToString(";") { "${it.key}:${it.value.code}" }

        fun decode(s: String): Map<LocalDate, DayOff> =
            s.split(';').mapNotNull { item ->
                val parts = item.split(':')
                if (parts.size != 2) return@mapNotNull null
                val date = runCatching { LocalDate.parse(parts[0]) }.getOrNull() ?: return@mapNotNull null
                val kind = entries.firstOrNull { it.code.toString() == parts[1] } ?: return@mapNotNull null
                date to kind
            }.toMap()
    }
}

/**
 * Israel's work holidays, from the Hebrew calendar (calculated here, no internet needed):
 * Rosh Hashana (2 days), Yom Kippur, Sukkot, Simchat Torah, Pesach (first and last day),
 * Shavuot and Independence Day (moved like the official calendar when it falls near Shabbat).
 * Hebrew calendar arithmetic after Dershowitz & Reingold, "Calendrical Calculations".
 */
object IsraeliHolidays {
    private const val EPOCH = -1373427L          // R.D. day number of 1 Tishrei, year 1
    private const val NISAN = 1
    private const val IYAR = 2
    private const val SIVAN = 3
    private const val TISHREI = 7
    private val cache = HashMap<Int, Set<LocalDate>>()

    fun isHoliday(date: LocalDate): Boolean = date in holidays(date.year)

    @Synchronized
    fun holidays(year: Int): Set<LocalDate> = cache.getOrPut(year) {
        val spring = year + 3760                  // Hebrew year in which Nisan of this year falls
        val autumn = year + 3761                  // Hebrew year that starts in this September
        val days = mutableListOf(
            date(autumn, TISHREI, 1), date(autumn, TISHREI, 2), date(autumn, TISHREI, 10),
            date(autumn, TISHREI, 15), date(autumn, TISHREI, 22),
            date(spring, NISAN, 15), date(spring, NISAN, 21), date(spring, SIVAN, 6)
        )
        // Independence Day: 5 Iyar, moved off Friday/Saturday (to Thursday) and Monday (to Tuesday)
        val atzmaut = date(spring, IYAR, 5)
        days += when (atzmaut.dayOfWeek) {
            DayOfWeek.FRIDAY -> atzmaut.minusDays(1)
            DayOfWeek.SATURDAY -> atzmaut.minusDays(2)
            DayOfWeek.MONDAY -> atzmaut.plusDays(1)
            else -> atzmaut
        }
        days.toSet()
    }

    private fun date(y: Int, m: Int, d: Int): LocalDate = LocalDate.ofEpochDay(fixedFromHebrew(y, m, d) - 719163)

    private fun isLeap(y: Int) = Math.floorMod(7L * y + 1, 19L) < 7
    private fun lastMonth(y: Int) = if (isLeap(y)) 13 else 12

    private fun elapsedDays(y: Int): Long {
        val months = Math.floorDiv(235L * y - 234, 19L)
        val parts = 12084L + 13753L * months
        val days = 29L * months + Math.floorDiv(parts, 25920L)
        return if (Math.floorMod(3 * (days + 1), 7L) < 3) days + 1 else days
    }

    private fun yearCorrection(y: Int): Long {
        val ny0 = elapsedDays(y - 1)
        val ny1 = elapsedDays(y)
        val ny2 = elapsedDays(y + 1)
        return when {
            ny2 - ny1 == 356L -> 2
            ny1 - ny0 == 382L -> 1
            else -> 0
        }
    }

    private fun newYear(y: Int): Long = EPOCH + elapsedDays(y) + yearCorrection(y)
    private fun daysInYear(y: Int): Long = newYear(y + 1) - newYear(y)
    private fun longMarheshvan(y: Int) = daysInYear(y) % 10 == 5L           // 355 or 385
    private fun shortKislev(y: Int) = daysInYear(y) % 10 == 3L              // 353 or 383

    private fun monthDays(m: Int, y: Int): Int = when {
        m == 2 || m == 4 || m == 6 || m == 10 || m == 13 -> 29
        m == 12 && !isLeap(y) -> 29
        m == 8 && !longMarheshvan(y) -> 29
        m == 9 && shortKislev(y) -> 29
        else -> 30
    }

    private fun fixedFromHebrew(y: Int, m: Int, d: Int): Long {
        var days = newYear(y) + d - 1
        if (m < TISHREI) {
            for (mm in TISHREI..lastMonth(y)) days += monthDays(mm, y)
            for (mm in 1 until m) days += monthDays(mm, y)
        } else {
            for (mm in TISHREI until m) days += monthDays(mm, y)
        }
        return days
    }
}

/** A job (or project) the time is for. Job 0 always exists. */
data class Job(val id: Int, val name: String, val hourlyRate: Double = 0.0)

/** Everything that isn't part of the work-week goal. Stored in the same settings file. */
data class Profile(
    val name: String = "",
    val employer: String = "",
    /** "Week total" lines in the PDF report (hours only). */
    val weeklyTotals: Boolean = false,
    /** Earnings per hour for job 0 (0 = don't show earnings). */
    val hourlyRate: Double = 0.0,
    /** Extra jobs (job 0 is the main one). */
    val jobs: List<Job> = emptyList(),
    val currentJob: Int = 0,
    /** Battery saver mode: no animations, fewer background updates. */
    val ecoMode: Boolean = false,
    /** Android 12+: colours from the wallpaper. */
    val wallpaperColors: Boolean = false,
    /** Weekly automatic backup into this folder (a content:// tree address), "" = off. */
    val backupFolder: String = "",
    val tipsSeen: Boolean = false,
    /** Checked out for a break (shows "End break"). */
    val onBreak: Boolean = false,
    // ---- pay rules (Israel defaults; all editable) ----
    /** Job scope in percent of full time (part-time: less than 100). */
    val jobScope: Int = 100,
    /** Full-time week: 42 hours in the private sector, 40 in the public sector. */
    val fullWeekHours: Double = 42.0,
    /** Overtime after this many hours a day (5-day week: 8.6; the short day is one hour less). */
    val dayLimitHours: Double = 8.6,
    /** The weekly rest day (1 = Monday … 7 = Sunday): hours on it, and on holidays, are paid 150%. */
    val restDay: Int = 6,
    /** Travel refund per work day (0 = don't show). */
    val travelFare: Double = 0.0,
    // ---- leave balances ----
    /** Vacation days earned per year at full time (0 = don't track). */
    val vacationPerYear: Double = 0.0,
    val sickPerMonth: Double = 1.5,
    /** The day the starting balances below were true (yyyy-mm-dd, e.g. from a payslip). */
    val leaveFrom: String = "",
    val vacationStart: Double = 0.0,
    val sickStart: Double = 0.0,
    /** "You usually start at…" / "You usually finish at…" reminders. */
    val smartReminders: Boolean = false,
    /** Ask for the fingerprint / screen lock when opening the app. */
    val appLock: Boolean = false,
    // ---- monthly salary (instead of an hourly rate) ----
    /** Paid a fixed monthly salary for the main job (true) or by the hour (false). */
    val monthly: Boolean = false,
    /** The base monthly salary (main job). */
    val monthlySalary: Double = 0.0,
    /** A fixed monthly payment for overtime (שעות נוספות גלובליות), 0 = none. */
    val globalOvertime: Double = 0.0,
    // ---- evening and night pay (from the contract; the law adds none) ----
    /** Evening / night rates are a % of the regular hour (true) or an amount per hour (false). */
    val shiftPercent: Boolean = true,
    /** The evening hours, in minutes from midnight (16:00–22:00). */
    val eveningFrom: Int = 16 * 60,
    val eveningTo: Int = 22 * 60,
    /** The evening rate (% or per hour); 0 = none. */
    val eveningRate: Double = 0.0,
    /** The night hours (22:00–06:00). */
    val nightFrom: Int = 22 * 60,
    val nightTo: Int = 6 * 60,
    /** The night rate (% or per hour); 0 = none. */
    val nightRate: Double = 0.0
) {
    val hasShiftRates: Boolean get() = eveningRate > 0 || nightRate > 0

    /** Full-time hours in a month: 42 h a week → 182. */
    val fullMonthHours: Double get() = fullWeekHours * 52.0 / 12.0
    /** The value of one regular hour: the hourly rate, or the salary ÷ the month's hours at this job scope. */
    val hourValue: Double get() =
        if (monthly) (if (monthlySalary > 0) monthlySalary / (fullMonthHours * jobScope.coerceIn(1, 100) / 100.0) else 0.0) else hourlyRate
    val hasPay: Boolean get() = (if (monthly) monthlySalary > 0 else hourlyRate > 0) || jobs.any { it.hourlyRate > 0 }

    fun jobName(id: Int, mainName: String) = if (id == 0) mainName else jobs.firstOrNull { it.id == id }?.name ?: mainName
    fun rateOf(id: Int) = if (id == 0) hourValue else jobs.firstOrNull { it.id == id }?.hourlyRate ?: hourValue
    val hasJobs: Boolean get() = jobs.isNotEmpty()

    fun save(p: SharedPreferences) = p.edit {
        putString("p_name", name.take(80))
        putString("p_employer", employer.take(80))
        putBoolean("p_weekly_totals", weeklyTotals)
        putString("p_rate", hourlyRate.toString())
        putString("p_jobs", jobs.joinToString("\n") { "${it.id}\t${it.name.replace('\t', ' ').replace('\n', ' ').take(40)}\t${it.hourlyRate}" })
        putInt("p_current_job", currentJob)
        putBoolean("p_eco", ecoMode)
        putBoolean("p_wallpaper", wallpaperColors)
        putString("p_backup", backupFolder)
        putBoolean("p_tips", tipsSeen)
        putBoolean("p_break", onBreak)
        putInt("p_scope", jobScope.coerceIn(1, 100))
        putString("p_full_week", fullWeekHours.toString())
        putString("p_day_limit", dayLimitHours.toString())
        putInt("p_rest_day", restDay.coerceIn(1, 7))
        putString("p_fare", travelFare.toString())
        putString("p_vac_year", vacationPerYear.toString())
        putString("p_sick_month", sickPerMonth.toString())
        putString("p_leave_from", leaveFrom)
        putString("p_vac_start", vacationStart.toString())
        putString("p_sick_start", sickStart.toString())
        putBoolean("p_smart", smartReminders)
        putBoolean("p_lock", appLock)
        putBoolean("p_monthly", monthly)
        putString("p_salary", monthlySalary.toString())
        putString("p_global", globalOvertime.toString())
        putBoolean("p_shift_pct", shiftPercent)
        putInt("p_eve_from", eveningFrom.coerceIn(0, 1439))
        putInt("p_eve_to", eveningTo.coerceIn(0, 1439))
        putString("p_eve_rate", eveningRate.toString())
        putInt("p_night_from", nightFrom.coerceIn(0, 1439))
        putInt("p_night_to", nightTo.coerceIn(0, 1439))
        putString("p_night_rate", nightRate.toString())
    }

    companion object {
        private fun SharedPreferences.num(key: String, def: Double): Double {
            val v = getString(key, null) ?: return def
            return v.toDoubleOrNull()?.takeIf { !it.isNaN() } ?: def
        }

        fun load(p: SharedPreferences): Profile {
            val jobs = (p.getString("p_jobs", "") ?: "").lines().mapNotNull { line ->
                val f = line.split('\t')
                val id = f.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
                if (id <= 0) return@mapNotNull null
                Job(id, f.getOrNull(1).orEmpty(), f.getOrNull(2)?.toDoubleOrNull() ?: 0.0)
            }
            val current = p.getInt("p_current_job", 0)
            return Profile(
                name = p.getString("p_name", "") ?: "",
                employer = p.getString("p_employer", "") ?: "",
                weeklyTotals = p.getBoolean("p_weekly_totals", false),
                hourlyRate = (p.getString("p_rate", "0") ?: "0").toDoubleOrNull() ?: 0.0,
                jobs = jobs,
                currentJob = if (current == 0 || jobs.any { it.id == current }) current else 0,
                ecoMode = p.getBoolean("p_eco", false),
                wallpaperColors = p.getBoolean("p_wallpaper", false),
                backupFolder = p.getString("p_backup", "") ?: "",
                tipsSeen = p.getBoolean("p_tips", false),
                onBreak = p.getBoolean("p_break", false),
                jobScope = p.getInt("p_scope", 100).coerceIn(1, 100),
                fullWeekHours = p.num("p_full_week", 42.0).coerceIn(1.0, 80.0),
                dayLimitHours = p.num("p_day_limit", 8.6).coerceIn(1.0, 16.0),
                restDay = p.getInt("p_rest_day", 6).coerceIn(1, 7),
                travelFare = p.num("p_fare", 0.0).coerceIn(0.0, 1000.0),
                vacationPerYear = p.num("p_vac_year", 0.0).coerceIn(0.0, 60.0),
                sickPerMonth = p.num("p_sick_month", 1.5).coerceIn(0.0, 5.0),
                leaveFrom = p.getString("p_leave_from", "") ?: "",
                vacationStart = p.num("p_vac_start", 0.0).coerceIn(-365.0, 365.0),
                sickStart = p.num("p_sick_start", 0.0).coerceIn(-365.0, 365.0),
                smartReminders = p.getBoolean("p_smart", false),
                appLock = p.getBoolean("p_lock", false),
                monthly = p.getBoolean("p_monthly", false),
                monthlySalary = p.num("p_salary", 0.0).coerceIn(0.0, 10_000_000.0),
                globalOvertime = p.num("p_global", 0.0).coerceIn(0.0, 1_000_000.0),
                shiftPercent = p.getBoolean("p_shift_pct", true),
                eveningFrom = p.getInt("p_eve_from", 16 * 60).coerceIn(0, 1439),
                eveningTo = p.getInt("p_eve_to", 22 * 60).coerceIn(0, 1439),
                eveningRate = p.num("p_eve_rate", 0.0).coerceIn(0.0, 100_000.0),
                nightFrom = p.getInt("p_night_from", 22 * 60).coerceIn(0, 1439),
                nightTo = p.getInt("p_night_to", 6 * 60).coerceIn(0, 1439),
                nightRate = p.num("p_night_rate", 0.0).coerceIn(0.0, 100_000.0)
            )
        }
    }
}

/** Earnings for a set of entries (complete ones), by each entry's job rate. */
fun earnings(sessions: List<WorkSession>, profile: Profile, now: Long = System.currentTimeMillis()): Double =
    sessions.filter { it.isComplete || it.isActive(now) }.sumOf { it.duration(now) / 3_600_000.0 * profile.rateOf(it.job) }

/** Entries that overlap [s] in time (both need a check-in and check-out; an open one runs until now). */
fun List<WorkSession>.overlapping(s: WorkSession, now: Long = System.currentTimeMillis()): List<WorkSession> {
    val a = s.checkIn ?: return emptyList()
    val b = s.checkOut ?: now
    return filter { o ->
        if (o.id == s.id) return@filter false
        val c = o.checkIn ?: return@filter false
        val d = o.checkOut ?: if (o.isActive(now)) now else return@filter false
        a < d && c < b
    }
}

/** Money with two decimals and grouping, no currency sign (the rate is in the user's own currency). */
object Money {
    /** A plain number: 8.6, 42, 0.25 (no trailing zeros). */
    fun plain(v: Double, locale: java.util.Locale): String =
        java.text.NumberFormat.getNumberInstance(locale).apply { minimumFractionDigits = 0; maximumFractionDigits = 2 }.format(v)

    fun format(v: Double, locale: java.util.Locale): String =
        java.text.NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = if (v == Math.floor(v)) 0 else 2
            maximumFractionDigits = 2
        }.format(v)
}
