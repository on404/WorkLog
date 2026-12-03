package io.github.on404.worklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

class PayTaxTest {
    private val hour = 3_600_000L
    private val settings = GoalSettings(weeklyTargetMinutes = 42 * 60, workDaysPerWeek = 5, weekStart = DayOfWeek.SUNDAY)
    private val later = LocalDate.of(2027, 1, 1).atStartOfDay().toEpochMillis()

    private fun entry(day: LocalDate, from: Double, hours: Double, job: Int = 0) = WorkSession(
        0, day.atStartOfDay().toEpochMillis() + (from * hour).toLong(),
        day.atStartOfDay().toEpochMillis() + ((from + hours) * hour).toLong(), job = job
    )

    @Test fun tax2026_bracketsAndCredits() {
        // 180,000 a year: 8,412 + 5,124 + 11,856 = 25,392 before credits; 2.25 points = 6,534
        assertEquals(25_392.0, IsraelTax.grossTax(2026, 180_000.0), 0.5)
        assertEquals(18_858.0, IsraelTax.tax(2026, 180_000.0, 2.25, 0.0), 0.5)
        // the wider 20% bracket of 2026 costs less tax than 2025 on the same salary
        assertTrue(IsraelTax.grossTax(2026, 250_000.0) < IsraelTax.grossTax(2025, 250_000.0))
        // donations: 35% back, only above the small minimum
        assertEquals(18_858.0 - 350.0, IsraelTax.tax(2026, 180_000.0, 2.25, 1_000.0), 0.5)
        assertEquals(18_858.0, IsraelTax.tax(2026, 180_000.0, 2.25, 100.0), 0.5)
        // low income: credits wipe the tax out
        assertEquals(0.0, IsraelTax.tax(2026, 60_000.0, 2.25, 0.0), 0.0)
        assertEquals(LocalDate.of(2026, 12, 31), IsraelTax.deadline(2020))
    }

    @Test fun payslipText_isRead() {
        val text = """
            תלוש שכר לחודש 11/2026
            שכר בסיס 12,000.00
            ברוטו למס 12,450.50
            מס הכנסה 1,034.20
            נקודות זיכוי 2.25
        """.trimIndent()
        val f = PayslipReader.read(text)
        assertEquals(2026, f.year)
        assertEquals(11, f.month)
        assertEquals(12_450.5, f.gross!!, 0.001)
        assertEquals(1_034.2, f.tax!!, 0.001)
        assertEquals(2.25, f.points!!, 0.001)
        assertNull(PayslipReader.read("nothing useful here").gross)
    }

    @Test fun overtime_125_then_150() {
        // Sunday 1 Nov 2026: 11.6 hours = 8.6 regular + 2 at 125% + 1 at 150%
        val day = LocalDate.of(2026, 11, 1)
        val p = Profile(hourlyRate = 100.0)
        val b = PayCalc.forMonth(listOf(entry(day, 8.0, 11.6)), settings, p, YearMonth.of(2026, 11), later)
        assertEquals((8.6 * hour).toLong(), b.regularMs)
        assertEquals(2 * hour, b.ot125Ms)
        assertEquals(1 * hour, b.ot150Ms)
        assertEquals(860.0 + 250.0 + 150.0, b.pay, 0.5)
    }

    @Test fun shortDay_andWeeklyLimit() {
        // Thursday (the last work day of a Sun–Thu week) is one hour shorter: overtime after 7.6 h
        val thu = LocalDate.of(2026, 11, 5)
        val b = PayCalc.forMonth(listOf(entry(thu, 8.0, 8.6)), settings, Profile(), YearMonth.of(2026, 11), later)
        assertEquals((7.6 * hour).toLong(), b.regularMs)
        assertEquals(1 * hour, b.ot125Ms)
    }

    @Test fun restDay_150_andPartTimeExtraHours() {
        // Saturday: every hour 150%
        val sat = LocalDate.of(2026, 11, 7)
        val p = Profile(hourlyRate = 100.0)
        val b = PayCalc.forMonth(listOf(entry(sat, 9.0, 4.0)), settings, p, YearMonth.of(2026, 11), later)
        assertEquals(4 * hour, b.restMs)
        assertEquals(600.0, b.pay, 0.5)
        // 50% job (21 h a week) working 30 h in a week: 9 extra hours at 100%, no overtime
        val week = (1..5).map { entry(LocalDate.of(2026, 11, it), 8.0, 6.0) }
        val half = PayCalc.forMonth(week, settings, Profile(jobScope = 50), YearMonth.of(2026, 11), later)
        assertEquals(9 * hour, half.extraMs)
        assertEquals(0L, half.overtimeMs)
    }

    @Test fun leaveBalance_growsAndUses() {
        val s = settings.copy(daysOff = mapOf(LocalDate.of(2026, 3, 10) to DayOff.VACATION, LocalDate.of(2026, 4, 2) to DayOff.SICK))
        val p = Profile(vacationPerYear = 12.0, leaveFrom = "2026-01-01", vacationStart = 5.0, sickStart = 10.0)
        val b = Leave.balance(s, p, LocalDate.of(2026, 7, 2))!!
        assertEquals(5.0 + 6.0 - 1, b.vacation, 0.1)
        assertEquals(10.0 + 9.0 - 1, b.sick, 0.1)
        assertNull(Leave.balance(s, Profile(), LocalDate.of(2026, 7, 2)))
    }

    @Test fun import_csv_ownReportAndHebrew() {
        val csv = "Date,Check in,Check out,Hours\n01/11/2026,08:00,16:30,8:30\n02/11/2026,22:00,06:00,8:00\nTotal,,,16:30\n"
        val r = Importer.fromRows(Importer.csvRows(csv))
        assertEquals(2, r.sessions.size)
        assertEquals(1, r.skipped)
        assertEquals(8 * hour, r.sessions[1].duration(later))                  // past midnight
        val he = Importer.fromRows(Importer.csvRows("תאריך;כניסה;יציאה\n2026-11-03;9:15;17:45\n"))
        assertEquals(LocalTime.of(9, 15), he.sessions.single().checkIn!!.toLocalDateTime().toLocalTime())
        assertNotNull(Importer.parseDate("46000"))                              // an Excel day number
        assertEquals(LocalTime.of(12, 0), Importer.parseTime("0.5"))
        assertEquals(LocalTime.of(13, 5), Importer.parseTime("1:05 PM"))
    }

    @Test fun monthlySalary_overtimeAndGlobal() {
        // 18,200 a month at full time: one hour is worth 18,200 ÷ 182 = 100
        val day = LocalDate.of(2026, 11, 1)
        val p = Profile(monthly = true, monthlySalary = 18_200.0)
        assertEquals(100.0, p.hourValue, 0.001)
        val month = YearMonth.of(2026, 11)
        // 11.6 h: 2 h at 125% + 1 h at 150% = 400 on top of the salary
        val b = PayCalc.forMonth(listOf(entry(day, 8.0, 11.6)), settings, p, month, later)
        assertEquals(400.0, b.overtimeValue, 0.5)
        assertEquals(18_600.0, b.pay, 0.5)
        // a global payment of 300 replaces the overtime pay; the hours are worth 100 more
        val g = PayCalc.forMonth(listOf(entry(day, 8.0, 11.6)), settings, p.copy(globalOvertime = 300.0), month, later)
        assertEquals(18_500.0, g.pay, 0.5)
        assertEquals(100.0, g.globalShortfall, 0.5)
        assertEquals(2.4, g.globalHours, 0.01)
        // a global that covers everything: no shortfall
        assertEquals(0.0, PayCalc.forMonth(listOf(entry(day, 8.0, 11.6)), settings, p.copy(globalOvertime = 1_000.0), month, later).globalShortfall, 0.0)
        // the fixed salary doesn't depend on hours; half-time: the hour value doubles per hour of scope
        assertEquals(18_200.0, PayCalc.forMonth(emptyList(), settings, p, month, later).pay, 0.5)
        assertEquals(200.0, p.copy(jobScope = 50).hourValue, 0.001)
    }
}
