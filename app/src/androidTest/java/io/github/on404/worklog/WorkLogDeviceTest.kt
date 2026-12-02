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

    // ---------- home-screen widgets ----------

    /** Inflates a widget the way a launcher does (fails on anything not allowed in a widget) and draws it. */
    private fun drawWidget(cls: Class<*>, widthDp: Int, heightDp: Int): android.graphics.Bitmap {
        val data = WidgetUpdater.Data(ctx, LocalDateTime.now())
        val views = WidgetUpdater.build(ctx, cls, data, widthDp, heightDp)
        val density = ctx.resources.displayMetrics.density
        val w = (widthDp * density).toInt()
        val h = (heightDp * density).toInt()
        var bitmap: android.graphics.Bitmap? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val host = android.widget.FrameLayout(ctx)
            val v = views.apply(ctx, host)
            v.measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            val b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(b))
            bitmap = b
        }
        return bitmap!!
    }

    /** Draws a widget at several sizes on one sheet (with the size written above each) and saves it. */
    private fun renderSheet(cls: Class<*>, sizes: List<Pair<Int, Int>>, name: String) {
        val density = ctx.resources.displayMetrics.density
        val pad = (8 * density).toInt()
        val label = (12 * density).toInt()
        // Each widget is drawn full size, then shrunk to half and the original freed straight away:
        // keeps memory low on the test phone (big sheets used to exhaust the CI machine).
        val shots = sizes.map { (w, h) ->
            val full = drawWidget(cls, w, h)
            val half = android.graphics.Bitmap.createScaledBitmap(full, full.width / 2, full.height / 2, true)
            full.recycle()
            Triple(w, h, half)
        }
        val sheetW = shots.sumOf { it.third.width } + pad * (shots.size + 1)
        val sheetH = shots.maxOf { it.third.height } + label + pad * 2
        val sheet = android.graphics.Bitmap.createBitmap(sheetW, sheetH, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(sheet)
        c.drawColor(android.graphics.Color.parseColor("#7C8DB5"))      // stand-in for a wallpaper
        val text = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE; textSize = 9 * density
        }
        var x = pad
        for ((w, h, b) in shots) {
            c.drawText("${w}x${h} dp", x.toFloat(), (pad + 9 * density), text)
            c.drawBitmap(b, x.toFloat(), (pad + label).toFloat(), null)
            x += b.width + pad
        }
        shots.forEach { it.third.recycle() }
        saveToDownloads(sheet, name)
        sheet.recycle()
    }

    private fun saveToDownloads(bitmap: android.graphics.Bitmap, name: String) {
        if (Build.VERSION.SDK_INT < 29) {
            // Android 6-9: the app's own folder (CI pulls it with adb)
            val dir = ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)!!.apply { mkdirs() }
            File(dir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            return
        }
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "$name.png")
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
        }
        val resolver = ctx.contentResolver
        resolver.delete(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME}=?", arrayOf("$name.png"))
        val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        resolver.openOutputStream(uri)!!.use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun seedWidgetData(activeNow: Boolean) {
        val now = System.currentTimeMillis()
        val today = LocalDateTime.now().toLocalDate()
        val yesterday = today.minusDays(1)
        if (YearMonth.from(yesterday) == YearMonth.from(today)) {
            store.addFull(yesterday.atTime(8, 5).toEpochMillis(), yesterday.atTime(16, 50).toEpochMillis())
        }
        store.addFull(now - 5 * hour, now - 3 * hour)
        if (activeNow) store.checkIn(now - 2 * hour)
    }

    // Smallest allowed, default and largest sizes (plus in-between) for every widget
    private val checkInSizes = listOf(110 to 40, 180 to 70, 300 to 90, 110 to 110, 170 to 170, 250 to 110, 400 to 400, 400 to 640)
    private val weekSizes = listOf(110 to 110, 170 to 110, 170 to 250, 250 to 110, 340 to 170, 340 to 340, 400 to 640)
    private val monthSizes = listOf(110 to 90, 250 to 110, 170 to 170, 340 to 250, 400 to 400, 400 to 640)
    private val entriesSizes = listOf(160 to 80, 250 to 110, 340 to 170, 400 to 400, 400 to 640)

    @Test fun f1_widgets_everySize_buildInflateAndRender() {
        seedWidgetData(activeNow = true)
        renderSheet(CheckInWidget::class.java, checkInSizes, "widget_sizes_checkin_working")
        renderSheet(WeekWidget::class.java, weekSizes, "widget_sizes_week")
        renderSheet(MonthWidget::class.java, monthSizes, "widget_sizes_month")
        renderSheet(EntriesWidget::class.java, entriesSizes, "widget_sizes_entries")
        store.checkOut()
        renderSheet(CheckInWidget::class.java, checkInSizes, "widget_sizes_checkin_off")
    }

    @Test fun f4_widgets_manyEntries_showMoreLine() {
        val now = System.currentTimeMillis()
        assumeTrue(LocalDateTime.now().toLocalTime().isAfter(LocalTime.of(3, 0)))
        repeat(7) { i -> store.addFull(now - (180 - i * 20) * 60_000L, now - (170 - i * 20) * 60_000L) }
        renderSheet(EntriesWidget::class.java, listOf(250 to 110, 340 to 170, 400 to 400), "widget_sizes_entries_many")
    }

    @Test fun f2_widget_button_checksInAndOut() {
        val receiver = WidgetActionReceiver()
        val toggle = android.content.Intent(ctx, WidgetActionReceiver::class.java)
            .setAction(WidgetActionReceiver.ACTION_TOGGLE)
        receiver.onReceive(ctx, toggle)
        assertNotNull(store.activeSession())
        receiver.onReceive(ctx, toggle)
        assertNull(store.activeSession())
        assertTrue(store.all().single().isComplete)
        // anything else is ignored
        receiver.onReceive(ctx, android.content.Intent("something.else"))
        assertEquals(1, store.all().size)
    }

    @Test fun f3_widget_opensRequestedPage() {
        val intent = android.content.Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_PAGE, MainActivity.PAGE_MONTH)
        ActivityScenario.launch<MainActivity>(intent).use {
            waitUntilDisplayed(R.id.downloadButton)
        }
        val bad = android.content.Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, 99)
        ActivityScenario.launch<MainActivity>(bad).use {
            waitUntilDisplayed(R.id.mainButton)              // out-of-range page is ignored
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
