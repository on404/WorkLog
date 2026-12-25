package io.github.on404.worklog

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Hours and pay by Israeli rules (all numbers editable in Settings → Pay). App only: never in the report.
 *
 * - Full time is [Profile.fullWeekHours] a week (42 private sector, 40 public).
 * - Overtime: past [Profile.dayLimitHours] a day (the last work day of the week is one hour shorter)
 *   or past the full-time week. The first 2 overtime hours of a day are paid 125%, the rest 150%.
 * - Part-time: hours above your job scope but within full time are "extra hours", paid 100% —
 *   overtime starts only past the full-time day / week, not past your scope.
 * - The weekly rest day and holidays: 150% from the first hour (175% / 200% for their overtime).
 * - A night shift (2 hours or more between 22:00 and 06:00) is a full day after 7 hours.
 * - Evening and night rates (from the contract, the law has none) are added for the hours in those windows.
 * Each entry counts on the day it started, but the rest-day / holiday rate goes by the clock: a Friday night
 * shift gets it from midnight, and a Saturday night shift until midnight.
 */
data class PayBreakdown(
    val regularMs: Long = 0,
    /** Part of [regularMs] above the job scope (part-time "extra hours", 100%). */
    val extraMs: Long = 0,
    val ot125Ms: Long = 0,
    val ot150Ms: Long = 0,
    /** Rest day / holiday hours: regular (150%), and their overtime (175%, 200%). */
    val restMs: Long = 0,
    val rest175Ms: Long = 0,
    val rest200Ms: Long = 0,
    val pay: Double = 0.0,
    val workDays: Int = 0,
    /** Hours worked as a share of full time over the work days so far (null: none yet). */
    val actualScope: Int? = null,
    /** Monthly salary: what the month's overtime and rest-day hours are worth by law (main job). */
    val overtimeValue: Double = 0.0,
    /** Monthly salary with global overtime: how much the hours are worth beyond the global payment (0 = covered). */
    val globalShortfall: Double = 0.0,
    /** Monthly salary with global overtime: about how many 125% hours the global payment buys. */
    val globalHours: Double = 0.0,
    /** Hours in the evening / night windows (counted when that rate is set). */
    val eveningMs: Long = 0,
    val nightMs: Long = 0,
    /** What the evening and night rates add to the pay. */
    val shiftExtra: Double = 0.0,
    /** Night shifts this month (a full day after 7 hours). */
    val nightShifts: Int = 0
) {
    val totalMs get() = regularMs + ot125Ms + ot150Ms + restMs + rest175Ms + rest200Ms
    val overtimeMs get() = ot125Ms + ot150Ms + rest175Ms + rest200Ms
}

object PayCalc {
    private const val HOUR = 3_600_000L

    /** A piece of work inside one calendar day (a shift is cut at midnight). */
    private class Part(val start: Long, val date: LocalDate, val ms: Long)

    private class Day(val date: LocalDate) {
        var ms = 0L
        var money = 0.0            // ms × rate, to get the day's average rate when jobs mix
        val parts = ArrayList<Part>()
        var regular = 0L
        var ot125 = 0L
        var ot150 = 0L
        var rest = 0L              // the same three for hours on the rest day or a holiday
        var rest175 = 0L
        var rest200 = 0L
        var lawNight = 0L          // time between 22:00 and 06:00 (2 h or more: a night shift)
        var evening = 0L
        var night = 0L
        var shiftExtra = 0.0
    }

    /**
     * The month's hours and pay. With a monthly salary the main job is paid the fixed salary, plus
     * its overtime, rest-day and part-time extra hours at the hour value (salary ÷ 182 at full time);
     * a global overtime payment replaces the overtime pay, and anything the hours are worth beyond it is shown.
     */
    fun forMonth(
        sessions: List<WorkSession>, settings: GoalSettings, profile: Profile, month: YearMonth,
        now: Long = System.currentTimeMillis(), job: Int? = null
    ): PayBreakdown {
        val all = hours(sessions, settings, profile, month, now, job)
        if (!profile.monthly || job != null && job != 0) return all
        val main = hours(sessions, settings, profile, month, now, 0)
        val hv = profile.hourValue / HOUR
        val overtime = hv * (main.ot125Ms * 1.25 + main.ot150Ms * 1.5 + main.restMs * 1.5 + main.rest175Ms * 1.75 + main.rest200Ms * 2.0)
        val extra = hv * main.extraMs
        val otherJobs = all.pay - main.pay
        val global = profile.globalOvertime
        val pay = profile.monthlySalary + extra + otherJobs + main.shiftExtra + if (global > 0) global else overtime
        return all.copy(
            pay = pay,
            overtimeValue = overtime,
            globalShortfall = if (global > 0) (overtime - global).coerceAtLeast(0.0) else 0.0,
            globalHours = if (global > 0 && profile.hourValue > 0) global / (profile.hourValue * 1.25) else 0.0
        )
    }

    private fun hours(
        sessions: List<WorkSession>, settings: GoalSettings, profile: Profile, month: YearMonth,
        now: Long, job: Int?
    ): PayBreakdown {
        val first = month.atDay(1)
        val last = month.atEndOfMonth()
        // whole weeks around the month, so the weekly limit is counted right at the edges
        val from = first.minusDays(((first.dayOfWeek.value - settings.weekStart.value + 7) % 7).toLong())
        val to = last.plusDays(6)
        val days = sortedMapOf<LocalDate, Day>()
        for (s in sessions) {
            if (job != null && s.job != job) continue
            if (!(s.isComplete || s.isActive(now))) continue
            val start = s.checkIn ?: continue
            val d = start.toLocalDate()
            if (d < from || d > to) continue
            val ms = s.duration(now)
            if (ms <= 0) continue
            val day = days.getOrPut(d) { Day(d) }
            val rate = profile.rateOf(s.job)
            day.ms += ms
            day.money += ms * rate
            val end = start + ms
            var a = start
            while (a < end) {
                val date = a.toLocalDate()
                val b = min(end, date.plusDays(1).atStartOfDay().toEpochMillis())
                if (b <= a) break
                day.parts += Part(a, date, b - a)
                a = b
            }
            day.lawNight += Shifts.total(Shifts.windows(start, end, Shifts.LAW_NIGHT_FROM, Shifts.LAW_NIGHT_TO))
            if (profile.hasShiftRates) {
                val n = Shifts.split(start, end, profile)
                day.evening += n.first
                day.night += n.second
                day.shiftExtra += n.first.toDouble() / HOUR * Shifts.extraPerHour(profile.eveningRate, rate, profile.shiftPercent) +
                    n.second.toDouble() / HOUR * Shifts.extraPerHour(profile.nightRate, rate, profile.shiftPercent)
            }
        }
        val shortDay = settings.workDays.lastOrNull()
        val restDay = DayOfWeek.of(profile.restDay.coerceIn(1, 7))
        fun isRest(d: LocalDate) = d.dayOfWeek == restDay || settings.offKind(d) == DayOff.HOLIDAY ||
            (settings.israeliHolidays && IsraeliHolidays.isHoliday(d))
        val weekLimit = (profile.fullWeekHours * HOUR).toLong()
        val scopeLimit = weekLimit * profile.jobScope.coerceIn(1, 100) / 100
        var weekStart = from
        var extraInMonth = 0L
        while (weekStart <= to) {
            val weekEnd = weekStart.plusDays(6)
            var weekRegular = 0L
            for ((d, day) in days.subMap(weekStart, weekEnd.plusDays(1))) {
                var limit = ((profile.dayLimitHours - if (d.dayOfWeek == shortDay && settings.workDaysPerWeek == 5) 1.0 else 0.0) * HOUR).toLong()
                    .coerceAtLeast(HOUR)
                if (day.lawNight >= Shifts.NIGHT_SHIFT_MIN) limit = min(limit, Shifts.NIGHT_DAY)
                var done = 0L          // worked so far in this day's shift(s)
                var overtime = 0L      // of which overtime: its first 2 hours pay less
                day.parts.sortBy { it.start }
                for (p in day.parts) {
                    val rest = isRest(p.date)
                    var normal = min(p.ms, max(0L, limit - done))
                    if (!rest) {
                        // past the full-time week: the rest of the regular hours are overtime too
                        normal = min(normal, max(0L, weekLimit - weekRegular))
                        // part-time: regular hours above the scope are "extra hours" (still 100%)
                        val scopeRoom = max(0L, scopeLimit - weekRegular)
                        if (normal > scopeRoom && YearMonth.from(d) == month) extraInMonth += normal - scopeRoom
                        weekRegular += normal
                    }
                    val over = p.ms - normal
                    val firstTwo = min(over, max(0L, 2 * HOUR - overtime))
                    if (rest) {
                        day.rest += normal; day.rest175 += firstTwo; day.rest200 += over - firstTwo
                    } else {
                        day.regular += normal; day.ot125 += firstTwo; day.ot150 += over - firstTwo
                    }
                    overtime += over
                    done += p.ms
                }
            }
            weekStart = weekEnd.plusDays(1)
        }
        var b = PayBreakdown()
        var workDays = 0
        for ((d, day) in days) {
            if (d < first || d > last) continue
            workDays++
            b = b.copy(eveningMs = b.eveningMs + day.evening, nightMs = b.nightMs + day.night,
                shiftExtra = b.shiftExtra + day.shiftExtra, pay = b.pay + day.shiftExtra,
                nightShifts = b.nightShifts + if (day.lawNight >= Shifts.NIGHT_SHIFT_MIN) 1 else 0)
            val rate = if (day.ms > 0) day.money / day.ms else 0.0
            val h = rate / HOUR
            b = b.copy(
                regularMs = b.regularMs + day.regular, ot125Ms = b.ot125Ms + day.ot125, ot150Ms = b.ot150Ms + day.ot150,
                restMs = b.restMs + day.rest, rest175Ms = b.rest175Ms + day.rest175, rest200Ms = b.rest200Ms + day.rest200,
                pay = b.pay + h * (day.regular + day.ot125 * 1.25 + day.ot150 * 1.5 +
                    day.rest * 1.5 + day.rest175 * 1.75 + day.rest200 * 2.0)
            )
        }
        // actual scope: hours ÷ full time over the month's work days so far (days off don't count)
        val today = now.toLocalDate()
        val until = if (last < today) last else today
        val workDaysSoFar = if (until < first) 0 else
            (0..ChronoUnit.DAYS.between(first, until)).map { first.plusDays(it) }
                .count { it.dayOfWeek in settings.workDays && !settings.isOff(it) }
        val fullSoFar = weekLimit.toDouble() / settings.workDaysPerWeek.coerceAtLeast(1) * workDaysSoFar
        val scope = if (fullSoFar > 0 && b.totalMs > 0) (b.totalMs * 100.0 / fullSoFar).toInt() else null
        return b.copy(extraMs = extraInMonth, workDays = workDays, actualScope = scope)
    }

    /** Travel refund for the month: work days × the daily fare (the law's cap is 22.60 a day). */
    fun travel(b: PayBreakdown, profile: Profile): Double = b.workDays * profile.travelFare
}

/** Evening and night hours: the time of an entry that falls in a daily window (which may cross midnight). */
object Shifts {
    private const val HOUR = 3_600_000L
    /** The law's night: 22:00–06:00. A shift with 2 hours or more in it is a night shift: a full day after 7 hours. */
    const val LAW_NIGHT_FROM = 22 * 60
    const val LAW_NIGHT_TO = 6 * 60
    const val NIGHT_SHIFT_MIN = 2 * HOUR
    const val NIGHT_DAY = 7 * HOUR

    /** The parts of [a]..[b] inside the daily window [from]..[to] (minutes from midnight). */
    fun windows(a: Long, b: Long, from: Int, to: Int): List<Pair<Long, Long>> {
        if (from == to || b <= a) return emptyList()
        val zone = java.time.ZoneId.systemDefault()
        val out = ArrayList<Pair<Long, Long>>()
        var d = a.toLocalDate().minusDays(1)
        val lastDay = b.toLocalDate()
        while (d <= lastDay) {
            val ws = d.atTime(from / 60, from % 60).atZone(zone).toInstant().toEpochMilli()
            val endDay = if (to > from) d else d.plusDays(1)
            val we = endDay.atTime(to / 60, to % 60).atZone(zone).toInstant().toEpochMilli()
            val s = max(a, ws)
            val e = min(b, we)
            if (e > s) out += s to e
            d = d.plusDays(1)
        }
        return out
    }

    fun total(w: List<Pair<Long, Long>>): Long = w.sumOf { it.second - it.first }

    private fun overlap(x: List<Pair<Long, Long>>, y: List<Pair<Long, Long>>): Long =
        x.sumOf { p -> y.sumOf { q -> max(0L, min(p.second, q.second) - max(p.first, q.first)) } }

    /** (evening, night) time of [a]..[b], for the rates that are set. Where the windows meet, night wins. */
    fun split(a: Long, b: Long, p: Profile): Pair<Long, Long> {
        val night = if (p.nightRate > 0) windows(a, b, p.nightFrom, p.nightTo) else emptyList()
        val evening = if (p.eveningRate > 0) windows(a, b, p.eveningFrom, p.eveningTo) else emptyList()
        return (total(evening) - overlap(evening, night)) to total(night)
    }

    /** What one hour in the window adds: a % of the hour (120 → +20%), or a set amount instead of the hour's rate. */
    fun extraPerHour(windowRate: Double, hourRate: Double, percent: Boolean): Double = when {
        windowRate <= 0 -> 0.0
        percent -> hourRate * (windowRate - 100.0) / 100.0
        else -> windowRate - hourRate
    }
}

/** Vacation and sick days left: the starting balance + what was earned since − days marked as used. */
data class LeaveBalance(val vacation: Double, val sick: Double, val vacationUsed: Int, val sickUsed: Int)

object Leave {
    fun balance(settings: GoalSettings, profile: Profile, today: LocalDate = LocalDate.now()): LeaveBalance? {
        if (profile.vacationPerYear <= 0.0) return null
        val from = runCatching { LocalDate.parse(profile.leaveFrom) }.getOrNull() ?: return null
        if (from > today) return null
        val months = ChronoUnit.DAYS.between(from, today) / 30.4375
        val scope = profile.jobScope.coerceIn(1, 100) / 100.0
        val used = settings.daysOff.filterKeys { it >= from && it <= today }.values
        val vacUsed = used.count { it == DayOff.VACATION }
        val sickUsed = used.count { it == DayOff.SICK }
        val vacation = profile.vacationStart + months / 12.0 * profile.vacationPerYear * scope - vacUsed
        val sick = (profile.sickStart + months * profile.sickPerMonth - sickUsed).coerceAtMost(90.0)
        return LeaveBalance(vacation, sick, vacUsed, sickUsed)
    }
}
