package io.github.on404.worklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Pure logic tests: run on the computer, no phone needed. */
class WorkSessionTest {

    private fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 11, day, h, m).toEpochMillis()
    private val hour = 3_600_000L

    @Test fun completeSession_duration() {
        val s = WorkSession(1, at(2, 8), at(2, 17, 30))
        assertTrue(s.isComplete)
        assertEquals(9 * hour + 30 * 60_000, s.duration())
    }

    @Test fun nightShift_crossesMidnight_belongsToCheckInDay() {
        val s = WorkSession(1, at(2, 22), at(3, 6))
        assertEquals(8 * hour, s.duration())
        assertEquals(2, s.time.toLocalDate().dayOfMonth)
    }

    @Test fun checkOutOnly_hasNoDuration_andUsesCheckOutDay() {
        val s = WorkSession(1, null, at(4, 17))
        assertTrue(s.hasOnlyCheckOut)
        assertEquals(0L, s.duration())
        assertEquals(4, s.time.toLocalDate().dayOfMonth)
    }

    @Test fun activeOnlyWithin24Hours() {
        val s = WorkSession(1, at(5, 8), null)
        assertTrue(s.isActive(now = at(5, 12)))
        assertFalse(s.isActive(now = at(6, 9)))          // forgot to check out yesterday
        assertFalse(s.isActive(now = at(5, 7)))           // check-in in the future
        assertFalse(WorkSession(2, at(5, 8), at(5, 9)).isActive(now = at(5, 10)))
    }

    @Test fun activeSession_picksNewestOpen() {
        val list = listOf(
            WorkSession(1, at(5, 8), at(5, 12)),
            WorkSession(2, at(5, 13), null),
            WorkSession(3, at(1, 8), null) // old, missing check-out
        )
        assertEquals(2L, list.activeSession(now = at(5, 15))?.id)
        assertNull(list.activeSession(now = at(7, 15)))
    }

    @Test fun summary_countsDaysOnce_andSkipsIncomplete() {
        val list = listOf(
            WorkSession(1, at(2, 8), at(2, 12)),   // day 2, morning
            WorkSession(2, at(2, 13), at(2, 17)),  // day 2, afternoon
            WorkSession(3, at(3, 9), at(3, 17)),   // day 3
            WorkSession(4, at(4, 9), null),        // check-in only
            WorkSession(5, null, at(5, 17))        // check-out only
        )
        val sum = list.summarize()
        assertEquals(2, sum.workDays)
        assertEquals(16 * hour, sum.totalMillis)
        assertEquals(2, sum.incomplete)
    }

    @Test fun emptyMonth_summary() {
        val sum = emptyList<WorkSession>().summarize()
        assertEquals(0, sum.workDays)
        assertEquals(0L, sum.totalMillis)
    }

    @Test fun formatting() {
        assertEquals("8h 05m", formatDuration(8 * hour + 5 * 60_000))
        assertEquals("0h 00m", formatDuration(-5))
        assertEquals("181h 11m", formatDuration(181 * hour + 11 * 60_000))
        assertEquals("03:12:45", formatStopwatch(3 * hour + 12 * 60_000 + 45_000))
        assertEquals("8.25", formatDecimalHours(8 * hour + 15 * 60_000))
    }
}
