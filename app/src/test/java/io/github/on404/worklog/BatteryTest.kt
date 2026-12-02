package io.github.on404.worklog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Battery savings: how often the screen and the widgets update. */
class BatteryTest {

    @Test fun ticker_everySecond_onlyWhileTheTimerIsShown() {
        val now = LocalDateTime.of(2026, 12, 2, 9, 15, 42).toEpochMillis() + 250
        val second = Ticks.nextDelay(now, secondsShown = true)
        assertTrue(second in 700..800)                              // just after the next whole second
        val minute = Ticks.nextDelay(now, secondsShown = false)
        assertTrue(minute in 17_700..17_800)                       // just after 09:16:00
        assertEquals(0L, LocalDateTime.of(2026, 12, 2, 9, 16).toEpochMillis() / 60_000 - (now + minute) / 60_000)
    }

    @Test fun widgets_refresh_every15Minutes_atWork_elseAfterMidnight() {
        val now = LocalDateTime.of(2026, 12, 2, 10, 0)
        assertEquals(LocalDateTime.of(2026, 12, 2, 10, 15).toEpochMillis(), WidgetRefresh.nextAt(now, atWork = true))
        assertEquals(LocalDateTime.of(2026, 12, 3, 0, 1).toEpochMillis(), WidgetRefresh.nextAt(now, atWork = false))
        // late in the evening at work: the new day comes first
        val late = LocalDateTime.of(2026, 12, 2, 23, 55)
        assertEquals(LocalDateTime.of(2026, 12, 3, 0, 1).toEpochMillis(), WidgetRefresh.nextAt(late, atWork = true))
    }
}
