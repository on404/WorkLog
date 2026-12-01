package io.github.on404.worklog

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.pressBack
import androidx.test.espresso.action.ViewActions.swipeLeft
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.hamcrest.CoreMatchers.containsString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth

/** Runs on a real Android emulator in GitHub Actions. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class WorkLogDeviceTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store get() = WorkStore(ctx)
    private val hour = 3_600_000L

    @Before fun clearData() {
        ctx.getSharedPreferences("work_log", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSystemService(NotificationManager::class.java).cancelAll()
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(ctx.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ---------- storage ----------

    @Test fun a1_checkInOut_multipleSessionsSameDay() {
        val now = System.currentTimeMillis()
        store.checkIn(now - 6 * hour)
        assertNotNull(store.activeSession())
        store.checkOut(now - 4 * hour)
        assertNull(store.activeSession())
        store.checkIn(now - 3 * hour)
        store.checkOut(now - hour)
        val all = store.all()
        assertEquals(2, all.size)
        assertTrue(all.all { it.isComplete })
        assertEquals(4 * hour, all.sumOf { it.duration() })
    }

    @Test fun a2_checkInOnly_thenCheckOutOnly_areJoined() {
        val base = LocalDateTime.now().minusDays(2).withHour(9).withMinute(0).toEpochMillis()
        assertFalse(store.addCheckInOnly(base))
        assertTrue(store.addCheckOutOnly(base + 8 * hour))
        val all = store.all()
        assertEquals(1, all.size)
        assertEquals(8 * hour, all[0].duration())
    }

    @Test fun a3_checkOutOnly_thenCheckInOnly_areJoined() {
        val base = LocalDateTime.now().minusDays(3).withHour(9).withMinute(0).toEpochMillis()
        assertFalse(store.addCheckOutOnly(base + 8 * hour)) // no open check-in -> stands alone
        assertTrue(store.all().single().hasOnlyCheckOut)
        assertTrue(store.addCheckInOnly(base))
        assertTrue(store.all().single().isComplete)
    }

    @Test fun a4_checkOutOnly_isNotJoinedToOldCheckIn() {
        val old = System.currentTimeMillis() - 30 * hour
        store.addCheckInOnly(old)
        assertFalse(store.addCheckOutOnly(System.currentTimeMillis() - hour))
        assertEquals(2, store.all().size)
    }

    @Test fun a5_corruptData_doesNotCrash_andIsBackedUp() {
        val prefs = ctx.getSharedPreferences("work_log", Context.MODE_PRIVATE)
        prefs.edit().putString("sessions", "{not json").commit()
        assertTrue(store.all().isEmpty())
        assertEquals("{not json", prefs.getString("sessions_corrupt_backup", null))
    }

    @Test fun a6_deleteAndUpdate() {
        val s = store.checkIn(System.currentTimeMillis() - 2 * hour)
        store.update(s.copy(checkOut = System.currentTimeMillis()))
        assertTrue(store.all().single().isComplete)
        store.delete(s.id)
        assertTrue(store.all().isEmpty())
    }

    // ---------- PDF ----------

    @Test fun b1_pdf_isValid_andMultiPage() {
        val month = YearMonth.of(2026, 10)
        val list = (1..31).flatMap { d ->
            val day = month.atDay(d)
            listOf(
                WorkSession(d * 10L, day.atTime(8, 0).toEpochMillis(), day.atTime(12, 0).toEpochMillis()),
                WorkSession(d * 10L + 1, day.atTime(13, 0).toEpochMillis(), day.atTime(17, 0).toEpochMillis())
            )
        } + WorkSession(999, null, month.atDay(5).atTime(18, 0).toEpochMillis())

        val file = File(ctx.cacheDir, "test_report.pdf")
        file.outputStream().use { PdfReportGenerator.write(month, list, it) }
        assertEquals("%PDF", file.readBytes().copyOfRange(0, 4).decodeToString())
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r -> assertTrue("expected several pages", r.pageCount >= 3) }
        }
    }

    @Test fun b2_pdf_emptyMonth_stillValid() {
        val file = File(ctx.cacheDir, "empty_report.pdf")
        file.outputStream().use { PdfReportGenerator.write(YearMonth.of(2026, 1), emptyList(), it) }
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r -> assertEquals(1, r.pageCount) }
        }
    }

    @Test fun b3_export_toDownloads_twice() {
        val month = YearMonth.of(2026, 9)
        val day = month.atDay(1)
        val list = listOf(WorkSession(1, day.atTime(8, 0).toEpochMillis(), day.atTime(16, 0).toEpochMillis()))
        repeat(2) {
            val uri = ReportExporter.export(ctx, month, list)
            ctx.contentResolver.openInputStream(uri)!!.use { input ->
                val head = ByteArray(4).also { b -> input.read(b) }
                assertEquals("%PDF", String(head))
            }
        }
    }

    // ---------- UI ----------

    @Test fun c1_ui_checkInAndOutTwice() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.mainButton)).check(matches(withText("CHECK IN")))
            onView(withId(R.id.mainButton)).perform(click(pressBack()))
            onView(withId(R.id.mainButton)).check(matches(withText("CHECK OUT")))
            onView(withId(R.id.statusText)).check(matches(withText(containsString("Checked in at"))))
            onView(withId(R.id.mainButton)).perform(click(pressBack()))
            onView(withId(R.id.statusText)).check(matches(withText(containsString("1 session today"))))
            // Second session on the same day
            onView(withId(R.id.mainButton)).perform(click(pressBack()))
            onView(withId(R.id.mainButton)).check(matches(withText("CHECK OUT")))
            onView(withId(R.id.mainButton)).perform(click(pressBack()))
            onView(withId(R.id.statusText)).check(matches(withText(containsString("2 sessions today"))))
        }
        assertEquals(2, store.all().size)
    }

    @Test fun c2_ui_survivesRotationAndRecreate() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            onView(withId(R.id.mainButton)).perform(click(pressBack()))
            onView(withId(R.id.mainButton)).check(matches(withText("CHECK OUT")))
            sc.recreate()
            onView(withId(R.id.mainButton)).check(matches(withText("CHECK OUT")))
        }
    }

    // ---------- weekly goal + notification ----------

    @Test fun d1_notification_whenTodaysGoalIsPassed() {
        val now = LocalDateTime.now()
        assumeTrue(now.toLocalTime().isAfter(LocalTime.of(0, 30)))       // session must start today
        // 1h a week over 6 days starting today -> today's goal is 10 minutes
        SettingsStore(ctx).save(GoalSettings(60, 6, now.dayOfWeek, true))
        store.checkIn(System.currentTimeMillis() - 20 * 60_000)
        GoalScheduler.reschedule(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        var shown = false
        repeat(20) { if (!shown) { shown = nm.activeNotifications.any { it.id == GoalNotifier.NOTIFICATION_ID }; if (!shown) Thread.sleep(100) } }
        assertTrue("goal notification should be shown", shown)
        // privacy: the lock-screen version must not contain the hours
        val posted = nm.activeNotifications.first { it.id == GoalNotifier.NOTIFICATION_ID }.notification
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertNotNull(posted.publicVersion)
        assertNull(posted.publicVersion.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
        assertTrue(SettingsStore(ctx).wasGoalNotified(now.toLocalDate()))
        // only once a day
        nm.cancelAll()
        GoalScheduler.reschedule(ctx)
        Thread.sleep(500)
        assertFalse(nm.activeNotifications.any { it.id == GoalNotifier.NOTIFICATION_ID })
    }

    @Test fun d2_alarm_setForWhenGoalWillBeReached() {
        val now = LocalDateTime.now()
        assumeTrue(now.toLocalTime().isAfter(LocalTime.of(1, 30)))
        SettingsStore(ctx).save(GoalSettings(42 * 60, 6, now.dayOfWeek, true))  // today's goal 7h
        val start = System.currentTimeMillis() - hour
        store.checkIn(start)
        val at = GoalScheduler.reschedule(ctx)
        assertNotNull(at)
        assertTrue(kotlin.math.abs(at!! - (start + 7 * hour)) < 60_000)
        store.checkOut()
        assertNull(GoalScheduler.reschedule(ctx))                          // not at work -> no alarm
    }

    @Test fun d3_noAlarm_whenNotificationsOff() {
        SettingsStore(ctx).save(GoalSettings(42 * 60, 6, LocalDateTime.now().dayOfWeek, false))
        store.checkIn(System.currentTimeMillis() - hour)
        assertNull(GoalScheduler.reschedule(ctx))
    }

    @Test fun d4_ui_settingsChangeWeek() {
        SettingsStore(ctx).save(GoalSettings(42 * 60, 6, LocalDateTime.now().dayOfWeek, true))
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.todayGoalValue)).check(matches(withText("7h 00m")))
        }
    }

    // ---------- full-screen pages ----------

    /** Swipes settle over a few frames: retry the check for up to 3 seconds. */
    private fun waitUntilDisplayed(id: Int) {
        var last: Throwable? = null
        repeat(30) {
            try {
                onView(withId(id)).check(matches(isDisplayed()))
                return
            } catch (e: Throwable) {
                last = e
                Thread.sleep(100)
            }
        }
        throw last!!
    }

    @Test fun e1_ui_swipeThroughPages_backReturnsToMain() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitUntilDisplayed(R.id.mainButton)
            onView(withId(R.id.pager)).perform(swipeLeft())
            waitUntilDisplayed(R.id.weekTitle)
            onView(withId(R.id.pager)).perform(swipeLeft())
            waitUntilDisplayed(R.id.downloadButton)
            onView(withId(R.id.pager)).perform(swipeLeft())
            waitUntilDisplayed(R.id.entriesTitle)
            Espresso.pressBack()                       // back goes to the check-in page
            waitUntilDisplayed(R.id.mainButton)
        }
    }

    // ---------- demo data left on the device for screenshots (runs last) ----------

    @Test fun z_seedDemoDataAndExportLastMonth() {
        val prev = YearMonth.now().minusMonths(1)
        var d = prev.atDay(1)
        while (d.month == prev.month) {
            if (d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY) {
                val m = (d.dayOfMonth * 7) % 40
                if (d.dayOfMonth % 3 == 0) {
                    store.addFull(d.atTime(8, m).toEpochMillis(), d.atTime(12, 5).toEpochMillis())
                    store.addFull(d.atTime(12, 50).toEpochMillis(), d.atTime(17, m).toEpochMillis())
                } else {
                    store.addFull(d.atTime(8, m).toEpochMillis(), d.atTime(17, (m + 13) % 60).toEpochMillis())
                }
            }
            d = d.plusDays(1)
        }
        store.addCheckOutOnly(prev.atDay(18).atTime(18, 30).toEpochMillis())

        val now = System.currentTimeMillis()
        store.addFull(now - 5 * hour, now - 3 * hour)
        store.checkIn(now - 2 * hour)

        ReportExporter.export(ctx, prev, store.sessionsIn(prev))
    }
}
