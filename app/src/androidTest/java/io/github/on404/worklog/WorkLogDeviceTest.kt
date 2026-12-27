package io.github.on404.worklog

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.view.View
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
import org.junit.Assert.fail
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

    /** A stuck test fails after 3 minutes instead of holding up the whole run. */
    @get:org.junit.Rule val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(180)

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store get() = WorkStore(ctx)
    private val hour = 3_600_000L

    @Before fun clearData() {
        ctx.getSharedPreferences("work_log", Context.MODE_PRIVATE).edit().clear().commit()
        File(ctx.filesDir, WorkStore.FILE_NAME).delete()
        File(ctx.filesDir, WorkStore.CORRUPT_NAME).delete()
        WorkStore.forgetCache()
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("auto_check_in", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("wear", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("auto_backup", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("smart_reminders", Context.MODE_PRIVATE).edit().clear().commit()
        BackupPassword.set(ctx, null)
        PayslipStore(ctx).replaceAll(emptyList(), emptyMap())
        // the first-run tips were seen (they would cover the screen in the UI tests)
        SettingsStore(ctx).saveProfile(Profile(tipsSeen = true))
        Durations.hebrew = false
        // every test starts in the phone's language (English on the test phones)
        File(ctx.filesDir, "androidx.appcompat.app.AppCompatDelegate.application_locales_record_file").delete()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(androidx.core.os.LocaleListCompat.getEmptyLocaleList())
        }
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

    @Test fun a3b_undoDelete_neverReplacesANewerEntry() {
        val now = System.currentTimeMillis()
        store.addFull(now - 20 * hour, now - 12 * hour)
        val last = store.addFull(now - 5 * hour, now - 4 * hour)
        store.delete(last.id)
        val fresh = store.checkIn(now, 0)               // gets the number of the deleted entry
        store.putBack(last)                             // Undo
        assertEquals(3, store.all().size)
        assertEquals(now, store.activeSession()!!.checkIn)
        assertEquals(fresh.id, store.activeSession()!!.id)
        assertEquals(3, store.all().map { it.id }.distinct().size)
        // nothing in between: the entry comes back exactly as it was
        val one = store.all().first()
        store.delete(one.id)
        assertEquals(one, store.putBack(one))
    }

    @Test fun a4_checkOutOnly_isNotJoinedToOldCheckIn() {
        val old = System.currentTimeMillis() - 30 * hour
        store.addCheckInOnly(old)
        assertFalse(store.addCheckOutOnly(System.currentTimeMillis() - hour))
        assertEquals(2, store.all().size)
    }

    @Test fun a5_corruptData_doesNotCrash_andIsBackedUp() {
        val file = File(ctx.filesDir, WorkStore.FILE_NAME)
        store.addFull(System.currentTimeMillis() - 3 * hour, System.currentTimeMillis() - hour)
        val good = file.readBytes()
        val bad = good.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }   // one damaged byte
        file.writeBytes(bad)
        WorkStore.forgetCache()
        assertTrue(store.all().isEmpty())                       // never read as wrong hours
        assertTrue(File(ctx.filesDir, WorkStore.CORRUPT_NAME).readBytes().contentEquals(bad))
    }

    @Test fun a7_oldStorage_isMovedOver_once() {
        val prefs = ctx.getSharedPreferences("work_log", Context.MODE_PRIVATE)
        val t = System.currentTimeMillis() - 30 * hour
        prefs.edit().putString("sessions",
            """[{"id":3,"in":$t,"out":${t + 8 * hour}},{"id":7,"out":${t + 24 * hour}},{"id":9,"in":${t + 25 * hour}}]""").commit()
        val all = store.all()
        assertEquals(listOf(3L, 7L, 9L), all.map { it.id })
        assertEquals(t + 8 * hour, all[0].checkOut)                  // milliseconds kept exactly
        assertFalse(prefs.contains("sessions"))                     // moved, not copied
        assertTrue(File(ctx.filesDir, WorkStore.FILE_NAME).exists())
        assertEquals(3, WorkStore(ctx).all().size)
        // unreadable old data stays where it is, with a copy
        File(ctx.filesDir, WorkStore.FILE_NAME).delete()
        prefs.edit().putString("sessions", "{not json").commit()
        assertTrue(store.all().isEmpty())
        assertEquals("{not json", prefs.getString("sessions_corrupt_backup", null))
        assertEquals("{not json", prefs.getString("sessions", null))
    }

    @Test fun a8_storage_isSmall() {
        val start = LocalDateTime.now().minusYears(2).withHour(8).toEpochMillis()
        val list = (0 until 1000).map { i -> WorkSession(i + 1L, start + i * 24 * hour, start + i * 24 * hour + 9 * hour + i * 1000L) }
        store.replaceAll(list)
        assertTrue("${store.fileSize()} bytes", store.fileSize() < 12_000)   // ~ 11 bytes an entry
        assertEquals(list.map { it.checkIn to it.checkOut }, store.all().map { it.checkIn to it.checkOut })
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

    /** Really turns the phone: the pages have their own layouts sideways (3.7 crashed here). */
    @Test fun c2b_ui_worksSideways() {
        val ua = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun ActivityScenario<MainActivity>.waitFor(orientation: Int) {
            val turn = if (orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
                android.app.UiAutomation.ROTATION_FREEZE_90 else android.app.UiAutomation.ROTATION_FREEZE_0
            var now = 0
            repeat(150) { i ->
                runCatching { onActivity { now = it.resources.configuration.orientation } }
                if (now == orientation) return
                // a turn asked for while the last one is still moving, or on the Home Screen, can get lost: ask again
                if (i % 30 == 29) ua.setRotation(turn)
                Thread.sleep(100)
            }
            assertEquals("the phone should have turned", orientation, now)
        }
        val portrait = android.content.res.Configuration.ORIENTATION_PORTRAIT
        val landscape = android.content.res.Configuration.ORIENTATION_LANDSCAPE
        try {
            ActivityScenario.launch(MainActivity::class.java).use { sc ->
                onView(withId(R.id.mainButton)).perform(click(pressBack()))
                sc.waitFor(portrait)
                ua.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
                sc.waitFor(landscape)
                // the whole card fits, also on a small phone
                onView(withId(R.id.todayRing)).check(matches(androidx.test.espresso.matcher.ViewMatchers.isCompletelyDisplayed()))
                onView(withId(R.id.todayLeftLine)).check(matches(androidx.test.espresso.matcher.ViewMatchers.isCompletelyDisplayed()))
                onView(withId(R.id.mainButton)).check(matches(withText("CHECK OUT")))
                for (page in 1..3) {
                    onView(withId(R.id.pager)).perform(swipeLeft())
                    Thread.sleep(300)
                }
                ua.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0)
                sc.waitFor(portrait)
            }
            // opened while already sideways
            ua.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
            ActivityScenario.launch(MainActivity::class.java).use { sc ->
                sc.waitFor(landscape)
                onView(withId(R.id.todayRing)).check(matches(isDisplayed()))
            }
        } finally {
            ua.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0)
            Thread.sleep(500)
            ua.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
        }
    }

    @Test fun c2_ui_survivesRecreate() {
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
    private fun drawWidget(cls: Class<*>, widthDp: Int, heightDp: Int, ctx: Context = this.ctx): android.graphics.Bitmap {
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
    private fun renderSheet(cls: Class<*>, sizes: List<Pair<Int, Int>>, name: String, ctx: Context = this.ctx) {
        val density = ctx.resources.displayMetrics.density
        val pad = (8 * density).toInt()
        val label = (12 * density).toInt()
        // Each widget is drawn full size, then shrunk to half and the original freed straight away:
        // keeps memory low on the test phone (big sheets used to exhaust the CI machine).
        val shots = sizes.map { (w, h) ->
            val full = drawWidget(cls, w, h, ctx)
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
    private val todaySizes = listOf(110 to 70, 250 to 70, 300 to 110, 110 to 110, 170 to 170, 250 to 250, 400 to 400, 400 to 640)

    @Test fun f1_widgets_everySize_buildInflateAndRender() {
        seedWidgetData(activeNow = true)
        renderSheet(CheckInWidget::class.java, checkInSizes, "widget_sizes_checkin_working")
        renderSheet(WeekWidget::class.java, weekSizes, "widget_sizes_week")
        renderSheet(MonthWidget::class.java, monthSizes, "widget_sizes_month")
        renderSheet(EntriesWidget::class.java, entriesSizes, "widget_sizes_entries")
        renderSheet(TodayGoalWidget::class.java, todaySizes, "widget_sizes_today_working")
        store.checkOut()
        renderSheet(CheckInWidget::class.java, checkInSizes, "widget_sizes_checkin_off")
        renderSheet(TodayGoalWidget::class.java, todaySizes, "widget_sizes_today_off")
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

    // ---------- timer notification, reminder ----------

    private fun nm() = ctx.getSystemService(NotificationManager::class.java)

    private fun waitForNotification(id: Int, present: Boolean = true): android.app.Notification? {
        repeat(30) {
            val n = nm().activeNotifications.firstOrNull { it.id == id }
            if ((n != null) == present) return n?.notification
            Thread.sleep(100)
        }
        return nm().activeNotifications.firstOrNull { it.id == id }?.notification
    }

    @Test fun g1_timerNotification_whileCheckedIn_withCheckOutButton() {
        val r = WorkActions.checkIn(ctx, System.currentTimeMillis() - hour)
        assertTrue(r is WorkActions.Result.CheckedIn)
        val n = waitForNotification(WorkNotifications.ONGOING_ID)
        assertNotNull("timer notification", n)
        assertTrue(n!!.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, n.visibility)
        assertNull(n.publicVersion.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
        assertEquals(1, n.actions.size)
        // the notification's "Check out" button
        WidgetActionReceiver().onReceive(ctx, android.content.Intent(ctx, WidgetActionReceiver::class.java)
            .setAction(WidgetActionReceiver.ACTION_CHECK_OUT))
        assertNull(store.activeSession())
        assertNull(waitForNotification(WorkNotifications.ONGOING_ID, present = false))
    }

    @Test fun g2_timerNotification_canBeTurnedOff() {
        SettingsStore(ctx).save(GoalSettings(ongoingNotification = false))
        WorkActions.checkIn(ctx)
        Thread.sleep(500)
        assertFalse(nm().activeNotifications.any { it.id == WorkNotifications.ONGOING_ID })
    }

    @Test fun g3_forgotToCheckOut_reminder_onceAndSnooze() {
        SettingsStore(ctx).save(GoalSettings(notifications = false, ongoingNotification = false, reminderHours = 2))
        val start = System.currentTimeMillis() - 3 * hour
        store.checkIn(start)
        assertNull(ReminderScheduler.reschedule(ctx))                       // due already: shown now
        val n = waitForNotification(ReminderScheduler.NOTIFICATION_ID)
        assertNotNull("reminder", n)
        assertEquals(2, n!!.actions.size)
        // only once per session
        nm().cancel(ReminderScheduler.NOTIFICATION_ID)
        assertNull(ReminderScheduler.reschedule(ctx))
        Thread.sleep(300)
        assertFalse(nm().activeNotifications.any { it.id == ReminderScheduler.NOTIFICATION_ID })
        // "Still working" -> again in an hour
        val now = System.currentTimeMillis()
        ReminderScheduler.snooze(ctx, now)
        assertEquals(now + hour, ReminderScheduler.dueAt(ctx, now))
        // a new session gets its own reminder
        store.checkOut()
        store.checkIn(System.currentTimeMillis() - 10 * 60_000)
        val at = ReminderScheduler.reschedule(ctx)!!
        assertTrue(kotlin.math.abs(at - (System.currentTimeMillis() - 10 * 60_000 + 2 * hour)) < 60_000)
    }

    @Test fun g4_reminderOff_noAlarm() {
        SettingsStore(ctx).save(GoalSettings(reminderHours = 0))
        store.checkIn(System.currentTimeMillis() - 12 * hour)
        assertNull(ReminderScheduler.reschedule(ctx))
        assertNull(ReminderScheduler.dueAt(ctx))
    }

    // ---------- back up / restore ----------

    @Test fun h1_backup_roundTrip_andValidation() {
        val now = System.currentTimeMillis()
        store.addFull(now - 30 * hour, now - 22 * hour)
        store.addCheckOutOnly(now - 50 * hour)
        store.checkIn(now - hour)
        val settings = GoalSettings(40 * 60, 6, DayOfWeek.SUNDAY, false, true, 9)
        val json = DataBackup.toJson(store.all(), settings)
        val c = DataBackup.parse(json)
        assertEquals(0, c.skipped)
        assertEquals(store.all().map { it.checkIn to it.checkOut }, c.sessions.map { it.checkIn to it.checkOut })
        assertEquals(settings, c.settings)

        // hostile / broken values are skipped, never trusted
        val bad = """{"format":"worklog-backup","version":1,"sessions":[
            {"in":${now - 2 * hour},"out":${now - hour}},
            {"in":"x"},{},{"in":${now},"out":${now - hour}},{"in":1,"out":2},
            {"in":${now - 100 * hour},"out":${now}},null,{"out":${now + 9 * 24 * hour}}]}"""
        val b = DataBackup.parse(bad)
        assertEquals(1, b.sessions.size)
        assertEquals(7, b.skipped)
        val deep = """{"format":"worklog-backup","version":1,"sessions":[""" + "[".repeat(50_000) + "]".repeat(50_000) + "]}"
        for (text in listOf("not json", "{}", """{"format":"other","sessions":[]}""", deep)) {
            try { DataBackup.parse(text); org.junit.Assert.fail(text) } catch (e: DataBackup.BadBackup) { }
        }
        try {
            DataBackup.parse("""{"format":"worklog-backup","version":99,"sessions":[]}""")
            org.junit.Assert.fail("newer version")
        } catch (e: DataBackup.BadBackup) {
            assertEquals(R.string.backup_err_newer, e.reason)
        }
    }

    @Test fun h2_restore_replace_merge_undo() {
        val now = System.currentTimeMillis()
        store.addFull(now - 30 * hour, now - 22 * hour)
        val backup = DataBackup.parse(DataBackup.toJson(store.all() + WorkSession(9, now - 60 * hour, now - 52 * hour), GoalSettings()))
        // add: only the missing one
        assertEquals(1, DataBackup.apply(ctx, backup, replace = false))
        assertEquals(2, store.all().size)
        assertEquals(0, DataBackup.apply(ctx, backup, replace = false))
        // replace + undo
        DataBackup.apply(ctx, DataBackup.parse(DataBackup.toJson(emptyList(), GoalSettings(30 * 60))), replace = true)
        assertTrue(store.all().isEmpty())
        assertEquals(30 * 60, SettingsStore(ctx).load().weeklyTargetMinutes)
        assertTrue(DataBackup.undoRestore(ctx))
        assertEquals(2, store.all().size)
        assertFalse(DataBackup.undoRestore(ctx))
    }

    @Test fun h3_backup_keepsWorkplaces_andUndoBringsEverythingBack() {
        val prefs = ctx.getSharedPreferences("auto_check_in", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val office = AutoCheckIn.Workplace(1, "Office", listOf(AutoCheckIn.Spot(32.0853, 34.7818), AutoCheckIn.Spot(32.0861, 34.7825)), 150, 0)
        val lab = AutoCheckIn.Workplace(2, "Lab", listOf(AutoCheckIn.Spot(31.7683, 35.2137)), 200, 7)
        val text = DataBackup.toJson(emptyList(), GoalSettings(), null, null, listOf(office, lab))
        val parsed = DataBackup.parse(text)
        assertEquals(listOf(office, lab), parsed.workplaces)
        assertNull(DataBackup.parse(DataBackup.toJson(emptyList(), GoalSettings())).workplaces)

        // add: only the missing one, and a job this phone doesn't have becomes the main job
        AutoCheckIn.savePlaces(ctx, listOf(office))
        DataBackup.apply(ctx, parsed, replace = false)
        assertEquals(listOf("Office", "Lab"), AutoCheckIn.places(ctx).map { it.name })
        assertEquals(0, AutoCheckIn.places(ctx).last().job)
        DataBackup.apply(ctx, parsed, replace = false)
        assertEquals(2, AutoCheckIn.places(ctx).size)
        assertFalse("restoring never turns it on", AutoCheckIn.isEnabled(ctx))

        // replace, then undo: workplaces, payslips (with their picture) and pay settings are back
        val pay = PayslipStore(ctx)
        pay.put(Payslip(0, 2025, 3, "Acme", 10_000.0, 500.0, 2.25, "slip.pdf"))
        SettingsStore(ctx).saveProfile(SettingsStore(ctx).profile.copy(nightRate = 150.0))
        val other = DataBackup.toJson(emptyList(), GoalSettings(), Profile(nightRate = 120.0),
            emptyList<Payslip>() to emptyMap(), listOf(lab.copy(id = 1, job = 0)))
        DataBackup.apply(ctx, DataBackup.parse(other), replace = true)
        assertEquals(listOf("Lab"), AutoCheckIn.places(ctx).map { it.name })
        assertTrue(pay.all().isEmpty())
        assertEquals(120.0, SettingsStore(ctx).profile.nightRate, 0.0)
        assertTrue(DataBackup.undoRestore(ctx))
        assertEquals(listOf("Office", "Lab"), AutoCheckIn.places(ctx).map { it.name })
        assertEquals("slip.pdf", pay.all().single().file)
        assertEquals(150.0, SettingsStore(ctx).profile.nightRate, 0.0)
        // a backup without workplaces never removes them
        DataBackup.apply(ctx, DataBackup.parse(DataBackup.toJson(emptyList(), GoalSettings(), null, null, emptyList())), replace = true)
        assertEquals(2, AutoCheckIn.places(ctx).size)
        prefs.edit().clear().commit()
    }

    // ---------- the car's screen (Android Auto) ----------

    @Test fun k1_car_switchesCheckInOutAndBreak() {
        fun rows(on: (Boolean) -> Unit = {}, pause: (Boolean) -> Unit = {}) =
            CarView.template(ctx, CarStatus.now(ctx), on, pause).singleList!!.items.map { it as androidx.car.app.model.Row }
        fun texts(r: androidx.car.app.model.Row) = r.texts.joinToString(" | ")

        val out = rows()
        assertFalse(out[0].toggle!!.isChecked)
        assertFalse(out[1].toggle!!.isChecked)
        assertNotNull("no break without being at work: it says why", CarView.setBreak(ctx, true))
        assertTrue(store.all().isEmpty())

        assertNotNull(CarView.setAtWork(ctx, true))
        assertNotNull(store.activeSession())
        val atWork = rows()
        assertTrue(atWork[0].toggle!!.isChecked)
        assertTrue(texts(atWork[0]).contains(":"))

        assertNotNull(CarView.setBreak(ctx, true))
        assertNull(store.activeSession())
        val pause = rows()
        assertFalse(pause[0].toggle!!.isChecked)
        assertTrue(pause[1].toggle!!.isChecked)
        assertNotNull(CarView.setBreak(ctx, false))                     // the break is over: at work again
        assertNotNull(store.activeSession())
        assertFalse(SettingsStore(ctx).profile.onBreak)

        // the row titles never change: the car counts every update as the same screen
        val titles = out.map { it.title.toString() }
        assertEquals(4, titles.size)
        listOf(atWork, pause, rows()).forEach { r -> assertEquals(titles, r.map { it.title.toString() }) }

        // a tap in the car reaches the right switch
        val done = java.util.concurrent.CountDownLatch(1)
        var got: Boolean? = null
        rows(on = { got = it; done.countDown() })[0].toggle!!.onCheckedChangeDelegate
            .sendCheckedChange(false, object : androidx.car.app.OnDoneCallback {})
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(false, got)
    }

    @Test fun k2_car_serviceIsDeclared() {
        val found = ctx.packageManager.queryIntentServices(
            android.content.Intent("androidx.car.app.CarAppService").addCategory("androidx.car.app.category.IOT").setPackage(ctx.packageName), 0)
        assertEquals(listOf(WorkLogCarService::class.java.name), found.map { it.serviceInfo.name })
        val meta = ctx.packageManager.getApplicationInfo(ctx.packageName, android.content.pm.PackageManager.GET_META_DATA).metaData
        assertEquals(R.xml.automotive_app_desc, meta.getInt("com.google.android.gms.car.application"))
        assertEquals(1, meta.getInt("androidx.car.app.minCarApiLevel"))
    }

    /** The "car" build: Android Auto's way in, through a real media browser. */
    @Test fun k3_carMedia_onlyATapChecksInOrOut() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val lists = java.util.concurrent.LinkedBlockingQueue<List<String>>()
        val connected = java.util.concurrent.CountDownLatch(1)
        lateinit var browser: android.media.browse.MediaBrowser
        fun until(what: String, ok: () -> Boolean) {
            repeat(50) { if (ok()) return; Thread.sleep(100) }
            fail(what)
        }
        ins.runOnMainSync {
            browser = android.media.browse.MediaBrowser(ctx, android.content.ComponentName(ctx, CarMediaService::class.java),
                object : android.media.browse.MediaBrowser.ConnectionCallback() {
                    override fun onConnected() { connected.countDown() }
                }, null)
            browser.connect()
        }
        try {
            assertTrue("connects", connected.await(10, java.util.concurrent.TimeUnit.SECONDS))
            lateinit var car: android.media.session.MediaController
            ins.runOnMainSync {
                car = android.media.session.MediaController(ctx, browser.sessionToken)
                browser.subscribe(CarMedia.TAB, object : android.media.browse.MediaBrowser.SubscriptionCallback() {
                    override fun onChildrenLoaded(parentId: String, children: MutableList<android.media.browse.MediaBrowser.MediaItem>) {
                        lists.add(children.map { it.mediaId!! })
                    }
                })
            }
            assertEquals(listOf("in", "today", "week"), lists.poll(10, java.util.concurrent.TimeUnit.SECONDS))
            // Android Auto sends this by itself when the car connects
            car.transportControls.play()
            car.transportControls.playFromMediaId("today", null)
            Thread.sleep(1500)
            assertTrue("play must never check in", store.all().isEmpty())

            car.transportControls.playFromMediaId("in", null)
            until("checked in") { store.activeSession() != null }
            car.transportControls.playFromMediaId("in", null)           // a second tap changes nothing
            Thread.sleep(500)
            assertEquals(1, store.all().size)
            until("buttons") { car.playbackState?.customActions?.map { it.action } == listOf("out", "break") }
            car.transportControls.sendCustomAction("break", null)
            until("on a break") { store.activeSession() == null && SettingsStore(ctx).profile.onBreak }
            car.transportControls.playFromMediaId("in", null)
            until("break over") { store.activeSession() != null }
            car.transportControls.playFromMediaId("out", null)
            until("checked out") { store.activeSession() == null }
            assertFalse(SettingsStore(ctx).profile.onBreak)
            until("the list follows") { lists.any { it.contains("break") } && lists.last() == listOf("in", "today", "week") }
        } finally {
            ins.runOnMainSync { browser.disconnect() }
        }
        // only Google's own Android Auto is let in
        assertTrue(CarMedia.knownSigners(ctx).isNotEmpty())
        assertTrue(CarMedia.knownSigners(ctx).all { it.length == 64 })
        assertFalse(CarMedia.isAndroidAuto(ctx, ctx.packageName))
        assertFalse(CarMedia.isAndroidAuto(ctx, "com.android.settings"))
    }

    // ---------- Excel / CSV ----------

    @Test fun i1_excelAndCsv_export() {
        val month = YearMonth.of(2026, 9)
        val d1 = month.atDay(1)
        val d2 = month.atDay(2)
        val list = listOf(
            WorkSession(1, d1.atTime(8, 0).toEpochMillis(), d1.atTime(12, 0).toEpochMillis()),
            WorkSession(2, d1.atTime(12, 30).toEpochMillis(), d1.atTime(17, 15).toEpochMillis()),
            WorkSession(3, d2.atTime(22, 0).toEpochMillis(), d2.atTime(23, 59).plusMinutes(361).toEpochMillis()),
            WorkSession(4, null, month.atDay(3).atTime(17, 0).toEpochMillis())
        )
        // xlsx: a zip with the sheet, the right numbers and no goals
        val bytes = java.io.ByteArrayOutputStream().also { SheetExport.writeXlsx(month, list, it) }.toByteArray()
        val parts = mutableMapOf<String, String>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
            while (true) { val e = z.nextEntry ?: break; parts[e.name] = z.readBytes().toString(Charsets.UTF_8) }
        }
        assertTrue(parts.keys.containsAll(listOf("[Content_Types].xml", "xl/workbook.xml", "xl/styles.xml", "xl/worksheets/sheet1.xml")))
        val sheet = parts["xl/worksheets/sheet1.xml"]!!
        assertTrue(sheet.contains("Number of work days") && sheet.contains("Total hours worked"))
        assertFalse(sheet.contains("goal", ignoreCase = true))
        // csv
        val csv = java.io.ByteArrayOutputStream().also { SheetExport.writeCsv(list, it) }.toByteArray().toString(Charsets.UTF_8)
        val lines = csv.removePrefix("\uFEFF").trim().lines()
        assertEquals("Date,Check in,Check out,Hours,Hours (decimal)", lines[0])
        assertEquals("2026-09-01,08:00,12:00,4:00,4.00", lines[1])
        assertEquals("2026-09-02,22:00,06:00 (+1),8:00,8.00", lines[3])
        assertEquals("2026-09-03,,17:00,,", lines[4])
        assertEquals("Number of work days,2", lines[6])
        assertEquals("Total hours worked,16:45,16.75", lines[7])
        // and both through the real export (pulled by CI and checked there)
        for (f in listOf(ReportFormat.EXCEL, ReportFormat.CSV)) {
            val uri = ReportExporter.export(ctx, month, list, f)
            ctx.contentResolver.openInputStream(uri)!!.use { assertTrue(it.read() >= 0) }
        }
    }

    // ---------- auto check-in by location ----------

    @Test fun j1_autoCheckIn_arriveLeave_undo_debounce() {
        AutoCheckIn.setEnabled(ctx, true)
        val t0 = System.currentTimeMillis() - 9 * hour
        assertTrue(AutoCheckIn.onTransition(ctx, enter = true, now = t0))
        assertNotNull(store.activeSession())
        assertNotNull(waitForNotification(AutoCheckIn.NOTIFICATION_ID))
        // arriving again while checked in: nothing
        assertFalse(AutoCheckIn.onTransition(ctx, enter = true, now = t0 + hour))
        // leaving a minute after an automatic check-in is GPS jitter: ignored
        assertFalse(AutoCheckIn.onTransition(ctx, enter = false, now = t0 + 60_000))
        val t1 = t0 + 8 * hour
        assertTrue(AutoCheckIn.onTransition(ctx, enter = false, now = t1))
        assertEquals(t1, store.all().single().checkOut)
        // Undo the check-out: back at work
        assertTrue(AutoCheckIn.undo(ctx))
        assertNull(store.all().single().checkOut)
        // Undo of an automatic check-in removes it
        store.delete(store.all().single().id)
        assertTrue(AutoCheckIn.onTransition(ctx, enter = true, now = System.currentTimeMillis() - 10 * 60_000))
        assertTrue(AutoCheckIn.undo(ctx))
        assertTrue(store.all().isEmpty())
        assertFalse(AutoCheckIn.undo(ctx))
    }

    @Test fun j2_autoCheckIn_offByDefault_notReady() {
        assertFalse(AutoCheckIn.isEnabled(ctx))
        assertFalse(AutoCheckIn.isReady(ctx))
        AutoCheckIn.register(ctx)                                 // nothing to do, must not crash
    }

    // ---------- app-icon shortcut ----------

    @Test fun k1_shortcut_togglesWithoutOpeningTheApp() {
        val toggle = android.content.Intent(ShortcutActivity.ACTION_TOGGLE)
            .setClassName(ctx.packageName, ShortcutActivity::class.java.name)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        fun waitFor(atWork: Boolean) {
            repeat(50) { if ((store.activeSession() != null) == atWork) return; Thread.sleep(100) }
            assertEquals(atWork, store.activeSession() != null)
        }
        ctx.startActivity(toggle)
        waitFor(atWork = true)
        Thread.sleep(1500)                           // the shortcut screen closes by itself
        ctx.startActivity(toggle)
        waitFor(atWork = false)
        assertTrue(store.all().single().isComplete)
    }

    @Test fun k2_otherApps_cantToggleThroughTheMainScreen() {
        // the main screen is exported (launcher); the toggle action sent to it must do nothing
        val intent = android.content.Intent(ShortcutActivity.ACTION_TOGGLE)
            .setClassName(ctx.packageName, MainActivity::class.java.name)
        ActivityScenario.launch<MainActivity>(intent).use {
            waitUntilDisplayed(R.id.mainButton)
            onView(withId(R.id.mainButton)).check(matches(withText("CHECK IN")))
        }
        assertTrue(store.all().isEmpty())
        // ShortcutActivity is not reachable from outside the app
        val info = ctx.packageManager.getActivityInfo(
            android.content.ComponentName(ctx, ShortcutActivity::class.java), 0
        )
        assertFalse(info.exported)
    }

    // ---------- Hebrew ----------

    private fun hebrew(): Context {
        val config = android.content.res.Configuration(ctx.resources.configuration)
        val he = java.util.Locale.forLanguageTag("he")
        config.setLocale(he)
        config.setLayoutDirection(he)
        return ctx.createConfigurationContext(config)
    }

    @Test fun l1_hebrew_strings_rtl_pdf_durations() {
        val he = hebrew()
        assertEquals("כניסה", he.getString(R.string.btn_check_in))
        assertTrue(he.isRtl())
        Durations.useLocale(he.appLocale())
        assertEquals("8 ש׳ 05 ד׳", formatDuration(8 * hour + 5 * 60_000))
        // Hebrew PDF: valid, mirrored, same content rules
        val month = YearMonth.of(2026, 10)
        val day = month.atDay(5)
        val list = listOf(WorkSession(1, day.atTime(8, 0).toEpochMillis(), day.atTime(16, 30).toEpochMillis()))
        val file = File(ctx.cacheDir, "report_he.pdf")
        file.outputStream().use { PdfReportGenerator.write(month, list, it, ReportText.from(he)) }
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r -> assertEquals(1, r.pageCount) }
        }
        Durations.hebrew = false
    }

    @Test fun l2_hebrew_widgets_render() {
        val he = hebrew()
        Durations.useLocale(he.appLocale())
        seedWidgetData(activeNow = true)
        renderSheet(CheckInWidget::class.java, listOf(170 to 170, 300 to 90), "widget_he_checkin", he)
        renderSheet(WeekWidget::class.java, listOf(340 to 170, 170 to 250), "widget_he_week", he)
        renderSheet(MonthWidget::class.java, listOf(340 to 250), "widget_he_month", he)
        renderSheet(EntriesWidget::class.java, listOf(340 to 170), "widget_he_entries", he)
        renderSheet(TodayGoalWidget::class.java, listOf(170 to 170, 300 to 110), "widget_he_today", he)
        Durations.hebrew = false
    }

    /** The language changes asynchronously (activity recreated): wait for the button's text. */
    private fun waitForText(id: Int, text: String) {
        var last: Throwable? = null
        repeat(50) {
            try {
                onView(withId(id)).check(matches(withText(text)))
                return
            } catch (e: Throwable) {
                last = e
                Thread.sleep(200)
            }
        }
        throw last!!
    }

    @Test fun l3_inAppLanguage_hebrew_andBack_onEveryAndroid() {
        val empty = androidx.core.os.LocaleListCompat.getEmptyLocaleList()
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            waitUntilDisplayed(R.id.mainButton)
            // chosen while the app is open, like in Settings
            sc.onActivity {
                androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                    androidx.core.os.LocaleListCompat.forLanguageTags("he")
                )
            }
            waitForText(R.id.mainButton, "כניסה")
            sc.onActivity { androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(empty) }
            waitForText(R.id.mainButton, "CHECK IN")
        }
        Durations.hebrew = false
    }

    // ---------- Android 17: widget pictures stay inside the memory limit ----------

    @Test fun m1_widgetBitmaps_withinBudget_atEverySize() {
        seedWidgetData(activeNow = true)
        val budget = WidgetUpdater.bitmapBudget(ctx)
        // 4 sizes at once (portrait + landscape on Android 12+), the biggest allowed
        val perSize = budget / 4
        val chart = WeekBarsView(ctx)
        val b = WidgetUpdater.render(ctx, chart, 420, 330, perSize)
        assertTrue("${b.byteCount} > $perSize", b.byteCount <= perSize)
        val dm = ctx.resources.displayMetrics
        assertTrue(budget * 4 / 4 <= 6L * dm.widthPixels * dm.heightPixels)
    }

    // ---------- widget previews for launchers older than Android 12 ----------

    @Test fun n1_widgetPreviews() {
        seedWidgetData(activeNow = true)
        val night = android.content.res.Configuration(ctx.resources.configuration).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        val dark = ctx.createConfigurationContext(night)
        val light = ctx.createConfigurationContext(android.content.res.Configuration(ctx.resources.configuration).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                android.content.res.Configuration.UI_MODE_NIGHT_NO
        })
        val defaults = listOf(
            Triple(CheckInWidget::class.java, 170 to 170, "checkin"),
            Triple(WeekWidget::class.java, 340 to 170, "week"),
            Triple(MonthWidget::class.java, 340 to 250, "month"),
            Triple(EntriesWidget::class.java, 340 to 170, "entries"),
            Triple(TodayGoalWidget::class.java, 170 to 170, "today")
        )
        for ((cls, size, name) in defaults) {
            for ((c, mode) in listOf(light to "light", dark to "dark")) {
                val b = drawWidget(cls, size.first, size.second, c)
                saveToDownloads(b, "preview_${name}_$mode")
                b.recycle()
            }
        }
    }

    // ---------- battery ----------

    private fun shell(cmd: String) {
        // read the whole output before closing, or Android 6 fails while writing it
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    @Test fun o1_battery_state_followsTheSystem() {
        val pkg = ctx.packageName
        shell("dumpsys deviceidle whitelist +$pkg")
        try {
            assertEquals(BatteryCheck.State.UNRESTRICTED, BatteryCheck.state(ctx))
        } finally {
            shell("dumpsys deviceidle whitelist -$pkg")
        }
        assertEquals(BatteryCheck.State.OPTIMIZED, BatteryCheck.state(ctx))
        // (Restricting the app here would make Android stop the test itself, so "Restricted" isn't tested.)
    }

    @Test fun o2_noWidgets_noWakeUps() {
        // no widgets on the test phone: no refresh alarm at all
        assertNull(WidgetRefresh.reschedule(ctx))
        WorkActions.checkIn(ctx)
        assertNull(WidgetRefresh.reschedule(ctx))
    }

    @Test fun o3_settings_showBatteryState() {
        ActivityScenario.launch(SettingsActivity::class.java).use {
            // the page takes a moment to get focus on a busy emulator
            var last: Throwable? = null
            for (i in 0 until 20) {
                try {
                    onView(withId(R.id.batteryStatus)).perform(androidx.test.espresso.action.ViewActions.scrollTo())
                    last = null
                    break
                } catch (e: Throwable) {
                    last = e
                    Thread.sleep(250)
                }
            }
            last?.let { throw it }
            onView(withId(R.id.batteryStatus)).check(matches(withText(containsString("Optimized"))))
            onView(withId(R.id.batteryButton)).perform(androidx.test.espresso.action.ViewActions.scrollTo())
            onView(withId(R.id.batteryButton)).check(matches(isDisplayed()))
        }
    }

    @Test fun o4_settings_saveAtOnce_ecoAndPay() {
        ActivityScenario.launch(SettingsActivity::class.java).use { sc ->
            sc.onActivity { a ->
                a.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.ecoSwitch).isChecked = true
                a.findViewById<android.widget.EditText>(R.id.rateInput).setText("50")
                a.findViewById<android.widget.EditText>(R.id.nameInput).setText("Dana")
            }
        }
        val p = SettingsStore(ctx).profile
        assertTrue(p.ecoMode)
        assertTrue(Eco.isOn(ctx))
        assertEquals(50.0, p.hourlyRate, 0.001)
        assertEquals("Dana", p.name)
        // battery saver mode: widgets refresh every 30 minutes instead of 15
        val now = LocalDateTime.of(2026, 12, 2, 10, 0)
        assertEquals(30, (WidgetRefresh.nextAt(now, atWork = true, eco = true) - now.toEpochMillis()) / 60_000)
    }

    // ---------- 3.3: entry sheet, breaks, jobs, zones, backups, watch ----------

    @Test fun q1_entrySheet_opensFromAdd() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            waitUntilDisplayed(R.id.mainButton)
            sc.onActivity { it.findViewById<androidx.viewpager2.widget.ViewPager2>(R.id.pager).setCurrentItem(MainActivity.PAGE_ENTRIES, false) }
            waitUntilDisplayed(R.id.addButton)
            Thread.sleep(500)                       // let the page settle
            sc.onActivity { it.findViewById<View>(R.id.addButton).performClick() }
            waitUntilDisplayed(R.id.sheetSave)
            onView(withId(R.id.sheetTitle)).check(matches(withText("New entry")))
            Espresso.pressBack()
        }
    }

    @Test fun q2_break_endBreak() {
        val now = System.currentTimeMillis()
        WorkActions.checkIn(ctx, now - 2 * hour)
        ActivityScenario.launch(MainActivity::class.java).use {
            waitUntilDisplayed(R.id.breakButton)
            onView(withId(R.id.breakButton)).perform(click())
            waitForText(R.id.mainButton, "END BREAK")
            assertTrue(SettingsStore(ctx).profile.onBreak)
            assertNull(store.activeSession())
            onView(withId(R.id.mainButton)).perform(click(pressBack()))
            waitForText(R.id.mainButton, "CHECK OUT")
            assertFalse(SettingsStore(ctx).profile.onBreak)
            assertEquals(2, store.all().size)
        }
    }

    @Test fun q3_jobs_checkInForCurrentJob_andReportFilter() {
        val st = SettingsStore(ctx)
        st.saveProfile(st.profile.copy(jobs = listOf(Job(1, "Clinic", 80.0)), currentJob = 1, hourlyRate = 50.0))
        val t = System.currentTimeMillis() - 3 * hour
        WorkActions.checkIn(ctx, t)
        assertEquals(1, store.activeSession()!!.job)
        WorkActions.checkOut(ctx, t + 2 * hour)
        store.put(WorkSession(0, t - 30 * hour, t - 27 * hour, note = "Main shift"))
        val all = store.all()
        assertEquals(2 * 80.0 + 3 * 50.0, earnings(all, st.profile, System.currentTimeMillis()), 0.01)
        // a job's report has only that job's days, and its name in the file name
        val month = YearMonth.from(t.toLocalDate())
        val clinic = all.filter { it.job == 1 && YearMonth.from(it.time.toLocalDate()) == month }
        val uri = ReportExporter.export(ctx, month, clinic, ReportFormat.PDF, "Clinic")
        ctx.contentResolver.openInputStream(uri)!!.use { assertTrue(it.read() >= 0) }
        assertTrue(ReportExporter.fileName(month, ReportFormat.PDF, "Clinic").contains("Clinic"))
    }

    @Test fun q4_zones_severalSpots_checkOutOnlyAfterLeavingAll() {
        AutoCheckIn.setEnabled(ctx, true)
        val id = AutoCheckIn.upsert(ctx, AutoCheckIn.Workplace(0, "Campus", listOf(
            AutoCheckIn.Spot(32.0853, 34.7818), AutoCheckIn.Spot(32.0870, 34.7830)), radius = 150))
        val other = AutoCheckIn.upsert(ctx, AutoCheckIn.Workplace(0, "Clinic", listOf(AutoCheckIn.Spot(31.77, 35.21)), job = 2))
        assertEquals(listOf("Campus", "Clinic"), AutoCheckIn.places(ctx).map { it.name })
        // editing keeps the order
        AutoCheckIn.upsert(ctx, AutoCheckIn.places(ctx).first().copy(radius = 300))
        assertEquals(listOf(id, other), AutoCheckIn.places(ctx).map { it.id })
        val t0 = System.currentTimeMillis() - 5 * hour
        assertTrue(AutoCheckIn.onTransition(ctx, true, listOf("w${id}_0"), t0))
        assertNotNull(store.activeSession())
        // walk to the second building: inside both, then leave the first: still at work
        assertFalse(AutoCheckIn.onTransition(ctx, true, listOf("w${id}_1"), t0 + hour))
        assertFalse(AutoCheckIn.onTransition(ctx, false, listOf("w${id}_0"), t0 + 2 * hour))
        assertNotNull(store.activeSession())
        // leave the last one: checked out
        assertTrue(AutoCheckIn.onTransition(ctx, false, listOf("w${id}_1"), t0 + 3 * hour))
        assertNull(store.activeSession())
        // back within 10 minutes: the same entry goes on
        assertTrue(AutoCheckIn.onTransition(ctx, true, listOf("w${id}_0"), t0 + 3 * hour + 5 * 60_000))
        assertEquals(1, store.all().size)
        assertNull(store.all().single().checkOut)
        // coordinates pasted from a map app
        assertEquals(AutoCheckIn.Spot(32.0853, 34.7818), AutoCheckIn.parseCoordinates("32.0853, 34.7818"))
        assertNull(AutoCheckIn.parseCoordinates("hello"))
        assertNull(AutoCheckIn.parseCoordinates("95, 10"))
    }

    @Test fun q5_autoBackup_offByDefault_watchIdle() {
        assertFalse(AutoBackup.runNow(ctx))
        AutoBackup.schedule(ctx)                                  // no folder: nothing scheduled
        val js = ctx.getSystemService(android.app.job.JobScheduler::class.java)
        assertTrue(js.allPendingJobs.none { it.id == 4600 })
        assertFalse(WearSync.hasWatch(ctx))
        WearSync.push(ctx)                                        // no watch: does nothing, never crashes
    }

    @Test fun q6_daysOff_heatmapTap_and_week() {
        val st = SettingsStore(ctx)
        val today = java.time.LocalDate.now()
        st.setDayOff(today, DayOff.VACATION)
        assertEquals(DayOff.VACATION, st.load().offKind(today))
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            waitUntilDisplayed(R.id.mainButton)
            sc.onActivity { it.findViewById<androidx.viewpager2.widget.ViewPager2>(R.id.pager).setCurrentItem(MainActivity.PAGE_MONTH, false) }
            waitUntilDisplayed(R.id.monthHeatmap)
        }
        st.setDayOff(today, null)
        assertNull(st.load().daysOff[today])
    }

    // ---------- demo data left on the device for screenshots (runs last) ----------

    @Test fun r1_wallpaperColours_wholeApp() {
        if (android.os.Build.VERSION.SDK_INT < 31) return      // wallpaper colours: Android 12+
        val st = SettingsStore(ctx)
        st.saveProfile(st.profile.copy(wallpaperColors = true))
        store.put(WorkSession(0, System.currentTimeMillis() - 3 * hour, System.currentTimeMillis() - hour))
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            waitUntilDisplayed(R.id.mainButton)
            sc.onActivity { a ->
                val night = (a.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
                val want = a.getColor(if (night) android.R.color.system_accent1_200 else android.R.color.system_accent1_600)
                assertEquals(want, Look.accent(a))
                // the header gradient comes from the wallpaper too
                val header = a.findViewById<View>(R.id.header).background as android.graphics.drawable.GradientDrawable
                assertEquals(a.getColor(if (night) android.R.color.system_accent1_700 else android.R.color.system_accent1_600), header.colors!![0])
            }
        }
        // widgets draw with the wallpaper colours without errors
        for (cls in listOf(CheckInWidget::class.java, WeekWidget::class.java, MonthWidget::class.java, EntriesWidget::class.java, TodayGoalWidget::class.java)) {
            drawWidget(cls, 250, 180)
            drawWidget(cls, 110, 110)
        }
        // switching it off gives the usual colours back
        st.saveProfile(st.profile.copy(wallpaperColors = false))
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            waitUntilDisplayed(R.id.mainButton)
            sc.onActivity { a -> assertEquals(a.getColor(R.color.accent_text), Look.accent(a)) }
        }
    }

    // ---------- 3.4: pay rules, payslips and tax, protected backups, import, reminders ----------

    @Test fun t1_payPage_refundCheck() {
        val pay = PayslipStore(ctx)
        // six months of 2025 at one employer: tax was taken as if for a whole year
        for (m in 1..6) pay.put(Payslip(0, 2025, m, "Acme", 15_000.0, 1_400.0, 2.25))
        pay.putYear(TaxYear(2025, 2.25, 1_000.0))
        val check = pay.check(2025, java.time.LocalDate.of(2026, 12, 3))!!
        assertTrue(check.partYear)
        assertTrue("refund ${check.refund}", check.refund > 5_000)
        ActivityScenario.launch(PayActivity::class.java).use {
            waitUntilDisplayed(R.id.payColumn)
            onView(withText(containsString("Tax refund check 2025"))).perform(androidx.test.espresso.action.ViewActions.scrollTo())
            onView(withText(containsString("You may get back"))).perform(androidx.test.espresso.action.ViewActions.scrollTo())
            onView(withText(containsString("only 6 months"))).perform(androidx.test.espresso.action.ViewActions.scrollTo())
                .check(matches(isDisplayed()))
        }
    }

    @Test fun t2_jobScope_extraHoursAndOvertime() {
        val st = SettingsStore(ctx)
        st.saveProfile(st.profile.copy(jobScope = 50, hourlyRate = 60.0))
        val today = java.time.LocalDate.now()
        val start = today.atStartOfDay().minusDays(0).toEpochMillis() + 7 * hour
        store.put(WorkSession(0, start - 24 * hour, start - 24 * hour + 11 * hour))
        val b = PayCalc.forMonth(store.all(), st.load(), st.profile, YearMonth.now())
        if (YearMonth.from(today.minusDays(1)) == YearMonth.now() && today.minusDays(1).dayOfWeek.value != st.profile.restDay) {
            assertTrue(b.overtimeMs > 0)
        }
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            waitUntilDisplayed(R.id.mainButton)
            sc.onActivity { it.findViewById<androidx.viewpager2.widget.ViewPager2>(R.id.pager).setCurrentItem(MainActivity.PAGE_MONTH, false) }
            waitUntilDisplayed(R.id.monthHeatmap)
            sc.onActivity { a -> assertEquals(View.VISIBLE, a.findViewById<View>(R.id.earningsText).visibility) }
        }
    }

    @Test fun t3_protectedBackup_needsThePassword() {
        store.put(WorkSession(0, System.currentTimeMillis() - 5 * hour, System.currentTimeMillis() - hour, note = "secret"))
        BackupPassword.set(ctx, "correct horse")
        assertEquals("correct horse", BackupPassword.get(ctx))
        val bytes = DataBackup.backupBytes(ctx)
        assertTrue(CryptoBox.isEncrypted(bytes))
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("secret"))
        assertNull(CryptoBox.decrypt(bytes, "wrong"))
        assertTrue(CryptoBox.isEncrypted(CryptoBox.encrypt("x".toByteArray(), "p")))
        val back = DataBackup.parse(String(CryptoBox.decrypt(bytes, "correct horse")!!, Charsets.UTF_8))
        assertEquals("secret", back.sessions.single().note)
        // reading a protected file without the saved password asks for it
        val f = File(ctx.cacheDir, "protected.json").apply { writeBytes(bytes) }
        BackupPassword.set(ctx, null)
        try {
            DataBackup.read(ctx, android.net.Uri.fromFile(f))
            throw AssertionError("should need the password")
        } catch (e: DataBackup.NeedPassword) {
            assertFalse(e.wrong)
        }
        assertEquals(1, DataBackup.read(ctx, android.net.Uri.fromFile(f), "correct horse").sessions.size)
        f.delete()
    }

    @Test fun t4_import_csv_addsOnlyNewEntries() {
        val day = java.time.LocalDate.now().minusDays(3)
        val d = "%02d/%02d/%d".format(day.dayOfMonth, day.monthValue, day.year)
        val f = File(ctx.cacheDir, "hours.csv").apply { writeText("Date,Check in,Check out,Note\n$d,08:00,16:00,From the old app\n$d,17:00,19:00,\n") }
        val r = Importer.read(ctx, android.net.Uri.fromFile(f))
        assertEquals(2, r.sessions.size)
        assertEquals(2, Importer.apply(ctx, r))
        assertEquals(0, Importer.apply(ctx, r))                       // twice: nothing new
        assertEquals("From the old app", store.all().first { it.note != null }.note)
        f.delete()
    }

    @Test fun t5_smartReminders_learnTheUsualStart() {
        val today = java.time.LocalDate.now()
        for (w in 1..4) {
            val d = today.minusWeeks(w.toLong())
            store.put(WorkSession(0, d.atTime(8, 10).toEpochMillis(), d.atTime(17, 0).toEpochMillis()))
        }
        val (start, end) = SmartReminders.usual(store.all(), today.dayOfWeek, today)
        assertEquals(LocalTime.of(8, 10), start)
        assertEquals(LocalTime.of(17, 0), end)
        val st = SettingsStore(ctx)
        st.saveProfile(st.profile.copy(smartReminders = true))
        SmartReminders.reschedule(ctx)                                   // must not crash, with or without a due reminder
    }

    @Test fun t6_yearSheet_andSettingsPage() {
        store.put(WorkSession(0, System.currentTimeMillis() - 30 * hour, System.currentTimeMillis() - 22 * hour))
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            waitUntilDisplayed(R.id.mainButton)
            sc.onActivity { it.findViewById<androidx.viewpager2.widget.ViewPager2>(R.id.pager).setCurrentItem(MainActivity.PAGE_MONTH, false) }
            waitUntilDisplayed(R.id.yearButton)
            sc.onActivity { it.findViewById<View>(R.id.yearButton).performClick() }
            onView(withText(containsString("Work days"))).check(matches(isDisplayed()))
            Espresso.pressBack()
        }
        ActivityScenario.launch(SettingsActivity::class.java).use {
            onView(withId(R.id.scopeInput)).perform(androidx.test.espresso.action.ViewActions.scrollTo(),
                androidx.test.espresso.action.ViewActions.replaceText("80"))
            assertEquals(80, SettingsStore(ctx).profile.jobScope)
            assertEquals((42 * 0.8 * 60).toInt(), SettingsStore(ctx).load().weeklyTargetMinutes)
            // evening and night rates
            onView(withId(R.id.nightRateInput)).perform(androidx.test.espresso.action.ViewActions.scrollTo(),
                androidx.test.espresso.action.ViewActions.replaceText("150"))
            assertEquals(150.0, SettingsStore(ctx).profile.nightRate, 0.0)
            val back = DataBackup.parse(DataBackup.toJson(emptyList(), SettingsStore(ctx).load(), SettingsStore(ctx).profile)).profile!!
            assertEquals(150.0, back.nightRate, 0.0)
            assertEquals(22 * 60, back.nightFrom)
            onView(withId(R.id.lockSwitch)).perform(androidx.test.espresso.action.ViewActions.scrollTo())
            onView(withId(R.id.importButton)).perform(androidx.test.espresso.action.ViewActions.scrollTo()).check(matches(isDisplayed()))
        }
    }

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

    /** A view action that does nothing: performing it runs the accessibility checks on the whole screen. */
    private val look = object : androidx.test.espresso.ViewAction {
        override fun getConstraints(): org.hamcrest.Matcher<View> = isDisplayed()
        override fun getDescription() = "accessibility check"
        override fun perform(uiController: androidx.test.espresso.UiController, view: View) {}
    }

    /** Runs last (the checks stay on once enabled): touch targets, labels and text contrast on every page. */
    @Test fun zz_accessibility_everyPage() {
        androidx.test.espresso.accessibility.AccessibilityChecks.enable().setRunChecksFromRootView(true)
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            waitUntilDisplayed(R.id.mainButton)
            onView(withId(R.id.pager)).perform(look)
            for (page in listOf(MainActivity.PAGE_WEEK, MainActivity.PAGE_MONTH, MainActivity.PAGE_ENTRIES)) {
                sc.onActivity { it.findViewById<androidx.viewpager2.widget.ViewPager2>(R.id.pager).setCurrentItem(page, false) }
                Thread.sleep(400)
                onView(withId(R.id.pager)).perform(look)
            }
        }
        ActivityScenario.launch(SettingsActivity::class.java).use {
            onView(withId(R.id.settingsScroll)).perform(look)
        }
        ActivityScenario.launch(PayActivity::class.java).use {
            onView(withId(R.id.payScroll)).perform(look)
        }
    }
}
