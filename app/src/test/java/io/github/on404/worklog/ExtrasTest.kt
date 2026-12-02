package io.github.on404.worklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

class ExtrasTest {

    @Test fun israeliHolidays_matchTheCalendar() {
        val h2026 = IsraeliHolidays.holidays(2026)
        listOf(
            "2026-04-02", "2026-04-08",          // Pesach first and seventh day
            "2026-04-22",                        // Independence Day (5 Iyar, Wednesday)
            "2026-05-22",                        // Shavuot
            "2026-09-12", "2026-09-13",          // Rosh Hashana 5787
            "2026-09-21",                        // Yom Kippur
            "2026-09-26", "2026-10-03"           // Sukkot, Simchat Torah
        ).forEach { assertTrue(it, LocalDate.parse(it) in h2026) }
        assertEquals(9, h2026.size)
        val h2025 = IsraeliHolidays.holidays(2025)
        listOf("2025-04-13", "2025-04-19", "2025-05-01", "2025-06-02", "2025-09-23", "2025-09-24", "2025-10-02", "2025-10-07", "2025-10-14")
            .forEach { assertTrue(it, LocalDate.parse(it) in h2025) }
        assertFalse(IsraeliHolidays.isHoliday(LocalDate.parse("2026-12-02")))
    }

    @Test fun daysOff_lowerTheWeeklyGoal() {
        // Sun-Thu week of 6 Dec 2026, 42 h: one vacation day -> 4 work days -> 33h 36m
        val base = GoalSettings(42 * 60, 5, DayOfWeek.SUNDAY)
        val sun = LocalDate.of(2026, 12, 6)
        val full = computeWeek(emptyList(), base, sun.atTime(8, 0))
        assertEquals(42 * 3_600_000L, full.targetMillis)
        val off = base.copy(daysOff = mapOf(sun.plusDays(2) to DayOff.VACATION))
        val week = computeWeek(emptyList(), off, sun.atTime(8, 0))
        assertEquals((33 * 60 + 36) * 60_000L, week.targetMillis)
        assertEquals(4, week.workDaysInWeek)
        // a marked day itself is not a work day
        assertFalse(computeWeek(emptyList(), off, sun.plusDays(2).atTime(9, 0)).isWorkDayToday)
        // the month goal too
        val month = computeMonth(emptyList(), off, java.time.YearMonth.of(2026, 12), LocalDateTime.of(2026, 12, 1, 8, 0))
        val monthFull = computeMonth(emptyList(), base, java.time.YearMonth.of(2026, 12), LocalDateTime.of(2026, 12, 1, 8, 0))
        assertEquals(monthFull.targetMillis - 42 * 3_600_000L / 5, month.targetMillis)
    }

    @Test fun daysOff_encodeDecode() {
        val m = mapOf(LocalDate.of(2026, 12, 24) to DayOff.VACATION, LocalDate.of(2026, 1, 1) to DayOff.SICK)
        assertEquals(m, DayOff.decode(DayOff.encode(m)))
        assertEquals(emptyMap<LocalDate, DayOff>(), DayOff.decode("garbage;2026-13-01:V;2026-01-02:Q"))
    }

    @Test fun overlap_detection() {
        val h = 3_600_000L
        val t = LocalDateTime.of(2026, 11, 10, 9, 0).toEpochMillis()
        val list = listOf(WorkSession(1, t, t + 8 * h), WorkSession(2, t + 9 * h, null), WorkSession(3, null, t + 10 * h))
        assertEquals(listOf(1L), list.overlapping(WorkSession(9, t + 3 * h, t + 4 * h), now = t + 20 * h).map { it.id })
        assertTrue(list.overlapping(WorkSession(9, t + 8 * h, t + 8 * h + 1), now = t + 20 * h).isEmpty())   // touching is fine
        assertTrue(list.overlapping(list[0], now = t + 20 * h).isEmpty())                                     // not with itself
    }

    @Test fun earnings_byJobRate() {
        val h = 3_600_000L
        val p = Profile(hourlyRate = 50.0, jobs = listOf(Job(2, "Night", 80.0)))
        val list = listOf(WorkSession(1, 0, 8 * h), WorkSession(2, 10 * h, 12 * h, job = 2), WorkSession(3, null, 5 * h))
        assertEquals(8 * 50.0 + 2 * 80.0, earnings(list, p, now = 20 * h), 0.001)
    }
}
