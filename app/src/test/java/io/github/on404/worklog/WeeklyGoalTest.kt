package io.github.on404.worklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

class WeeklyGoalTest {

    private val min = 60_000L
    private val hour = 60 * min

    // Week of Sun 29 Nov 2026 .. Sat 5 Dec 2026
    private fun day(d: Int) = LocalDate.of(2026, 11, 29).plusDays(d.toLong())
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
        val sessions = listOf(work(0, 8, 16))                         // Sunday 29 Nov
        val s = computeWeek(sessions, monday5, day(1).atTime(8, 0))   // Monday 30 Nov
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

    @Test fun defaultWeekStart_byLocale() {
        assertEquals(DayOfWeek.SUNDAY, defaultWeekStart(Locale("he", "IL")))
        assertEquals(DayOfWeek.SUNDAY, defaultWeekStart(Locale("en", "IL")))
        assertEquals(DayOfWeek.MONDAY, defaultWeekStart(Locale.UK))
    }
}
