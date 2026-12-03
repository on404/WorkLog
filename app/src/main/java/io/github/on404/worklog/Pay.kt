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
 * Each entry counts on the day it started.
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
    val globalHours: Double = 0.0
) {
    val totalMs get() = regularMs + ot125Ms + ot150Ms + restMs + rest175Ms + rest200Ms
    val overtimeMs get() = ot125Ms + ot150Ms + rest175Ms + rest200Ms
}

object PayCalc {
    private const val HOUR = 3_600_000L

    private class Day(val date: LocalDate) {
        var ms = 0L
        var money = 0.0            // ms × rate, to get the day's average rate when jobs mix
        var rest = false
        var regular = 0L
        var ot125 = 0L
        var ot150 = 0L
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
        val pay = profile.monthlySalary + extra + otherJobs + if (global > 0) global else overtime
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
            day.ms += ms
            day.money += ms * profile.rateOf(s.job)
        }
        val shortDay = settings.workDays.lastOrNull()
        val restDay = DayOfWeek.of(profile.restDay.coerceIn(1, 7))
        val weekLimit = (profile.fullWeekHours * HOUR).toLong()
        val scopeLimit = weekLimit * profile.jobScope.coerceIn(1, 100) / 100
        var weekStart = from
        var extraTotal = 0L
        var extraInMonth = 0L
        while (weekStart <= to) {
            val weekEnd = weekStart.plusDays(6)
            var weekRegular = 0L
            var weekExtra = 0L
            for ((d, day) in days.subMap(weekStart, weekEnd.plusDays(1))) {
                day.rest = d.dayOfWeek == restDay || settings.offKind(d) == DayOff.HOLIDAY ||
                    (settings.israeliHolidays && IsraeliHolidays.isHoliday(d))
                val limit = ((profile.dayLimitHours - if (d.dayOfWeek == shortDay && settings.workDaysPerWeek == 5) 1.0 else 0.0) * HOUR).toLong()
                    .coerceAtLeast(HOUR)
                var normal = min(day.ms, limit)
                var ot = day.ms - normal
                if (!day.rest) {
                    // past the full-time week: the rest of the day's regular hours are overtime too
                    val room = max(0L, weekLimit - weekRegular)
                    if (normal > room) {
                        ot += normal - room
                        normal = room
                    }
                    // part-time: regular hours above the scope are "extra hours" (still 100%)
                    val scopeRoom = max(0L, scopeLimit - weekRegular)
                    if (normal > scopeRoom) {
                        val e = normal - scopeRoom
                        weekExtra += e
                        if (YearMonth.from(d) == month) extraInMonth += e
                    }
                    weekRegular += normal
                }
                day.regular = normal
                day.ot125 = min(ot, 2 * HOUR)
                day.ot150 = ot - day.ot125
            }
            extraTotal += weekExtra
            weekStart = weekEnd.plusDays(1)
        }
        var b = PayBreakdown()
        var workDays = 0
        for ((d, day) in days) {
            if (d < first || d > last) continue
            workDays++
            val rate = if (day.ms > 0) day.money / day.ms else 0.0
            val h = rate / HOUR
            b = if (day.rest) b.copy(
                restMs = b.restMs + day.regular, rest175Ms = b.rest175Ms + day.ot125, rest200Ms = b.rest200Ms + day.ot150,
                pay = b.pay + h * (day.regular * 1.5 + day.ot125 * 1.75 + day.ot150 * 2.0)
            ) else b.copy(
                regularMs = b.regularMs + day.regular, ot125Ms = b.ot125Ms + day.ot125, ot150Ms = b.ot150Ms + day.ot150,
                pay = b.pay + h * (day.regular + day.ot125 * 1.25 + day.ot150 * 1.5)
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
