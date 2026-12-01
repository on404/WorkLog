package com.example.worklog

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var store: WorkStore
    private var sessions: List<WorkSession> = emptyList()
    private var active: WorkSession? = null
    private var shownMonth: YearMonth = YearMonth.now()
    private var lastMinute = -1L

    private val locale get() = Locale.getDefault()
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
    private val dateFmt get() = DateTimeFormatter.ofPattern("EEEE, d MMMM", locale)
    private val monthFmt get() = DateTimeFormatter.ofPattern("LLLL yyyy", locale)
    private val shortDateFmt get() = DateTimeFormatter.ofPattern("d MMMM", locale)

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 1000)
        }
    }

    // Views
    private lateinit var root: View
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = WorkStore(this)
        savedInstanceState?.getString(KEY_MONTH)?.let { shownMonth = YearMonth.parse(it) }

        root = findViewById(R.id.root)
        greetingText = findViewById(R.id.greetingText)
        dateText = findViewById(R.id.dateText)
        clockText = findViewById(R.id.clockText)
        reportBanner = findViewById(R.id.reportBanner)
        bannerText = findViewById(R.id.bannerText)
        bannerButton = findViewById(R.id.bannerButton)
        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        elapsedText = findViewById(R.id.elapsedText)
        mainButton = findViewById(R.id.mainButton)
        todayText = findViewById(R.id.todayText)
        monthTitle = findViewById(R.id.monthTitle)
        prevMonth = findViewById(R.id.prevMonth)
        nextMonth = findViewById(R.id.nextMonth)
        workDaysValue = findViewById(R.id.workDaysValue)
        totalHoursValue = findViewById(R.id.totalHoursValue)
        downloadButton = findViewById(R.id.downloadButton)
        addButton = findViewById(R.id.addButton)
        emptyText = findViewById(R.id.emptyText)
        entriesContainer = findViewById(R.id.entriesContainer)

        mainButton.setOnClickListener { onMainButton() }
        mainButton.setOnLongClickListener { onMainButtonLongPress(); true }
        prevMonth.setOnClickListener { shownMonth = shownMonth.minusMonths(1); refreshMonth() }
        nextMonth.setOnClickListener {
            if (shownMonth < YearMonth.now()) {
                shownMonth = shownMonth.plusMonths(1)
                refreshMonth()
            }
        }
        downloadButton.setOnClickListener { exportReport(shownMonth) }
        bannerButton.setOnClickListener { exportReport(YearMonth.now().minusMonths(1)) }
        addButton.setOnClickListener { addManualEntry() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_MONTH, shownMonth.toString())
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    // ---------------- Check in / out ----------------

    private fun onMainButton() {
        mainButton.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val now = System.currentTimeMillis()
        if (active == null) {
            store.checkIn(now)
            snack("Checked in at ${now.toLocalDateTime().format(timeFmt)} — have a great day! ☀️")
        } else {
            val done = store.checkOut(now)
            snack("Checked out at ${now.toLocalDateTime().format(timeFmt)} — worked ${formatDuration(done?.duration() ?: 0)} 👏")
        }
        shownMonth = YearMonth.now()
        refreshAll()
    }

    /** Long-press: check in / out at a time you choose (e.g. you forgot to tap on arrival). */
    private fun onMainButtonLongPress() {
        val open = active
        val today = LocalDate.now()
        if (open == null) {
            pickTime("Check in at…", LocalTime.now()) { t ->
                val time = today.atTime(t).toEpochMillis()
                if (time > System.currentTimeMillis()) return@pickTime snack("Check-in can't be in the future")
                val joined = store.addCheckInOnly(time)
                snack(if (joined) "Check-in ${t.format(timeFmt)} added to today's check-out"
                      else "Checked in at ${t.format(timeFmt)}")
                shownMonth = YearMonth.now()
                refreshAll()
            }
        } else {
            pickTime("Check out at…", LocalTime.now()) { t ->
                val time = today.atTime(t).toEpochMillis()
                val start = open.checkIn ?: return@pickTime
                when {
                    time > System.currentTimeMillis() -> snack("Check-out can't be in the future")
                    time <= start -> snack("Check-out must be after check-in (${start.toLocalDateTime().format(timeFmt)})")
                    else -> {
                        store.update(open.copy(checkOut = time))
                        snack("Checked out at ${t.format(timeFmt)} — worked ${formatDuration(time - start)} 👏")
                        refreshAll()
                    }
                }
            }
        }
    }

    // ---------------- UI refresh ----------------

    private fun refreshAll() {
        sessions = store.all()
        active = sessions.activeSession()
        refreshStatus()
        refreshMonth()
        refreshBanner()
        tick()
    }

    private fun refreshStatus() {
        val open = active
        val start = open?.checkIn
        val color: Int
        if (open == null || start == null) {
            color = ContextCompat.getColor(this, R.color.check_in)
            statusText.text = "You're not checked in"
            elapsedText.text = "Tap the button when you start work"
            mainButton.text = "CHECK IN"
            mainButton.setIconResource(R.drawable.ic_login)
            statusDot.background.mutate().setTint(ContextCompat.getColor(this, R.color.text_secondary))
        } else {
            color = ContextCompat.getColor(this, R.color.check_out)
            val since = start.toLocalDateTime()
            val sinceLabel = if (since.toLocalDate() == LocalDate.now()) since.format(timeFmt)
            else since.format(DateTimeFormatter.ofPattern("EEE HH:mm", locale))
            statusText.text = "Checked in at $sinceLabel"
            mainButton.text = "CHECK OUT"
            mainButton.setIconResource(R.drawable.ic_logout)
            statusDot.background.mutate().setTint(ContextCompat.getColor(this, R.color.check_in))
        }
        mainButton.backgroundTintList = ColorStateList.valueOf(color)
    }

    private fun tick() {
        val now = LocalDateTime.now()
        clockText.text = now.format(timeFmt)
        dateText.text = now.format(dateFmt)
        greetingText.text = when (now.hour) {
            in 5..11 -> "Good morning 👋"
            in 12..17 -> "Good afternoon 👋"
            else -> "Good evening 👋"
        }
        active?.let { elapsedText.text = "Working for ${formatStopwatch(it.duration())}" }

        val today = LocalDate.now()
        val todayMillis = sessions
            .filter { it.time.toLocalDate() == today && (it.isComplete || it.isActive()) }
            .sumOf { it.duration() }
        todayText.text = "Today: ${formatDuration(todayMillis)}"

        // Once a minute: update the live row/totals, and notice a 24h-old check-in.
        val minute = System.currentTimeMillis() / 60_000
        if (minute != lastMinute) {
            lastMinute = minute
            if (active != null) {
                if (active?.isActive() == false) refreshAll() else refreshMonth()
            }
        }
    }

    private fun refreshMonth() {
        sessions = store.all()
        val list = sessions.filter { YearMonth.from(it.time.toLocalDate()) == shownMonth }
        val sum = list.summarize()

        monthTitle.text = shownMonth.atDay(1).format(monthFmt).replaceFirstChar { it.titlecase(locale) }
        workDaysValue.text = sum.workDays.toString()
        totalHoursValue.text = formatDuration(sum.totalMillis)
        val canGoNext = shownMonth < YearMonth.now()
        nextMonth.isEnabled = canGoNext
        nextMonth.alpha = if (canGoNext) 1f else 0.25f

        entriesContainer.removeAllViews()
        emptyText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        val inflater = LayoutInflater.from(this)
        val green = ContextCompat.getColor(this, R.color.check_in)
        val warning = ContextCompat.getColor(this, R.color.warning)

        // Newest first on screen (the PDF is in date order).
        list.sortedByDescending { it.time }.forEach { s ->
            val row = inflater.inflate(R.layout.item_entry, entriesContainer, false)
            val day = s.time.toLocalDateTime()
            row.findViewById<TextView>(R.id.dayNum).text = day.dayOfMonth.toString()
            row.findViewById<TextView>(R.id.dayName).text =
                day.format(DateTimeFormatter.ofPattern("EEE", locale))
            val times = row.findViewById<TextView>(R.id.timesText)
            val sub = row.findViewById<TextView>(R.id.subText)
            val dur = row.findViewById<TextView>(R.id.durationText)

            val inLabel = s.checkIn?.toLocalDateTime()?.format(timeFmt) ?: "--:--"
            val outLdt = s.checkOut?.toLocalDateTime()
            val nextDay = if (s.checkIn != null && outLdt != null &&
                outLdt.toLocalDate() != s.checkIn.toLocalDate()) " (+1)" else ""

            when {
                s.isComplete -> {
                    times.text = "$inLabel  →  ${outLdt!!.format(timeFmt)}$nextDay"
                    sub.text = "Check in  →  Check out"
                    dur.text = formatDuration(s.duration())
                }
                s.isActive() -> {
                    times.text = "$inLabel  →  now"
                    sub.text = "In progress"
                    sub.setTextColor(green)
                    dur.text = formatDuration(s.duration())
                    dur.setTextColor(green)
                }
                s.hasOnlyCheckIn -> {
                    times.text = "$inLabel  →  --:--"
                    sub.text = "Check-in only · tap to add check-out"
                    sub.setTextColor(warning)
                    dur.text = "—"
                }
                else -> {
                    times.text = "--:--  →  ${outLdt?.format(timeFmt)}"
                    sub.text = "Check-out only · tap to add check-in"
                    sub.setTextColor(warning)
                    dur.text = "—"
                }
            }
            row.setOnClickListener { editEntry(s) }
            entriesContainer.addView(row)
        }
    }

    /** New month: offer last month's report until it has been downloaded once. */
    private fun refreshBanner() {
        val prev = YearMonth.now().minusMonths(1)
        val hasData = store.sessionsIn(prev).any { it.isComplete }
        if (hasData && !store.isReportExported(prev)) {
            reportBanner.visibility = View.VISIBLE
            bannerText.text = "Your ${prev.atDay(1).format(DateTimeFormatter.ofPattern("LLLL", locale))} report is ready"
        } else {
            reportBanner.visibility = View.GONE
        }
    }

    // ---------------- PDF report ----------------

    private fun exportReport(month: YearMonth) {
        val list = store.sessionsIn(month)
        val monthName = month.atDay(1).format(monthFmt)
        if (list.isEmpty()) {
            snack("No entries in $monthName yet")
            return
        }
        try {
            val uri = ReportExporter.export(this, month, list)
            store.markReportExported(month)
            refreshBanner()
            MaterialAlertDialogBuilder(this)
                .setTitle("Report saved ✅")
                .setMessage("${ReportExporter.fileName(month)} was saved to your Downloads folder.")
                .setPositiveButton("Open") { _, _ -> openPdf(uri) }
                .setNeutralButton("Share") { _, _ -> sharePdf(uri) }
                .setNegativeButton("Close", null)
                .show()
        } catch (e: Exception) {
            snack("Could not create the report: ${e.message}")
        }
    }

    private fun openPdf(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            snack("No PDF viewer found — try Share instead")
        }
    }

    private fun sharePdf(uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, "Share report"))
    }

    // ---------------- Edit / add / delete ----------------

    private fun editEntry(s: WorkSession) {
        val inOption = if (s.checkIn != null) "Change check-in time" else "Add check-in time"
        val outOption = if (s.checkOut != null) "Change check-out time" else "Add check-out time"
        val options = arrayOf(inOption, outOption, "Delete entry")
        MaterialAlertDialogBuilder(this)
            .setTitle(s.time.toLocalDateTime().format(dateFmt))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> setCheckIn(s)
                    1 -> setCheckOut(s)
                    else -> confirmDelete(s)
                }
            }
            .show()
    }

    private fun setCheckIn(s: WorkSession) {
        val day = s.time.toLocalDate()
        val initial = s.checkIn?.toLocalDateTime()?.toLocalTime() ?: LocalTime.of(9, 0)
        pickTime("Check-in time", initial) { t ->
            val newIn = day.atTime(t).toEpochMillis()
            val out = s.checkOut
            when {
                newIn > System.currentTimeMillis() -> snack("Check-in can't be in the future")
                out != null && newIn >= out -> snack("Check-in must be before check-out")
                else -> { store.update(s.copy(checkIn = newIn)); refreshAll() }
            }
        }
    }

    private fun setCheckOut(s: WorkSession) {
        val start = s.checkIn
        val initial = s.checkOut?.toLocalDateTime()?.toLocalTime() ?: LocalTime.of(17, 0)
        pickTime("Check-out time", initial) { t ->
            val newOut = if (start != null) checkOutAfter(start.toLocalDateTime(), t)
            else s.time.toLocalDate().atTime(t).toEpochMillis()
            if (newOut > System.currentTimeMillis()) snack("Check-out can't be in the future")
            else { store.update(s.copy(checkOut = newOut)); refreshAll() }
        }
    }

    private fun confirmDelete(s: WorkSession) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete this entry?")
            .setMessage("This can't be undone.")
            .setPositiveButton("Delete") { _, _ -> store.delete(s.id); refreshAll(); snack("Entry deleted") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** "+ Add": pick a date, then add check-in and check-out, check-in only, or check-out only. */
    private fun addManualEntry() {
        val initial = if (shownMonth == YearMonth.now()) LocalDate.now() else shownMonth.atDay(1)
        val dialog = DatePickerDialog(this, { _, y, m, d ->
            val date = LocalDate.of(y, m + 1, d)
            val options = arrayOf("Check-in and check-out", "Check-in only", "Check-out only")
            MaterialAlertDialogBuilder(this)
                .setTitle("Add to ${date.format(shortDateFmt)}")
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> addFull(date)
                        1 -> addInOnly(date)
                        else -> addOutOnly(date)
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
        dialog.datePicker.maxDate = System.currentTimeMillis()
        dialog.show()
    }

    private fun addFull(date: LocalDate) {
        pickTime("Check-in time", LocalTime.of(9, 0)) { inTime ->
            pickTime("Check-out time", LocalTime.of(17, 0)) { outTime ->
                val start = date.atTime(inTime)
                val end = checkOutAfter(start, outTime)
                if (end > System.currentTimeMillis()) {
                    snack("Check-out can't be in the future")
                } else {
                    store.addFull(start.toEpochMillis(), end)
                    afterAdd(date, "Entry added for ${date.format(shortDateFmt)}")
                }
            }
        }
    }

    private fun addInOnly(date: LocalDate) {
        pickTime("Check-in time", LocalTime.of(9, 0)) { t ->
            val time = date.atTime(t).toEpochMillis()
            if (time > System.currentTimeMillis()) return@pickTime snack("Check-in can't be in the future")
            val joined = store.addCheckInOnly(time)
            afterAdd(date, if (joined) "Check-in added to the existing check-out"
                           else "Check-in ${t.format(timeFmt)} added for ${date.format(shortDateFmt)}")
        }
    }

    private fun addOutOnly(date: LocalDate) {
        pickTime("Check-out time", LocalTime.of(17, 0)) { t ->
            val time = date.atTime(t).toEpochMillis()
            if (time > System.currentTimeMillis()) return@pickTime snack("Check-out can't be in the future")
            val joined = store.addCheckOutOnly(time)
            afterAdd(date, if (joined) "Check-out added to the open check-in"
                           else "Check-out ${t.format(timeFmt)} added for ${date.format(shortDateFmt)}")
        }
    }

    private fun afterAdd(date: LocalDate, message: String) {
        shownMonth = YearMonth.from(date)
        refreshAll()
        snack(message)
    }

    /** Check-out on the same day, or the next day if the time is not after check-in (night shift). */
    private fun checkOutAfter(start: LocalDateTime, time: LocalTime): Long {
        var end = start.toLocalDate().atTime(time)
        if (!end.isAfter(start)) end = end.plusDays(1)
        return end.toEpochMillis()
    }

    private fun pickTime(title: String, initial: LocalTime, onPicked: (LocalTime) -> Unit) {
        TimePickerDialog(this, { _, h, m -> onPicked(LocalTime.of(h, m)) },
            initial.hour, initial.minute, DateFormat.is24HourFormat(this)).apply {
            setTitle(title)
            show()
        }
    }

    private fun snack(msg: String) = Snackbar.make(root, msg, Snackbar.LENGTH_LONG).show()

    companion object {
        private const val KEY_MONTH = "shown_month"
    }
}
