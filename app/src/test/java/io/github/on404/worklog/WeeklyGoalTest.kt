package io.github.on404.worklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.util.Locale

class WeeklyGoalTest {

    private val min = 60_000L
    private val hour = 60 * min

    // A week fully inside one month: Sun 8 Nov 2026 .. Sat 14 Nov 2026
    private fun day(d: Int) = LocalDate.of(2026, 11, 8).plusDays(d.toLong())
    private fun work(d: Int, fromH: Int, toH: Int, id: Long = d * 10L + fromH) =
        WorkSession(id, day(d).atTime(fromH, 0).toEpochMillis(), day(d).atTime(toH, 0).toEpochMillis())

    private val israel5 = GoalSettings(42 * 60, 5, DayOfWeek.SUNDAY)   // Sun-Thu
    private val israel6 = GoalSettings(42 * 60, 6, DayOfWeek.SUNDAY)   // Sun-Fri
    private val monday5 = GoalSettings(42 * 60, 5, DayOfWeek.MONDAY)   // Mon-Fri

    @Test fun workDays_fromWeekStart() {
        assertEquals(listOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY), israel5.workDays)
        assertEquals(DayOfWeek.FRIDAY, israel6.workDays.last())
        assertEquals(DayOfWeek.FRIDAY, monday5.workDays.last())
    }

    @Test fun firstDay_goalIsWeekDividedByDays() {
        val s = computeWeek(emptyList(), israel5, day(0).atTime(8, 0))
        assertEquals(8 * hour + 24 * min, s.todayTargetMillis)       // 42h / 5 = 8h24m
        assertEquals(s.todayTargetMillis, s.todayLeftMillis)
        assertEquals(4, s.workDaysAfterToday.size)
        val six = computeWeek(emptyList(), israel6, day(0).atTime(8, 0))
        assertEquals(7 * hour, six.todayTargetMillis)                // 42h / 6 = 7h
    }

    @Test fun weekGoalReachedBeforeToday_isNotADayOff() {
        // Sun–Wed 11 h = 44 h: nothing left for Thursday
        val week = (0..3).map { work(it, 7, 18) }
        val s = computeWeek(week + work(4, 8, 10), israel5, day(4).atTime(12, 0))
        assertTrue(s.isWorkDayToday)
        assertTrue(s.weekDoneBeforeToday)
        assertFalse(s.todayReached)
        assertFalse(computeWeek(week, israel5, day(3).atTime(19, 0)).weekDoneBeforeToday)   // reached today
        assertFalse(computeWeek(week, israel5, day(5).atTime(12, 0)).weekDoneBeforeToday)   // Friday: a day off
    }

    @Test fun behindSchedule_raisesTodaysGoal() {
        // Sun 7h, Mon 7h -> 28h left over Tue, Wed, Thu
        val sessions = listOf(work(0, 8, 15), work(1, 8, 15))
        val s = computeWeek(sessions, israel5, day(2).atTime(7, 0))
        assertEquals(14 * hour, s.workedBeforeTodayMillis)
        assertEquals(28 * hour / 3, s.todayTargetMillis)             // 9h20m
        assertEquals(listOf(day(3), day(4)), s.workDaysAfterToday)
    }

    @Test fun todayGoal_staysFixedWhileWorking_andIsReached() {
        val sessions = listOf(work(0, 8, 17), WorkSession(99, day(1).atTime(8, 0).toEpochMillis(), null))
        val early = computeWeek(sessions, israel5, day(1).atTime(10, 0))
        val late = computeWeek(sessions, israel5, day(1).atTime(17, 30))
        assertEquals(early.todayTargetMillis, late.todayTargetMillis)
        assertEquals(33 * hour / 4, early.todayTargetMillis)          // (42-9)/4 = 8h15m
        assertFalse(early.todayReached)
        assertEquals(6 * hour + 15 * min, early.todayLeftMillis)
        assertTrue(late.todayReached)
        assertEquals(0L, late.todayLeftMillis)
    }

    @Test fun ifYouStopNow_spreadsRestOverRemainingDays() {
        // Sun 8h; now Mon 12:00 after 4h -> 30h left over Tue, Wed, Thu = 10h/day
        val sessions = listOf(work(0, 8, 16), work(1, 8, 12))
        val s = computeWeek(sessions, israel5, day(1).atTime(12, 0))
        assertEquals(30 * hour, s.weekLeftMillis)
        assertEquals(10 * hour, s.perDayAfterTodayMillis)
    }

    @Test fun lastWorkDay_noDaysAfter() {
        val sessions = (0..3).map { work(it, 8, 16) }                // 32h
        val s = computeWeek(sessions, israel5, day(4).atTime(9, 0))
        assertEquals(10 * hour, s.todayTargetMillis)
        assertTrue(s.workDaysAfterToday.isEmpty())
        assertEquals(0L, s.perDayAfterTodayMillis)
    }

    @Test fun dayOff_hasNoGoal_butWorkStillCounts() {
        val sessions = (0..4).map { work(it, 8, 16) } + work(6, 9, 12) // 40h + 3h on Saturday
        val s = computeWeek(sessions, israel5, day(6).atTime(13, 0))
        assertFalse(s.isWorkDayToday)
        assertEquals(0L, s.todayTargetMillis)
        assertFalse(s.todayReached)
        assertTrue(s.weekReached)
        assertEquals(hour, s.extraMillis)
    }

    @Test fun mondayWeek_sundayBelongsToPreviousWeek() {
        val sessions = listOf(work(0, 8, 16))                         // Sunday 8 Nov
        val s = computeWeek(sessions, monday5, day(1).atTime(8, 0))   // Monday 9 Nov
        assertEquals(day(1), s.weekStart)
        assertEquals(0L, s.workedMillis)
    }

    @Test fun incompleteEntries_notCounted() {
        val sessions = listOf(WorkSession(1, null, day(0).atTime(17, 0).toEpochMillis()))
        assertEquals(0L, computeWeek(sessions, israel5, day(1).atTime(8, 0)).workedMillis)
    }

    @Test fun goals_roundedUpToWholeMinutes() {
        // Sunday: 41h59m30s worked -> 30s left over Mon-Thu = 7.5s a day -> goal rounds up to 1 minute
        val start = day(0).atTime(0, 0).toEpochMillis()
        val sessions = listOf(WorkSession(1, start, start + 42 * hour - 30_000))
        val s = computeWeek(sessions, israel5, day(1).atTime(8, 0))
        assertEquals(min, s.todayTargetMillis)
        assertEquals(0L, s.perDayAfterTodayMillis % min)
        assertEquals("0h 01m", formatDurationUp(30_000))
        assertEquals("4h 27m", formatDurationUp(4 * hour + 26 * min + 45_000))
    }

    // ---------- the count restarts every month ----------

    private fun at(y: Int, m: Int, d: Int, h: Int) = LocalDate.of(y, m, d).atTime(h, 0)
    private fun workOn(date: LocalDate, fromH: Int, toH: Int) =
        WorkSession(date.toEpochDay() * 100 + fromH, date.atTime(fromH, 0).toEpochMillis(), date.atTime(toH, 0).toEpochMillis())

    @Test fun monthStartsOnMonday_goalIs42MinusOneDay() {
        // Mon 1 Jun 2026, Sun-Thu week: Sunday 31 May belongs to May -> Mon-Thu = 4 days
        val may31 = workOn(LocalDate.of(2026, 5, 31), 8, 17)
        val s = computeWeek(listOf(may31), israel5, at(2026, 6, 1, 8))
        assertEquals(LocalDate.of(2026, 6, 1), s.weekStart)
        assertEquals(4, s.workDaysInWeek)
        assertTrue(s.isPartial)
        assertEquals(42 * hour - (8 * hour + 24 * min), s.targetMillis)  // 33h36m
        assertEquals(0L, s.workedMillis)                                   // May hours not counted
        assertEquals(8 * hour + 24 * min, s.todayTargetMillis)
    }

    @Test fun monthEnd_shortWeek() {
        // Mon 30 Nov 2026, Sun-Thu week: only Sun 29 + Mon 30 are in November -> 2 days = 16h48m
        val s = computeWeek(listOf(workOn(LocalDate.of(2026, 11, 29), 8, 16)), israel5, at(2026, 11, 30, 9))
        assertEquals(LocalDate.of(2026, 11, 30), s.weekEnd)
        assertEquals(2, s.workDaysInWeek)
        assertEquals(16 * hour + 48 * min, s.targetMillis)
        assertEquals(8 * hour + 48 * min, s.todayTargetMillis)           // 16h48m - 8h worked Sunday
        assertTrue(s.workDaysAfterToday.isEmpty())
    }

    @Test fun newMonth_counterRestarts() {
        // Tue 1 Dec 2026 after working Sun 29 + Mon 30 Nov
        val nov = listOf(workOn(LocalDate.of(2026, 11, 29), 8, 16), workOn(LocalDate.of(2026, 11, 30), 8, 16))
        val sunThu = computeWeek(nov, israel5, at(2026, 12, 1, 9))
        assertEquals(0L, sunThu.workedMillis)
        assertEquals(3, sunThu.workDaysInWeek)                             // Tue, Wed, Thu
        assertEquals(25 * hour + 12 * min, sunThu.targetMillis)
        val monFri = computeWeek(nov, monday5, at(2026, 12, 1, 9))
        assertEquals(4, monFri.workDaysInWeek)                             // Tue-Fri
        assertEquals(33 * hour + 36 * min, monFri.targetMillis)
        assertEquals(LocalDate.of(2026, 12, 6), monFri.weekEnd)
    }

    @Test fun sixDayWeek_monthBoundary() {
        // Sun-Fri week; Thu 31 Dec 2026 -> Sun 27..Thu 31 = 5 of 6 days = 35h
        val s = computeWeek(emptyList(), israel6, at(2026, 12, 31, 9))
        assertEquals(5, s.workDaysInWeek)
        assertEquals(35 * hour, s.targetMillis)
        assertEquals(35 * hour, s.todayTargetMillis)                       // nothing worked yet, last day
    }

    @Test fun noWorkDaysLeftInMonth_zeroGoal() {
        // Sat 1 Aug 2026, Sun-Thu week: the only August day this week is Saturday
        val s = computeWeek(emptyList(), israel5, at(2026, 8, 1, 10))
        assertEquals(0, s.workDaysInWeek)
        assertEquals(0L, s.targetMillis)
        assertEquals(0L, s.todayTargetMillis)
        assertFalse(s.isWorkDayToday)
    }

    // ---------- monthly goal ----------

    @Test fun monthGoal_workDaysTimesDailyShare() {
        val dec = YearMonth.of(2026, 12)
        val now = at(2026, 12, 1, 9)
        assertEquals(23, computeMonth(emptyList(), israel5, dec, now).workDaysInMonth)      // Sun-Thu
        assertEquals(193 * hour + 12 * min, computeMonth(emptyList(), israel5, dec, now).targetMillis)
        assertEquals(23, computeMonth(emptyList(), monday5, dec, now).workDaysInMonth)      // Mon-Fri
        val six = computeMonth(emptyList(), israel6, dec, now)
        assertEquals(27, six.workDaysInMonth)                                              // Sun-Fri
        assertEquals(189 * hour, six.targetMillis)                                         // 27 x 7h
    }

    @Test fun monthGoal_equalsSumOfWeeklyGoals() {
        for (settings in listOf(israel5, israel6, monday5)) {
            val month = YearMonth.of(2026, 12)
            var sum = 0L
            var d = month.atDay(1)
            while (YearMonth.from(d) == month) {
                val w = computeWeek(emptyList(), settings, d.atTime(9, 0))
                sum += w.targetMillis
                d = w.weekEnd.plusDays(1)
            }
            assertEquals(computeMonth(emptyList(), settings, month, at(2026, 12, 1, 9)).targetMillis, sum)
        }
    }

    @Test fun monthProgress_currentMonth() {
        // 1 Dec: 4h worked today; 22 Sun-Thu days after today
        val sessions = listOf(workOn(LocalDate.of(2026, 12, 1), 8, 12), workOn(LocalDate.of(2026, 11, 30), 8, 16))
        val m = computeMonth(sessions, israel5, YearMonth.of(2026, 12), at(2026, 12, 1, 13))
        assertTrue(m.isCurrentMonth)
        assertEquals(4 * hour, m.workedMillis)                                              // November not counted
        assertEquals(189 * hour + 12 * min, m.leftMillis)
        assertEquals(22, m.workDaysAfterToday)
        assertEquals(0L, m.perDayAfterTodayMillis % min)
        assertTrue(m.perDayAfterTodayMillis * 22 >= m.leftMillis)
    }

    @Test fun monthProgress_pastMonth() {
        val sessions = (8..12).map { workOn(LocalDate.of(2026, 11, it), 8, 18) }              // 5 x 10h
        val m = computeMonth(sessions, israel5, YearMonth.of(2026, 11), at(2026, 12, 1, 9))
        assertTrue(m.isPastMonth)
        assertEquals(22, m.workDaysInMonth)
        assertEquals(50 * hour, m.workedMillis)
        assertEquals(0, m.workDaysAfterToday)
        assertFalse(m.reached)
    }

    @Test fun dailyTotals_andDailyShare() {
        val sessions = listOf(work(0, 8, 12), work(0, 13, 17), work(1, 9, 10),
            WorkSession(5, null, day(2).atTime(17, 0).toEpochMillis()))
        val totals = dailyTotals(sessions, day(3).atTime(9, 0))
        assertEquals(8 * hour, totals[day(0)])
        assertEquals(hour, totals[day(1)])
        assertEquals(null, totals[day(2)])                              // check-out only: not counted
        assertEquals(8 * hour + 24 * min, israel5.dailyShareMillis)
        assertEquals(7 * hour, israel6.dailyShareMillis)
    }

    @Test fun defaultWeekStart_byLocale() {
        assertEquals(DayOfWeek.SUNDAY, defaultWeekStart(Locale("he", "IL")))
        assertEquals(DayOfWeek.SUNDAY, defaultWeekStart(Locale("en", "IL")))
        assertEquals(DayOfWeek.MONDAY, defaultWeekStart(Locale.UK))
    }
}
