package io.github.on404.worklog

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private lateinit var store: WorkStore
    private lateinit var settingsStore: SettingsStore
    private var settings = GoalSettings()
    private var sessions: List<WorkSession> = emptyList()
    private var active: WorkSession? = null
    private var shownMonth: YearMonth = YearMonth.now()
    private var lastMinute = -1L

    private val locale get() = appLocale()
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
    private val dateFmt get() = DateTimeFormatter.ofPattern("EEEE, d MMMM", locale)
    private val monthFmt get() = DateTimeFormatter.ofPattern("LLLL yyyy", locale)

    private val handler = Handler(Looper.getMainLooper())
    /**
     * Saves battery: the screen updates every second only while the live timer is on screen
     * (checked in, main page); otherwise once a minute.
     */
    private val ticker = object : Runnable {
        override fun run() {
            tick()
            val seconds = active != null && pager.currentItem == PAGE_MAIN
            handler.removeCallbacks(this)          // tick() may have restarted it: keep one chain
            handler.postDelayed(this, Ticks.nextDelay(System.currentTimeMillis(), seconds))
        }
    }

    private fun TextView.setIfChanged(value: CharSequence) {
        if (text?.toString() != value.toString()) text = value
    }

    private fun restartTicker() {
        handler.removeCallbacks(ticker)
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) handler.post(ticker)
    }

    // Views
    private lateinit var root: View
    private lateinit var pager: ViewPager2
    private lateinit var pageIndicator: PageIndicatorView
    private lateinit var pages: List<View>
    private val isNight get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    private lateinit var blobView: BlobView
    private lateinit var todayLeftLine: TextView
    private lateinit var entriesMonthTitle: TextView
    private lateinit var entriesPrev: ImageButton
    private lateinit var entriesNext: ImageButton
    private lateinit var greetingText: TextView
    private lateinit var dateText: TextView
    private lateinit var clockText: TextView
    private lateinit var reportBanner: MaterialCardView
    private lateinit var bannerText: TextView
    private lateinit var bannerButton: MaterialButton
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var elapsedText: TextView
    private lateinit var mainButton: MaterialButton
    private lateinit var todayText: TextView
    private lateinit var monthTitle: TextView
    private lateinit var prevMonth: ImageButton
    private lateinit var nextMonth: ImageButton
    private lateinit var workDaysValue: TextView
    private lateinit var totalHoursValue: TextView
    private lateinit var downloadButton: MaterialButton
    private lateinit var addButton: MaterialButton
    private lateinit var emptyText: TextView
    private lateinit var entriesContainer: LinearLayout
    private lateinit var weekSubtitle: TextView
    private lateinit var weekWorked: TextView
    private lateinit var weekTarget: TextView
    private lateinit var weekRing: CircularProgressIndicator
    private lateinit var todayGoalValue: TextView
    private lateinit var todayLeftValue: TextView
    private lateinit var forecastText: TextView
    private lateinit var settingsButton: ImageButton
    private lateinit var monthGoalValue: TextView
    private lateinit var monthBar: LinearProgressIndicator
    private lateinit var monthHeatmap: MonthHeatmapView
    private lateinit var weekBars: WeekBarsView
    private lateinit var weekRingBox: View
    private lateinit var todayRing: GoalRingView
    private lateinit var monthPercent: TextView
    private lateinit var monthForecast: TextView
    private lateinit var earningsText: TextView
    private lateinit var breakButton: MaterialButton
    private var profile = Profile()

    private val settingsUi = SettingsUi(this, { msg, action, onAction -> snack(msg, action, onAction = onAction) }) { refreshAll() }
    private val editor = EntryEditor(this) { msg, undo ->
        refreshAll()
        if (undo == null) snack(msg) else snack(msg, getString(R.string.undo)) { undo(); refreshAll() }
    }
    private val entriesList = EntriesList(this) { editor.edit(it) }
    private val reportUi = ReportUi(this, { snack(it) }) { refreshBanner() }
    private val lock = AppLock(this)

    /** The colour choice this screen was built with (changed in Settings: rebuild with the new one). */
    private var builtWithWallpaper = false

    override fun onCreate(savedInstanceState: Bundle?) {
        Look.apply(this)
        builtWithWallpaper = Look.isOn(this)
        super.onCreate(savedInstanceState)
        Durations.useLocale(appLocale())
        setContentView(R.layout.activity_main)
        store = WorkStore(this)
        settingsStore = SettingsStore(this)
        savedInstanceState?.getString(KEY_MONTH)?.let { shownMonth = YearMonth.parse(it) }

        root = findViewById(R.id.root)
        pager = findViewById(R.id.pager)
        pageIndicator = findViewById(R.id.pageIndicator)
        setUpPages()
        openRequestedPage(intent)

        greetingText = view(R.id.greetingText)
        dateText = view(R.id.dateText)
        clockText = view(R.id.clockText)
        reportBanner = view(R.id.reportBanner)
        bannerText = view(R.id.bannerText)
        bannerButton = view(R.id.bannerButton)
        statusDot = view(R.id.statusDot)
        statusText = view(R.id.statusText)
        elapsedText = view(R.id.elapsedText)
        mainButton = view(R.id.mainButton)
        todayText = view(R.id.todayText)
        monthTitle = view(R.id.monthTitle)
        prevMonth = view(R.id.prevMonth)
        nextMonth = view(R.id.nextMonth)
        workDaysValue = view(R.id.workDaysValue)
        totalHoursValue = view(R.id.totalHoursValue)
        downloadButton = view(R.id.downloadButton)
        addButton = view(R.id.addButton)
        emptyText = view(R.id.emptyText)
        entriesContainer = view(R.id.entriesContainer)
        weekSubtitle = view(R.id.weekSubtitle)
        weekWorked = view(R.id.weekWorked)
        weekTarget = view(R.id.weekTarget)
        weekRing = view(R.id.weekRing)
        todayGoalValue = view(R.id.todayGoalValue)
        todayLeftValue = view(R.id.todayLeftValue)
        forecastText = view(R.id.forecastText)
        settingsButton = view(R.id.settingsButton)
        monthGoalValue = view(R.id.monthGoalValue)
        monthBar = view(R.id.monthBar)
        monthHeatmap = view(R.id.monthHeatmap)
        weekBars = view(R.id.weekBars)
        weekRingBox = view(R.id.weekRingBox)
        todayRing = view(R.id.todayRing)
        monthPercent = view(R.id.monthPercent)
        monthForecast = view(R.id.monthForecast)
        earningsText = view(R.id.earningsText)
        breakButton = view(R.id.breakButton)
        blobView = view(R.id.blobView)
        blobView.offScreen = pager.currentItem != PAGE_MAIN
        todayLeftLine = view(R.id.todayLeftLine)
        entriesMonthTitle = view(R.id.entriesMonthTitle)
        entriesPrev = view(R.id.entriesPrev)
        entriesNext = view(R.id.entriesNext)

        setUpEdgeToEdge()

        mainButton.setOnClickListener { onMainButton() }
        mainButton.setOnLongClickListener { onMainButtonLongPress(); true }
        prevMonth.setOnClickListener { showPreviousMonth() }
        view<View>(R.id.yearButton).setOnClickListener { YearSheet(this).show(shownMonth.year) }
        earningsText.setOnClickListener { startActivity(Intent(this, PayActivity::class.java)) }
        nextMonth.setOnClickListener { showNextMonth() }
        entriesPrev.setOnClickListener { showPreviousMonth() }
        entriesNext.setOnClickListener { showNextMonth() }
        mainButton.post { blobView.coreRadius = mainButton.width / 2f }
        downloadButton.setOnClickListener { reportUi.choose(shownMonth) }
        bannerButton.setOnClickListener { reportUi.export(YearMonth.now().minusMonths(1)) }
        addButton.setOnClickListener { addEntry() }
        settingsButton.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        breakButton.setOnClickListener { takeBreak() }
        statusText.setOnClickListener { chooseJob() }
        monthHeatmap.onDayTapped = { dayActions(it) }
        setUpMotion()
        setUpWideScreens()
        if (savedInstanceState == null) pendingAction = intent?.action
    }

    // ---------------- Motion & sizing ----------------

    /** Battery saver mode (or the phone's Battery Saver): no extra animations. */
    private var ecoApplied: Boolean? = null

    @SuppressLint("ClickableViewAccessibility") // only animates; the click is still handled by the button
    private fun applyMotion() {
        val eco = Eco.isOn(this)
        if (ecoApplied == eco) return
        ecoApplied = eco
        if (eco) {
            mainButton.setOnTouchListener(null)
            pager.setPageTransformer(null)
            pages.forEach { it.alpha = 1f; it.scaleX = 1f; it.scaleY = 1f }
        } else {
            // The big button gently shrinks while pressed
            mainButton.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(120).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).setDuration(220).start()
                }
                false
            }
            // Pages slide with a little depth
            pager.setPageTransformer { page, position ->
                val p = abs(position).coerceAtMost(1f)
                page.alpha = 1f - 0.35f * p
                page.scaleX = 1f - 0.06f * p
                page.scaleY = 1f - 0.06f * p
            }
        }
        blobView.startIfAllowed()
    }

    private fun setUpMotion() {
        applyMotion()
        val dp = resources.displayMetrics.density
        // The big button (and its blob) fits the space left on the page: full size on most
        // phones, smaller on short screens, so the page never needs scrolling.
        val buttonBox = view<View>(R.id.buttonBox)
        val fullSize = 184 * dp
        buttonBox.addOnLayoutChangeListener { box, _, _, _, _, _, _, _, _ ->
            // the blob around it needs room too
            val size = (min(box.width, box.height) * 0.74f).toInt().coerceIn((96 * dp).toInt(), fullSize.toInt())
            if (mainButton.layoutParams.width != size) box.post { sizeMainButton(size, size / fullSize) }
        }
        // Short screens: drop the long-press hint to make room
        if (resources.configuration.screenHeightDp < 700) {
            view<View>(R.id.longPressHint).visibility = View.GONE
            // the month's forecast line gives way to a readable calendar
            monthForecast.visibility = View.GONE
        }

        // The week ring takes the free space it is given (smaller phones get a smaller ring)
        weekRingBox.addOnLayoutChangeListener { box, _, _, _, _, _, _, _, _ ->
            val size = (min(box.width, box.height) - (12 * dp).toInt()).coerceIn((120 * dp).toInt(), (240 * dp).toInt())
            if (weekRing.indicatorSize != size) box.post { weekRing.indicatorSize = size }
        }
    }

    private fun sizeMainButton(size: Int, scale: Float) {
        val lp = mainButton.layoutParams
        lp.width = size
        lp.height = size
        mainButton.layoutParams = lp
        mainButton.cornerRadius = size / 2
        buttonTextSp = (22f * scale).coerceAtLeast(13f)
        fitButtonText()
        mainButton.iconSize = (44 * resources.displayMetrics.density * scale).toInt()
        mainButton.iconPadding = (8 * resources.displayMetrics.density * scale).toInt()
        blobView.coreRadius = size / 2f
    }

    private var buttonTextSp = 22f

    /** "CHECK OUT" (or the Hebrew text) must fit on one line inside the round button. */
    private fun fitButtonText() {
        val inner = mainButton.layoutParams.width - mainButton.paddingStart - mainButton.paddingEnd
        if (inner <= 0) return
        val room = inner * 0.86f                      // a circle is narrower than its box away from the middle
        val paint = android.graphics.Paint(mainButton.paint)
        var sp = buttonTextSp
        val dm = resources.displayMetrics
        while (sp > 9f) {
            paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, dm)
            if (paint.measureText(mainButton.text.toString()) <= room) break
            sp -= 0.5f
        }
        mainButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }

    private val fontRegular by lazy { ResourcesCompat.getFont(this, R.font.manrope) }
    private val fontNumber by lazy { ResourcesCompat.getFont(this, R.font.manrope_extrabold) }

    /**
     * Draw behind the status and navigation bars (required from Android 15) and pad the
     * header and the bottom of the page so nothing hides under them, on every Android version.
     */
    private fun setUpEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        updateSystemBarIcons(pager.currentItem)
        val header = view<View>(R.id.header)
        Look.header(header)
        val headerTop = header.paddingTop
        val otherPages = listOf(view<View>(R.id.pageWeek), view<View>(R.id.pageMonth), view<View>(R.id.pageEntries))
        val pageTop = otherPages.first().paddingTop
        val pageBottom = pages.first().paddingBottom
        val dotsLp = pageIndicator.layoutParams as ViewGroup.MarginLayoutParams
        val dotsBottom = dotsLp.bottomMargin
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            header.updatePadding(top = headerTop + bars.top)
            otherPages.forEach { it.updatePadding(top = pageTop + bars.top) }
            pages.forEach { it.updatePadding(bottom = pageBottom + bars.bottom) }
            dotsLp.bottomMargin = dotsBottom + bars.bottom
            pageIndicator.layoutParams = dotsLp
            root.updatePadding(left = bars.left, right = bars.right)
            insets
        }
    }

    /** Tablets and landscape: the pages keep a comfortable width in the middle of the screen. */
    private fun setUpWideScreens() {
        val maxWidth = (640 * resources.displayMetrics.density).toInt()
        val base = pages.map { it.paddingStart to it.paddingEnd }
        pager.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val side = ((v.width - maxWidth) / 2).coerceAtLeast(0)
            pages.forEachIndexed { i, page ->
                val (start, end) = base[i]
                if (page.paddingStart != start + side) v.post { page.setPaddingRelative(start + side, page.paddingTop, end + side, page.paddingBottom) }
            }
        }
    }

    // ---------------- Pages (swipe left / right) ----------------

    /** Finds a view inside one of the pages. */
    private fun <T : View> view(id: Int): T =
        pages.firstNotNullOfOrNull { it.findViewById<T>(id) } ?: error("view not found")

    private fun setUpPages() {
        val list = pager.getChildAt(0) as RecyclerView
        list.itemAnimator = null
        list.setItemViewCacheSize(4)
        pages = listOf(R.layout.page_main, R.layout.page_week, R.layout.page_month, R.layout.page_entries)
            .map { layoutInflater.inflate(it, list, false) }
        pager.adapter = PagesAdapter(pages)
        pager.offscreenPageLimit = pages.size - 1     // all pages stay ready: no reloading while swiping
        pageIndicator.count = pages.size
        pageIndicator.onDotTapped = { pager.currentItem = it }
        val backToMain = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() { pager.currentItem = 0 }
        }
        onBackPressedDispatcher.addCallback(this, backToMain)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                pageIndicator.onPageScrolled(position, positionOffset)
            }
            override fun onPageSelected(position: Int) {
                backToMain.isEnabled = position != 0
                updateSystemBarIcons(position)
                pageIndicator.contentDescription = getString(R.string.page_of, position + 1, pages.size)
                if (::elapsedText.isInitialized) restartTicker()      // the live timer is only on the main page
                if (::blobView.isInitialized) blobView.offScreen = position != PAGE_MAIN
            }
        })
    }

    /** White status-bar icons on the coloured header of the main page; dark ones on light pages. */
    private fun updateSystemBarIcons(page: Int) {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNight && page != 0
            isAppearanceLightNavigationBars = !isNight
        }
    }

    /** The pages are built once and kept; the adapter only hands them to the pager. */
    private class PagesAdapter(private val pages: List<View>) : RecyclerView.Adapter<PagesAdapter.Holder>() {
        class Holder(view: View) : RecyclerView.ViewHolder(view)
        override fun getItemCount() = pages.size
        override fun getItemViewType(position: Int) = position
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val page = pages[viewType]
            (page.parent as? ViewGroup)?.removeView(page)
            return Holder(page)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) = Unit
    }

    private fun showPreviousMonth() {
        shownMonth = shownMonth.minusMonths(1)
        refreshMonth()
    }

    private fun showNextMonth() {
        if (shownMonth < YearMonth.now()) {
            shownMonth = shownMonth.plusMonths(1)
            refreshMonth()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openRequestedPage(intent)
        pendingAction = intent.action
    }

    /** App-icon shortcuts (long-press the icon). Runs once, after the data is loaded. */
    private var pendingAction: String? = null

    private fun runShortcut() {
        val action = pendingAction ?: return
        pendingAction = null
        // reopened from Recents: the original shortcut intent comes again, don't repeat it
        if ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        when (action) {
            ACTION_SHORTCUT_ADD -> {
                pager.setCurrentItem(PAGE_ENTRIES, false)
                addEntry()
                ShortcutManagerCompat.reportShortcutUsed(this, "add")
            }
            ACTION_SHORTCUT_WEEK -> {
                pager.setCurrentItem(PAGE_WEEK, false)
                ShortcutManagerCompat.reportShortcutUsed(this, "week")
            }
            ACTION_SHORTCUT_REPORT -> {
                pager.setCurrentItem(PAGE_MONTH, false)
                ShortcutManagerCompat.reportShortcutUsed(this, "report")
            }
        }
    }

    /** A widget asked for a specific page: show it (anything out of range is ignored). */
    private fun openRequestedPage(intent: Intent?) {
        val page = intent?.getIntExtra(EXTRA_PAGE, -1) ?: -1
        if (page in pages.indices) pager.setCurrentItem(page, false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_MONTH, shownMonth.toString())
    }

    override fun onStart() {
        super.onStart()
        lock.onStart()
    }

    override fun onResume() {
        super.onResume()
        lock.onResume()
        if (Look.isOn(this) != builtWithWallpaper) {
            recreate()
            return
        }
        refreshAll()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        settingsUi.onResume()
        applyMotion()
        // Location may have been allowed in the system settings meanwhile
        if (AutoCheckIn.isEnabled(this)) AutoCheckIn.register(applicationContext)
        runShortcut()
        if (!showTipsOnce()) askAboutStaleCheckIn()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    override fun onStop() {
        super.onStop()
        lock.onStop()
    }

    // ---------------- Check in / out ----------------

    private fun onMainButton() {
        mainButton.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val now = System.currentTimeMillis()
        val time = now.toLocalDateTime().format(timeFmt)
        if (active == null) {
            val wasOnBreak = profile.onBreak
            WorkActions.checkIn(this, now)
            settingsUi.askNotificationPermissionIfNeeded()
            snack(getString(if (wasOnBreak) R.string.snack_break_over else R.string.snack_checked_in, time))
        } else {
            val done = (WorkActions.checkOut(this, now) as? WorkActions.Result.CheckedOut)?.session
            snack(getString(R.string.snack_checked_out, time, formatDuration(done?.duration() ?: 0)))
        }
        shownMonth = YearMonth.now()
        refreshAll()
        blobView.pulse()
    }

    /** Long-press: check in / out at a time you choose (e.g. you forgot to tap on arrival). */
    private fun onMainButtonLongPress() {
        val open = active
        val today = LocalDate.now()
        if (open == null) {
            pickTime(R.string.pick_check_in_at, LocalTime.now()) { t ->
                val time = today.atTime(t).toEpochMillis()
                if (time > System.currentTimeMillis()) return@pickTime snack(getString(R.string.err_in_future))
                val joined = store.addCheckInOnly(time)
                snack(
                    if (joined) getString(R.string.snack_in_joined_today, t.format(timeFmt))
                    else getString(R.string.snack_checked_in_plain, t.format(timeFmt))
                )
                shownMonth = YearMonth.now()
                refreshAll()
            }
        } else {
            pickTime(R.string.pick_check_out_at, LocalTime.now()) { t ->
                val time = today.atTime(t).toEpochMillis()
                val start = open.checkIn ?: return@pickTime
                when {
                    time > System.currentTimeMillis() -> snack(getString(R.string.err_out_future))
                    time <= start -> snack(
                        getString(R.string.err_out_after_in, start.toLocalDateTime().format(timeFmt))
                    )
                    else -> {
                        store.update(open.copy(checkOut = time))
                        snack(getString(R.string.snack_checked_out, t.format(timeFmt), formatDuration(time - start)))
                        refreshAll()
                    }
                }
            }
        }
    }

    // ---------------- UI refresh ----------------

    private fun refreshAll() {
        settings = settingsStore.load()
        sessions = store.all()
        active = sessions.activeSession()
        profile = settingsStore.profile
        // A break that was never ended (checked in another way, or a new day): forget it
        if (profile.onBreak) {
            val lastOut = sessions.mapNotNull { it.checkOut }.maxOrNull()
            if (active != null || lastOut == null || lastOut.toLocalDate() != LocalDate.now()) {
                profile = profile.copy(onBreak = false)
                settingsStore.saveProfile(profile)
            }
        }
        refreshStatus()
        refreshMonth()
        refreshBanner()
        tick()
        AppSync.onDataChanged(this)
        restartTicker()            // checked in: every second; checked out: once a minute
    }

    private fun refreshStatus() {
        val open = active
        val start = open?.checkIn
        val color: Int
        val onBreak = open == null && profile.onBreak
        breakButton.visibility = if (open != null) View.VISIBLE else View.GONE
        if (onBreak) {
            color = ContextCompat.getColor(this, R.color.check_in)
            val since = sessions.mapNotNull { it.checkOut }.maxOrNull()?.toLocalDateTime()?.format(timeFmt) ?: ""
            statusText.text = withJob(getString(R.string.status_on_break, since))
            elapsedText.setText(R.string.hint_end_break)
            mainButton.setText(R.string.btn_end_break)
            fitButtonText()
            mainButton.setIconResource(R.drawable.ic_login)
            statusDot.background.mutate().setTint(ContextCompat.getColor(this, R.color.warning))
        } else if (open == null || start == null) {
            color = ContextCompat.getColor(this, R.color.check_in)
            val todayDone = sessions.count { it.isComplete && it.time.toLocalDate() == LocalDate.now() }
            if (todayDone == 0) {
                statusText.text = withJob(getString(R.string.status_not_checked_in))
                elapsedText.setText(R.string.hint_start)
            } else {
                statusText.text = withJob(resources.getQuantityString(R.plurals.status_checked_out_sessions, todayDone, todayDone))
                elapsedText.setText(R.string.hint_break)
            }
            mainButton.setText(R.string.btn_check_in)
            fitButtonText()
            mainButton.setIconResource(R.drawable.ic_login)
            statusDot.background.mutate().setTint(ContextCompat.getColor(this, R.color.text_secondary))
        } else {
            color = ContextCompat.getColor(this, R.color.check_out)
            val since = start.toLocalDateTime()
            val sinceLabel = if (since.toLocalDate() == LocalDate.now()) since.format(timeFmt)
            else since.format(DateTimeFormatter.ofPattern("EEE HH:mm", locale))
            statusText.text = withJob(getString(R.string.status_checked_in_at, sinceLabel), open.job)
            mainButton.setText(R.string.btn_check_out)
            fitButtonText()
            mainButton.setIconResource(R.drawable.ic_logout)
            statusDot.background.mutate().setTint(ContextCompat.getColor(this, R.color.check_in))
        }
        mainButton.backgroundTintList = ColorStateList.valueOf(color)
        blobView.color = color
        blobView.lively = active != null
        // Big live timer while working; a small hint otherwise
        if (active != null) {
            elapsedText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
            elapsedText.typeface = fontNumber
            elapsedText.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        } else {
            elapsedText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            elapsedText.typeface = fontRegular
            elapsedText.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
    }

    private fun tick() {
        val now = LocalDateTime.now()
        // Only what changed is set: no redraw, re-layout or accessibility event for unchanged text
        clockText.setIfChanged(now.format(timeFmt))
        dateText.setIfChanged(now.format(dateFmt))
        greetingText.setIfChanged(
            getString(
                when (now.hour) {
                    in 5..11 -> R.string.greeting_morning
                    in 12..17 -> R.string.greeting_afternoon
                    else -> R.string.greeting_evening
                }
            )
        )
        active?.let { elapsedText.setIfChanged(formatStopwatch(it.duration())) }

        val week = computeWeek(sessions, settings, now)
        todayText.setIfChanged(when {
            !week.isWorkDayToday -> getString(R.string.today_day_off, formatDuration(week.workedTodayMillis))
            week.weekDoneBeforeToday -> getString(R.string.today_only, formatDuration(week.workedTodayMillis))
            else -> getString(R.string.today_of_goal, formatDuration(week.workedTodayMillis), formatDuration(week.todayTargetMillis))
        })
        val goalToday = week.isWorkDayToday && week.todayTargetMillis > 0
        todayLeftLine.setIfChanged(when {
            !week.isWorkDayToday -> getString(R.string.day_off)
            week.weekDoneBeforeToday -> getString(R.string.week_goal_reached_line)
            week.todayReached -> if (week.workedTodayMillis - week.todayTargetMillis >= 60_000)
                getString(R.string.widget_today_extra, formatDuration(week.workedTodayMillis - week.todayTargetMillis))
                else getString(R.string.today_goal_reached_line)
            // at work: when the goal is reached if work goes on without a break
            active != null -> getString(R.string.widget_today_left_at, formatDurationUp(week.todayLeftMillis),
                now.plusSeconds(week.todayLeftMillis / 1000).format(DateTimeFormatter.ofPattern("HH:mm")))
            else -> getString(R.string.today_left_line, formatDurationUp(week.todayLeftMillis))
        })
        todayRing.setProgress(
            week.workedTodayMillis, if (goalToday) week.todayTargetMillis else 0L,
            if (goalToday) getString(R.string.percent, (week.workedTodayMillis * 100 / week.todayTargetMillis).toInt()) else ""
        )
        todayLeftLine.setTextColor(
            if (week.todayReached || week.weekDoneBeforeToday) ContextCompat.getColor(this, R.color.check_in) else Look.accent(this)
        )
        bindWeek(week)

        // Once a minute: update the live row/totals, and notice a 24h-old check-in.
        val minute = System.currentTimeMillis() / 60_000
        if (minute != lastMinute) {
            lastMinute = minute
            if (active != null) {
                if (active?.isActive() == false) refreshAll() else refreshMonth()
            }
        }
    }

    // ---------------- Weekly goal ----------------


    private fun workDaysLabel(s: GoalSettings) = settingsUi.workDaysLabel(s)

    private fun bindWeek(w: WeekStatus) {
        val dayFmt = DateTimeFormatter.ofPattern("d MMM", locale)
        val range = if (w.weekStart == w.weekEnd) w.weekStart.format(dayFmt)
        else "${w.weekStart.format(dayFmt)} – ${w.weekEnd.format(dayFmt)}"
        weekSubtitle.text = if (w.isPartial) {
            resources.getQuantityString(
                R.plurals.week_subtitle_partial, w.workDaysPerWeek,
                range, w.workDaysInWeek, w.workDaysPerWeek
            )
        } else {
            getString(R.string.week_subtitle, range, workDaysLabel(settings))
        }
        weekWorked.text = formatDuration(w.workedMillis)
        weekTarget.text = getString(R.string.week_of_target, formatDuration(w.targetMillis))
        val progress = if (w.targetMillis > 0) (w.workedMillis * 1000 / w.targetMillis).toInt().coerceIn(0, 1000) else 0
        weekRing.setProgressCompat(progress, false)
        bindWeekBars()
        weekRing.setIndicatorColor(
            if (w.weekReached) ContextCompat.getColor(this, R.color.check_in) else Look.accent(this)
        )

        when {
            !w.isWorkDayToday -> {
                todayGoalValue.setText(R.string.day_off)
                todayLeftValue.setText(R.string.no_value)
            }
            w.weekDoneBeforeToday -> {
                todayGoalValue.setText(R.string.no_value)
                todayLeftValue.setText(R.string.goal_done)
            }
            w.todayReached -> {
                todayGoalValue.text = formatDuration(w.todayTargetMillis)
                todayLeftValue.setText(R.string.goal_done)
            }
            else -> {
                todayGoalValue.text = formatDuration(w.todayTargetMillis)
                todayLeftValue.text = formatDurationUp(w.todayLeftMillis)
            }
        }
        todayLeftValue.setTextColor(
            if (w.todayReached || w.weekDoneBeforeToday) ContextCompat.getColor(this, R.color.check_in) else Look.accent(this)
        )

        forecastText.text = when {
            w.workDaysInWeek == 0 -> getString(R.string.forecast_no_workdays)
            w.weekReached && w.extraMillis >= 60_000 -> getString(R.string.forecast_reached_extra, formatDuration(w.extraMillis))
            w.weekReached -> getString(R.string.forecast_reached)
            w.workDaysAfterToday.isEmpty() ->
                getString(R.string.forecast_last_day, formatDurationUp(w.weekLeftMillis), formatDuration(w.targetMillis))
            else -> resources.getQuantityString(
                R.plurals.forecast_days, w.workDaysAfterToday.size,
                formatDurationUp(w.weekLeftMillis), formatDuration(w.perDayAfterTodayMillis), w.workDaysAfterToday.size
            )
        }
    }

    private fun bindWeekBars() {
        val now = LocalDateTime.now()
        val today = now.toLocalDate()
        val totals = dailyTotals(sessions, now)
        val start = today.with(TemporalAdjusters.previousOrSame(settings.weekStart))
        val workDays = settings.workDays.toSet()
        val days = (0..6L).map { i ->
            val d = start.plusDays(i)
            WeekBarsView.Day(
                label = dayLabel(d.dayOfWeek, locale),
                millis = totals[d] ?: 0L,
                isWorkDay = d.dayOfWeek in workDays,
                isToday = d == today,
                inThisMonth = d.month == today.month,
                isFuture = d.isAfter(today)
            )
        }
        weekBars.setData(days, settings.dailyShareMillis)
    }

    private fun refreshMonth() {
        sessions = store.all()
        val list = sessions.filter { YearMonth.from(it.time.toLocalDate()) == shownMonth }
        val sum = list.summarize()

        monthTitle.text = shownMonth.atDay(1).format(monthFmt).replaceFirstChar { it.titlecase(locale) }
        entriesMonthTitle.text = monthTitle.text
        workDaysValue.text = getString(R.string.number, sum.workDays)
        totalHoursValue.text = formatDuration(sum.totalMillis)
        val now = LocalDateTime.now()
        bindMonthGoal(computeMonth(sessions, settings, shownMonth, now))
        val off = (1..shownMonth.lengthOfMonth()).mapNotNull { d ->
            val date = shownMonth.atDay(d)
            settings.offKind(date)?.let { date to it }
        }.toMap()
        monthHeatmap.setData(
            shownMonth, settings.weekStart, settings.workDays.toSet(),
            dailyTotals(sessions, now).filterKeys { YearMonth.from(it) == shownMonth },
            settings.dailyShareMillis, now.toLocalDate(), off
        )
        bindEarnings(list)
        val canGoNext = shownMonth < YearMonth.now()
        for (next in listOf(nextMonth, entriesNext)) {
            next.isEnabled = canGoNext
            next.alpha = if (canGoNext) 1f else 0.25f
        }

        entriesList.render(entriesContainer, emptyText, list, profile)
    }

    /** Monthly goal in the app. The PDF report deliberately shows only days and hours. */
    private fun bindMonthGoal(m: MonthStatus) {
        monthGoalValue.text = getString(R.string.month_progress_value, formatDuration(m.workedMillis), formatDuration(m.targetMillis))
        val progress = if (m.targetMillis > 0) (m.workedMillis * 1000 / m.targetMillis).toInt().coerceIn(0, 1000) else 0
        monthPercent.text = getString(R.string.percent, if (m.targetMillis > 0) (m.workedMillis * 100 / m.targetMillis).toInt() else 0)
        monthBar.setProgressCompat(progress, false)
        monthBar.setIndicatorColor(if (m.reached) ContextCompat.getColor(this, R.color.check_in) else Look.accent(this))
        monthForecast.text = when {
            m.workDaysInMonth == 0 -> getString(R.string.month_no_workdays)
            m.reached && m.extraMillis >= 60_000 -> getString(R.string.month_reached_extra, formatDuration(m.extraMillis))
            m.reached -> getString(R.string.month_reached)
            m.isPastMonth -> getString(R.string.month_past_short, formatDurationUp(m.leftMillis))
            m.workDaysAfterToday == 0 -> getString(R.string.month_forecast_last_day, formatDurationUp(m.leftMillis))
            else -> resources.getQuantityString(
                R.plurals.month_forecast, m.workDaysAfterToday,
                formatDurationUp(m.leftMillis), formatDuration(m.perDayAfterTodayMillis), m.workDaysAfterToday
            )
        }
    }

    /** New month: offer last month's report until it has been downloaded once. */
    private fun refreshBanner() {
        val prev = YearMonth.now().minusMonths(1)
        val hasData = store.sessionsIn(prev).any { it.isComplete }
        if (hasData && !store.isReportExported(prev)) {
            reportBanner.visibility = View.VISIBLE
            bannerText.text = getString(
                R.string.banner_ready, prev.atDay(1).format(DateTimeFormatter.ofPattern("LLLL", locale))
            )
        } else {
            reportBanner.visibility = View.GONE
        }
    }

    // ---------------- Entries, days off, jobs, breaks ----------------

    private fun addEntry(day: LocalDate = if (shownMonth == YearMonth.now()) LocalDate.now() else shownMonth.atDay(1)) =
        editor.add(day, profile.currentJob)

    /** Pay and overtime for the month (only when an hourly rate is set). Never in the report. */
    /**
     * Pay, overtime and job scope for the month (app only). Shown when there is something to say:
     * an hourly rate, part-time, overtime, travel or leave balances. Tap: the Pay & tax page.
     */
    private fun bindEarnings(@Suppress("UNUSED_PARAMETER") list: List<WorkSession>) {
        val b = PayCalc.forMonth(sessions, settings, profile, shownMonth)
        val hasRate = profile.hasPay
        val lines = mutableListOf<String>()
        if (hasRate) lines += getString(if (profile.monthly) R.string.pay_estimate else R.string.earnings, Money.format(Math.round(b.pay).toDouble(), locale))
        if (b.overtimeMs >= 60_000) lines += getString(R.string.month_overtime, formatDuration(b.ot125Ms + b.rest175Ms), formatDuration(b.ot150Ms + b.rest200Ms))
        if (profile.monthly && profile.globalOvertime > 0 && b.globalShortfall >= 1)
            lines += getString(R.string.global_short, Money.format(Math.round(b.globalShortfall).toDouble(), locale))
        if (profile.jobScope < 100) b.actualScope?.let { lines += getString(R.string.pay_scope, it, profile.jobScope) }
        if (profile.travelFare > 0 && b.workDays > 0) lines += getString(R.string.pay_travel, b.workDays, Money.format(PayCalc.travel(b, profile), locale))
        if (shownMonth == YearMonth.now()) Leave.balance(settings, profile)?.let { l ->
            lines += getString(R.string.leave_line, Money.plain(Math.round(l.vacation * 10) / 10.0, locale), Money.plain(Math.round(l.sick * 10) / 10.0, locale))
        }
        earningsText.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
        earningsText.text = lines.joinToString("\n")
    }

    /** Tap a calendar day: add an entry, or mark it as vacation, sick or a holiday. */
    private fun dayActions(date: LocalDate) {
        val kind = settingsStore.load().daysOff[date]
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (!date.isAfter(LocalDate.now())) items += getString(R.string.day_add_entry) to { addEntry(date) }
        if (kind != DayOff.VACATION) items += getString(R.string.day_mark_vacation) to { markDay(date, DayOff.VACATION) }
        if (kind != DayOff.SICK) items += getString(R.string.day_mark_sick) to { markDay(date, DayOff.SICK) }
        if (kind != DayOff.HOLIDAY) items += getString(R.string.day_mark_holiday) to { markDay(date, DayOff.HOLIDAY) }
        if (kind != null) items += getString(R.string.day_clear) to { markDay(date, null) }
        val title = date.format(dateFmt).replaceFirstChar { it.titlecase(locale) }
        val current = settings.offKind(date)?.let { "\n" + getString(dayOffName(it)) } ?: ""
        MaterialAlertDialogBuilder(this)
            .setTitle(title + current)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun dayOffName(k: DayOff) = when (k) {
        DayOff.VACATION -> R.string.day_vacation
        DayOff.SICK -> R.string.day_sick
        DayOff.HOLIDAY -> R.string.day_holiday
    }

    private fun markDay(date: LocalDate, kind: DayOff?) {
        val before = settingsStore.load().daysOff[date]
        settingsStore.setDayOff(date, kind)
        refreshAll()
        val msg = if (kind == null) getString(R.string.day_cleared) else getString(R.string.day_marked, getString(dayOffName(kind)))
        snack(msg, getString(R.string.undo)) {
            settingsStore.setDayOff(date, before)
            refreshAll()
        }
    }

    /** Several jobs: tap the status line to choose which one the next check-in is for. */
    private fun chooseJob() {
        if (!profile.hasJobs) return
        val jobs = listOf(Job(0, getString(R.string.job_main))) + profile.jobs
        val open = active
        val current = open?.job ?: profile.currentJob
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.choose_job)
            .setSingleChoiceItems(jobs.map { it.name }.toTypedArray(), jobs.indexOfFirst { it.id == current }.coerceAtLeast(0)) { d, i ->
                val id = jobs[i].id
                settingsStore.saveProfile(settingsStore.profile.copy(currentJob = id))
                if (open != null && open.job != id) store.update(open.copy(job = id))   // the running entry too
                d.dismiss()
                refreshAll()
            }
            .show()
    }

    private fun withJob(text: String, job: Int = profile.currentJob): String =
        if (!profile.hasJobs) text
        else text + getString(R.string.day_sub_separator) + profile.jobName(job, getString(R.string.job_main)) + " ▾"

    /** Checks out and remembers it's a break: the big button then says "End break". */
    private fun takeBreak() {
        val now = System.currentTimeMillis()
        if (WorkActions.checkOut(this, now) !is WorkActions.Result.CheckedOut) return
        settingsStore.saveProfile(settingsStore.profile.copy(onBreak = true))
        refreshAll()
        snack(getString(R.string.snack_break_started, now.toLocalDateTime().format(timeFmt)))
    }

    // ---------------- First run and forgotten check-outs ----------------

    /** A few friendly tips, once. True if they were shown. */
    private fun showTipsOnce(): Boolean {
        if (profile.tipsSeen) return false
        settingsStore.saveProfile(settingsStore.profile.copy(tipsSeen = true))
        profile = settingsStore.profile
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.tips_title)
            .setMessage(R.string.tips_body)
            .setPositiveButton(R.string.tips_ok, null)
            .show()
        return true
    }

    /** A check-in left open for more than a day: remind once to add the check-out time. */
    private fun askAboutStaleCheckIn() {
        val now = System.currentTimeMillis()
        val stale = sessions.filter { it.hasOnlyCheckIn && !it.isActive(now) && now - (it.checkIn ?: 0) < 14L * 86_400_000 }
            .maxByOrNull { it.checkIn ?: 0 } ?: return
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getLong("stale_asked", 0) == stale.id) return
        prefs.edit { putLong("stale_asked", stale.id) }
        val at = stale.checkIn!!.toLocalDateTime()
        // a gentle reminder, not a dialog in the way
        snack(getString(R.string.stale_msg, at.format(dateFmt), at.format(timeFmt)), getString(R.string.stale_fix), 10_000) { editor.edit(stale) }
    }

    private fun pickTime(@StringRes title: Int, initial: LocalTime, onPicked: (LocalTime) -> Unit) {
        TimePickerDialog(this, { _, h, m -> onPicked(LocalTime.of(h, m)) },
            initial.hour, initial.minute, DateFormat.is24HourFormat(this)).apply {
            setTitle(title)
            show()
        }
    }

    private fun snack(msg: String, action: String? = null, duration: Int = Snackbar.LENGTH_LONG, onAction: (() -> Unit)? = null) {
        val bar = Snackbar.make(root, msg, duration).setAnchorView(pageIndicator)
        if (action != null && onAction != null) bar.setAction(action) { onAction() }
        bar.show()
    }

    companion object {
        private const val KEY_MONTH = "shown_month"
        /** Opens the app on a page (used by the home-screen widgets). */
        const val EXTRA_PAGE = "io.github.on404.worklog.extra.PAGE"
        const val PAGE_MAIN = 0
        const val PAGE_WEEK = 1
        const val PAGE_MONTH = 2
        const val PAGE_ENTRIES = 3
        const val ACTION_SHORTCUT_ADD = "io.github.on404.worklog.action.SHORTCUT_ADD"
        const val ACTION_SHORTCUT_WEEK = "io.github.on404.worklog.action.SHORTCUT_WEEK"
        const val ACTION_SHORTCUT_REPORT = "io.github.on404.worklog.action.SHORTCUT_REPORT"
    }
}
