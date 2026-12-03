package io.github.on404.worklog

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The settings page (SettingsActivity). Every change is saved at once — there is no Save button.
 * Created while the activity is being built (it registers for permission and file-picker results).
 */
class SettingsUi(
    private val activity: AppCompatActivity,
    private val snack: (String, String?, (() -> Unit)?) -> Unit,
    private val onChanged: () -> Unit
) {
    private val settingsStore get() = SettingsStore(activity)
    private val locale get() = activity.appLocale()
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    // ---------------- permissions and file pickers ----------------

    private val notificationPermission =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) onChanged() else snack(activity.getString(R.string.notif_denied), null, null)
        }

    private val backupPicker =
        activity.registerForActivityResult(ActivityResultContracts.CreateDocument(DataBackup.MIME)) { uri ->
            if (uri != null) writeBackup(uri)
        }

    private val restorePicker =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) readBackup(uri)
        }

    private val folderPicker =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null && AutoBackup.useFolder(activity, uri)) {
                snack(activity.getString(R.string.auto_backup_on), null, null)
            }
            refreshAll?.invoke()
        }

    private val importPicker =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importFrom(uri)
        }

    private val foregroundLocation =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) continueLocationSetup()
            else {
                pendingSpotFor = 0
                snack(activity.getString(R.string.auto_need_precise), null, null)
                refreshLocationDialog?.invoke()
            }
        }

    private val backgroundLocation =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            AutoCheckIn.register(activity, force = true)
            refreshLocationDialog?.invoke()
            if (!AutoCheckIn.hasBackgroundPermission(activity)) offerAppSettings()
        }

    /** Asks for the notification permission (Android 13+) when a notification feature is on. */
    fun askNotificationPermissionIfNeeded(force: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val s = settingsStore.load()
        val wants = s.notifications || s.ongoingNotification || s.reminderHours > 0
        if (!wants || Channels.canNotify(activity)) return
        if (!force && settingsStore.notificationPermissionAsked) return
        settingsStore.notificationPermissionAsked = true
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Back from the system settings (location, battery, folder): show the new state. */
    fun onResume() {
        refreshLocationDialog?.invoke()
        refreshAll?.invoke()
    }

    private var refreshAll: (() -> Unit)? = null

    private fun shortDay(d: DayOfWeek) = dayLabel(d, locale)
    fun workDaysLabel(s: GoalSettings) = "${shortDay(s.workDays.first())}–${shortDay(s.workDays.last())}"

    // ---------------- the settings page ----------------

    fun bind(v: View) {
        val hours = v.findViewById<TextInputEditText>(R.id.weeklyHoursInput)
        val hoursLayout = v.findViewById<TextInputLayout>(R.id.weeklyHoursLayout)
        val days = v.findViewById<MaterialButtonToggleGroup>(R.id.workDaysGroup)
        val start = v.findViewById<MaterialButtonToggleGroup>(R.id.weekStartGroup)
        val preview = v.findViewById<TextView>(R.id.settingsPreview)
        val holidays = v.findViewById<MaterialSwitch>(R.id.holidaySwitch)
        val notifySwitch = v.findViewById<MaterialSwitch>(R.id.notifySwitch)
        val ongoingSwitch = v.findViewById<MaterialSwitch>(R.id.ongoingSwitch)
        val reminderSwitch = v.findViewById<MaterialSwitch>(R.id.reminderSwitch)
        val reminderLayout = v.findViewById<TextInputLayout>(R.id.reminderHoursLayout)
        val reminderHours = v.findViewById<TextInputEditText>(R.id.reminderHoursInput)
        val rate = v.findViewById<TextInputEditText>(R.id.rateInput)
        val name = v.findViewById<TextInputEditText>(R.id.nameInput)
        val employer = v.findViewById<TextInputEditText>(R.id.employerInput)
        val weeklyTotals = v.findViewById<MaterialSwitch>(R.id.weeklyTotalsSwitch)
        val eco = v.findViewById<MaterialSwitch>(R.id.ecoSwitch)
        val wallpaper = v.findViewById<MaterialSwitch>(R.id.wallpaperSwitch)
        val languageGroup = v.findViewById<MaterialButtonToggleGroup>(R.id.languageGroup)
        val autoBackup = v.findViewById<MaterialSwitch>(R.id.autoBackupSwitch)
        v.findViewById<Button>(R.id.startSunday).text = DayOfWeek.SUNDAY.getDisplayName(TextStyle.FULL, locale)
        v.findViewById<Button>(R.id.startMonday).text = DayOfWeek.MONDAY.getDisplayName(TextStyle.FULL, locale)
        v.findViewById<TextView>(R.id.holidayHint).setText(R.string.settings_holidays_hint)
        v.findViewById<TextView>(R.id.reportHint).setText(R.string.settings_report_hint)
        v.findViewById<TextView>(R.id.ecoHint).setText(R.string.settings_eco_hint)

        val s0 = settingsStore.load()
        val p0 = settingsStore.profile
        val h = s0.weeklyTargetMinutes / 60.0
        hours.setText(if (h == h.toLong().toDouble()) String.format(Locale.US, "%d", h.toLong()) else String.format(Locale.US, "%.1f", h))
        days.check(if (s0.workDaysPerWeek == 6) R.id.days6 else R.id.days5)
        start.check(if (s0.weekStart == DayOfWeek.SUNDAY) R.id.startSunday else R.id.startMonday)
        holidays.isChecked = s0.israeliHolidays
        notifySwitch.isChecked = s0.notifications
        ongoingSwitch.isChecked = s0.ongoingNotification
        reminderSwitch.isChecked = s0.reminderHours > 0
        reminderHours.setText(String.format(Locale.US, "%d", if (s0.reminderHours > 0) s0.reminderHours else GoalSettings().reminderHours))
        reminderLayout.visibility = if (reminderSwitch.isChecked) View.VISIBLE else View.GONE
        if (p0.hourlyRate > 0) rate.setText(plain(p0.hourlyRate))
        name.setText(p0.name)
        employer.setText(p0.employer)
        weeklyTotals.isChecked = p0.weeklyTotals
        eco.isChecked = p0.ecoMode
        wallpaper.isChecked = p0.wallpaperColors
        wallpaper.visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) View.VISIBLE else View.GONE
        languageGroup.check(
            when (settingsStore.language) {
                AppLanguage.ENGLISH -> R.id.langEnglish
                AppLanguage.HEBREW -> R.id.langHebrew
                else -> R.id.langSystem
            }
        )

        // ---- work week: saved as soon as it is valid ----
        fun saveWeek() {
            val value = hours.text?.toString()?.replace(',', '.')?.toDoubleOrNull()
            val remind = if (!reminderSwitch.isChecked) 0 else reminderHours.text?.toString()?.toIntOrNull()
            hoursLayout.error = if (value == null || value < 1 || value > 100) activity.getString(R.string.settings_invalid_hours) else null
            reminderLayout.error =
                if (remind == null || (reminderSwitch.isChecked && remind !in 1..20)) activity.getString(R.string.settings_invalid_reminder) else null
            if (hoursLayout.error != null || reminderLayout.error != null) return
            val cur = settingsStore.load()
            val s = cur.copy(
                weeklyTargetMinutes = (value!! * 60).roundToInt(),
                workDaysPerWeek = if (days.checkedButtonId == R.id.days6) 6 else 5,
                weekStart = if (start.checkedButtonId == R.id.startSunday) DayOfWeek.SUNDAY else DayOfWeek.MONDAY,
                notifications = notifySwitch.isChecked,
                ongoingNotification = ongoingSwitch.isChecked,
                reminderHours = remind!!,
                israeliHolidays = holidays.isChecked
            )
            preview.text = activity.getString(R.string.settings_preview, workDaysLabel(s), formatDuration(s.weeklyTargetMillis / s.workDaysPerWeek))
            if (s != cur) {
                settingsStore.save(s)
                onChanged()
            }
        }
        hours.doAfterTextChanged { saveWeek() }
        reminderHours.doAfterTextChanged { saveWeek() }
        days.addOnButtonCheckedListener { _, _, on -> if (on) saveWeek() }
        start.addOnButtonCheckedListener { _, _, on -> if (on) saveWeek() }
        holidays.setOnCheckedChangeListener { _, _ -> saveWeek() }
        notifySwitch.setOnCheckedChangeListener { _, on -> saveWeek(); if (on) askNotificationPermissionIfNeeded(true) }
        ongoingSwitch.setOnCheckedChangeListener { _, on -> saveWeek(); if (on) askNotificationPermissionIfNeeded(true) }
        reminderSwitch.setOnCheckedChangeListener { _, on ->
            reminderLayout.visibility = if (on) View.VISIBLE else View.GONE
            saveWeek()
            if (on) askNotificationPermissionIfNeeded(true)
        }
        saveWeek()

        // ---- pay, report, look ----
        fun saveProfile(change: (Profile) -> Profile) {
            val p = settingsStore.profile
            val n = change(p)
            if (n != p) {
                settingsStore.saveProfile(n)
                onChanged()
            }
        }
        rate.doAfterTextChanged { t ->
            val r = t?.toString()?.replace(',', '.')?.toDoubleOrNull() ?: 0.0
            if (r in 0.0..100000.0) saveProfile { it.copy(hourlyRate = r) }
        }
        // ---- paid by the hour, or a monthly salary (with or without global overtime) ----
        val payType = v.findViewById<MaterialButtonToggleGroup>(R.id.payTypeGroup)
        val salary = v.findViewById<TextInputEditText>(R.id.salaryInput)
        val global = v.findViewById<TextInputEditText>(R.id.globalInput)
        val salaryHint = v.findViewById<TextView>(R.id.salaryHint)
        if (p0.monthlySalary > 0) salary.setText(plain(p0.monthlySalary))
        if (p0.globalOvertime > 0) global.setText(plain(p0.globalOvertime))
        fun showPayType() {
            val p = settingsStore.profile
            v.findViewById<View>(R.id.rateLayout).visibility = if (p.monthly) View.GONE else View.VISIBLE
            v.findViewById<View>(R.id.salaryLayout).visibility = if (p.monthly) View.VISIBLE else View.GONE
            v.findViewById<View>(R.id.globalLayout).visibility = if (p.monthly) View.VISIBLE else View.GONE
            salaryHint.visibility = if (p.monthly) View.VISIBLE else View.GONE
            salaryHint.text = if (p.monthlySalary > 0) activity.getString(R.string.settings_salary_hint,
                Money.format(Math.round(p.hourValue * 100) / 100.0, locale), Money.plain(p.fullMonthHours * p.jobScope / 100.0, locale))
            else activity.getString(R.string.settings_salary_hint_empty)
        }
        payType.check(if (p0.monthly) R.id.payMonthly else R.id.payHourly)
        showPayType()
        payType.addOnButtonCheckedListener { _, id, on ->
            if (!on) return@addOnButtonCheckedListener
            saveProfile { it.copy(monthly = id == R.id.payMonthly) }
            showPayType()
        }
        salary.doAfterTextChanged { t ->
            val r = t?.toString()?.replace(",", "")?.toDoubleOrNull() ?: 0.0
            if (r in 0.0..10_000_000.0) { saveProfile { it.copy(monthlySalary = r) }; showPayType() }
        }
        global.doAfterTextChanged { t ->
            val r = t?.toString()?.replace(",", "")?.toDoubleOrNull() ?: 0.0
            if (r in 0.0..1_000_000.0) saveProfile { it.copy(globalOvertime = r) }
        }
        name.doAfterTextChanged { t -> saveProfile { it.copy(name = t?.toString()?.trim().orEmpty().take(80)) } }
        employer.doAfterTextChanged { t -> saveProfile { it.copy(employer = t?.toString()?.trim().orEmpty().take(80)) } }
        weeklyTotals.setOnCheckedChangeListener { _, on -> saveProfile { it.copy(weeklyTotals = on) } }
        eco.setOnCheckedChangeListener { _, on ->
            saveProfile { it.copy(ecoMode = on) }
            AutoCheckIn.register(activity)          // gentler location checks
            WidgetRefresh.reschedule(activity)
        }
        wallpaper.setOnCheckedChangeListener { _, on ->
            saveProfile { it.copy(wallpaperColors = on) }
            activity.recreate()
        }
        languageGroup.addOnButtonCheckedListener { _, id, on ->
            if (!on) return@addOnButtonCheckedListener
            val lang = when (id) {
                R.id.langEnglish -> AppLanguage.ENGLISH
                R.id.langHebrew -> AppLanguage.HEBREW
                else -> AppLanguage.SYSTEM
            }
            if (lang != settingsStore.language) setLanguage(lang)
        }
        v.findViewById<View>(R.id.jobsButton).setOnClickListener { openJobs { refreshAll?.invoke() } }

        // ---- pay rules: job scope, overtime, rest day, travel ----
        val scope = v.findViewById<TextInputEditText>(R.id.scopeInput)
        val scopeHint = v.findViewById<TextView>(R.id.scopeHint)
        val fullWeek = v.findViewById<TextInputEditText>(R.id.fullWeekInput)
        val dayLimit = v.findViewById<TextInputEditText>(R.id.dayLimitInput)
        val fare = v.findViewById<TextInputEditText>(R.id.fareInput)
        val rest = v.findViewById<MaterialButtonToggleGroup>(R.id.restDayGroup)
        scope.setText(p0.jobScope.toString())
        fullWeek.setText(plain(p0.fullWeekHours))
        dayLimit.setText(plain(p0.dayLimitHours))
        if (p0.travelFare > 0) fare.setText(plain(p0.travelFare))
        v.findViewById<Button>(R.id.restFri).text = DayOfWeek.FRIDAY.getDisplayName(TextStyle.SHORT, locale)
        v.findViewById<Button>(R.id.restSat).text = DayOfWeek.SATURDAY.getDisplayName(TextStyle.SHORT, locale)
        v.findViewById<Button>(R.id.restSun).text = DayOfWeek.SUNDAY.getDisplayName(TextStyle.SHORT, locale)
        rest.check(when (p0.restDay) { 5 -> R.id.restFri; 7 -> R.id.restSun; else -> R.id.restSat })
        fun scopeText() {
            val p = settingsStore.profile
            scopeHint.text = activity.getString(R.string.settings_scope_hint, plain(p.fullWeekHours), plain(p.fullWeekHours * p.jobScope / 100.0))
        }
        scopeText()
        fun dbl(t: CharSequence?) = t?.toString()?.replace(',', '.')?.toDoubleOrNull()
        scope.doAfterTextChanged { t ->
            val n = t?.toString()?.toIntOrNull() ?: return@doAfterTextChanged
            if (n !in 1..100) return@doAfterTextChanged
            val before = settingsStore.profile.jobScope
            saveProfile { it.copy(jobScope = n) }
            // the week's hours follow the job scope (they can still be changed by hand)
            if (n != before) hours.setText(plain(Math.round(settingsStore.profile.fullWeekHours * n / 100.0 * 10) / 10.0))
            scopeText()
            showPayType()
        }
        fullWeek.doAfterTextChanged { t -> dbl(t)?.takeIf { it in 1.0..80.0 }?.let { w -> saveProfile { it.copy(fullWeekHours = w) }; scopeText() } }
        dayLimit.doAfterTextChanged { t -> dbl(t)?.takeIf { it in 1.0..16.0 }?.let { d -> saveProfile { it.copy(dayLimitHours = d) } } }
        fare.doAfterTextChanged { t -> (dbl(t) ?: 0.0).takeIf { it in 0.0..1000.0 }?.let { f -> saveProfile { it.copy(travelFare = f) } } }
        rest.addOnButtonCheckedListener { _, id, on ->
            if (on) saveProfile { it.copy(restDay = when (id) { R.id.restFri -> 5; R.id.restSun -> 7; else -> 6 }) }
        }
        v.findViewById<View>(R.id.payTaxButton).setOnClickListener { activity.startActivity(Intent(activity, PayActivity::class.java)) }

        // ---- evening and night pay ----
        val unit = v.findViewById<MaterialButtonToggleGroup>(R.id.shiftUnitGroup)
        val eveTimes = v.findViewById<MaterialButton>(R.id.eveningTimesButton)
        val nightTimes = v.findViewById<MaterialButton>(R.id.nightTimesButton)
        val eveRate = v.findViewById<TextInputEditText>(R.id.eveningRateInput)
        val nightRate = v.findViewById<TextInputEditText>(R.id.nightRateInput)
        val eveLayout = v.findViewById<TextInputLayout>(R.id.eveningRateLayout)
        val nightLayout = v.findViewById<TextInputLayout>(R.id.nightRateLayout)
        fun hm(m: Int) = String.format(Locale.US, "%02d:%02d", m / 60, m % 60)
        fun shiftText() {
            val p = settingsStore.profile
            eveTimes.text = activity.getString(R.string.settings_evening_times, hm(p.eveningFrom), hm(p.eveningTo))
            nightTimes.text = activity.getString(R.string.settings_night_times, hm(p.nightFrom), hm(p.nightTo))
            eveLayout.hint = activity.getString(if (p.shiftPercent) R.string.settings_evening_rate_pct else R.string.settings_evening_rate_amount)
            nightLayout.hint = activity.getString(if (p.shiftPercent) R.string.settings_night_rate_pct else R.string.settings_night_rate_amount)
        }
        if (p0.eveningRate > 0) eveRate.setText(plain(p0.eveningRate))
        if (p0.nightRate > 0) nightRate.setText(plain(p0.nightRate))
        unit.check(if (p0.shiftPercent) R.id.shiftPercent else R.id.shiftAmount)
        shiftText()
        unit.addOnButtonCheckedListener { _, id, on ->
            if (on) { saveProfile { it.copy(shiftPercent = id == R.id.shiftPercent) }; shiftText() }
        }
        eveRate.doAfterTextChanged { t -> (dbl(t) ?: 0.0).takeIf { it in 0.0..100_000.0 }?.let { r -> saveProfile { it.copy(eveningRate = r) } } }
        nightRate.doAfterTextChanged { t -> (dbl(t) ?: 0.0).takeIf { it in 0.0..100_000.0 }?.let { r -> saveProfile { it.copy(nightRate = r) } } }
        /** Asks for the start, then the end of a window. */
        fun pickWindow(from: Int, to: Int, save: (Int, Int) -> Unit) {
            val is24 = android.text.format.DateFormat.is24HourFormat(activity)
            android.app.TimePickerDialog(activity, { _, h1, m1 ->
                android.app.TimePickerDialog(activity, { _, h2, m2 -> save(h1 * 60 + m1, h2 * 60 + m2); shiftText() },
                    to / 60, to % 60, is24).apply { setTitle(R.string.settings_shift_to) }.show()
            }, from / 60, from % 60, is24).apply { setTitle(R.string.settings_shift_from) }.show()
        }
        eveTimes.setOnClickListener {
            val p = settingsStore.profile
            pickWindow(p.eveningFrom, p.eveningTo) { a, b -> saveProfile { it.copy(eveningFrom = a, eveningTo = b) } }
        }
        nightTimes.setOnClickListener {
            val p = settingsStore.profile
            pickWindow(p.nightFrom, p.nightTo) { a, b -> saveProfile { it.copy(nightFrom = a, nightTo = b) } }
        }

        // ---- vacation and sick days ----
        val vacYear = v.findViewById<TextInputEditText>(R.id.vacYearInput)
        val vacStart = v.findViewById<TextInputEditText>(R.id.vacStartInput)
        val sickStart = v.findViewById<TextInputEditText>(R.id.sickStartInput)
        val leaveFrom = v.findViewById<MaterialButton>(R.id.leaveFromButton)
        val leaveStatus = v.findViewById<TextView>(R.id.leaveStatus)
        if (p0.vacationPerYear > 0) vacYear.setText(plain(p0.vacationPerYear))
        if (p0.vacationStart != 0.0) vacStart.setText(plain(p0.vacationStart))
        if (p0.sickStart != 0.0) sickStart.setText(plain(p0.sickStart))
        fun leaveText() {
            val p = settingsStore.profile
            val from = runCatching { java.time.LocalDate.parse(p.leaveFrom) }.getOrNull()
            leaveFrom.text = if (from == null) activity.getString(R.string.settings_leave_from)
            else activity.getString(R.string.settings_leave_from_date, from.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale)))
            val b = Leave.balance(settingsStore.load(), p)
            leaveStatus.visibility = if (b == null) View.GONE else View.VISIBLE
            if (b != null) leaveStatus.text = activity.getString(R.string.leave_line, Money.plain(Math.round(b.vacation * 10) / 10.0, locale), Money.plain(Math.round(b.sick * 10) / 10.0, locale))
        }
        leaveText()
        vacYear.doAfterTextChanged { t -> (dbl(t) ?: 0.0).takeIf { it in 0.0..60.0 }?.let { d -> saveProfile { it.copy(vacationPerYear = d) }; leaveText() } }
        vacStart.doAfterTextChanged { t -> (dbl(t) ?: 0.0).takeIf { it in -365.0..365.0 }?.let { d -> saveProfile { it.copy(vacationStart = d) }; leaveText() } }
        sickStart.doAfterTextChanged { t -> (dbl(t) ?: 0.0).takeIf { it in -365.0..365.0 }?.let { d -> saveProfile { it.copy(sickStart = d) }; leaveText() } }
        leaveFrom.setOnClickListener {
            val cur = runCatching { java.time.LocalDate.parse(settingsStore.profile.leaveFrom) }.getOrNull() ?: java.time.LocalDate.now()
            android.app.DatePickerDialog(activity, { _, y, m, d ->
                saveProfile { it.copy(leaveFrom = java.time.LocalDate.of(y, m + 1, d).toString()) }
                if (settingsStore.profile.vacationPerYear <= 0) vacYear.setText(if (settingsStore.load().workDaysPerWeek == 6) "14" else "12")
                leaveText()
            }, cur.year, cur.monthValue - 1, cur.dayOfMonth).apply { datePicker.maxDate = System.currentTimeMillis() }.show()
        }

        // ---- smart reminders, privacy, import ----
        val smart = v.findViewById<MaterialSwitch>(R.id.smartSwitch)
        smart.isChecked = p0.smartReminders
        smart.setOnCheckedChangeListener { _, on ->
            saveProfile { it.copy(smartReminders = on) }
            SmartReminders.reschedule(activity.applicationContext)
            if (on) askNotificationPermissionIfNeeded(true)
        }
        val lockSwitch = v.findViewById<MaterialSwitch>(R.id.lockSwitch)
        lockSwitch.isChecked = p0.appLock
        lockSwitch.setOnCheckedChangeListener { sw, on ->
            if (on && !AppLock.canLock(activity)) {
                sw.isChecked = false
                snack(activity.getString(R.string.lock_needs_screen_lock), null, null)
                return@setOnCheckedChangeListener
            }
            saveProfile { it.copy(appLock = on) }
        }
        v.findViewById<View>(R.id.backupPasswordButton).setOnClickListener { editBackupPassword { refreshAll?.invoke() } }
        v.findViewById<View>(R.id.importButton).setOnClickListener {
            try {
                importPicker.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/octet-stream"))
            } catch (e: android.content.ActivityNotFoundException) {
                snack(activity.getString(R.string.import_failed), null, null)
            }
        }

        // ---- automatic, battery, data ----
        v.findViewById<View>(R.id.autoButton).setOnClickListener { openLocationDialog { refreshAll?.invoke() } }
        v.findViewById<View>(R.id.batteryButton).setOnClickListener {
            try {
                Toast.makeText(activity, BatteryCheck.openSettings(activity), Toast.LENGTH_LONG).show()
            } catch (e: android.content.ActivityNotFoundException) {
                snack(activity.getString(R.string.battery_no_settings), null, null)
            }
        }
        v.findViewById<View>(R.id.backupButton).setOnClickListener { backupPicker.launch(DataBackup.fileName()) }
        v.findViewById<View>(R.id.restoreButton).setOnClickListener {
            restorePicker.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
        }
        autoBackup.setOnCheckedChangeListener { sw, on ->
            val has = settingsStore.profile.backupFolder.isNotEmpty()
            if (on && !has) {
                sw.isChecked = false                // on only once a folder is chosen
                try {
                    folderPicker.launch(null)
                } catch (e: android.content.ActivityNotFoundException) {
                    snack(activity.getString(R.string.auto_backup_failed), null, null)
                }
            }
            if (!on && has) {
                AutoBackup.stop(activity)
                refreshAll?.invoke()
            }
        }
        v.findViewById<View>(R.id.backupNowButton).setOnClickListener {
            snack(activity.getString(if (AutoBackup.runNow(activity)) R.string.auto_backup_done else R.string.auto_backup_failed), null, null)
            refreshAll?.invoke()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.findViewById<View>(R.id.tileButton).apply {
                visibility = View.VISIBLE
                setOnClickListener {
                    CheckInTileService.requestAdd(activity) { added ->
                        if (added) snack(activity.getString(R.string.tile_added), null, null)
                    }
                }
            }
        }

        refreshAll = {
            v.findViewById<TextView>(R.id.autoStatus).text = autoSummary()
            showBattery(v.findViewById(R.id.batteryStatus))
            val p = settingsStore.profile
            v.findViewById<TextView>(R.id.jobsSummary).text = if (p.hasJobs)
                (listOf(activity.getString(R.string.job_main)) + p.jobs.map { it.name }).joinToString(", ")
            else activity.getString(R.string.jobs_none)
            val on = p.backupFolder.isNotEmpty()
            if (autoBackup.isChecked != on) autoBackup.isChecked = on
            v.findViewById<View>(R.id.backupNowButton).visibility = if (on) View.VISIBLE else View.GONE
            v.findViewById<TextView>(R.id.autoBackupStatus).text = AutoBackup.status(activity)
            v.findViewById<TextView>(R.id.backupPasswordStatus).setText(
                if (BackupPassword.isSet(activity)) R.string.backup_password_on else R.string.backup_password_off
            )
        }
        refreshAll?.invoke()
    }

    private fun plain(d: Double) = if (d == Math.floor(d)) String.format(Locale.US, "%d", d.toLong()) else String.format(Locale.US, "%.2f", d)

    private fun showBattery(v: TextView) {
        val state = BatteryCheck.state(activity)
        v.setText(
            when (state) {
                BatteryCheck.State.UNRESTRICTED -> R.string.battery_ok
                BatteryCheck.State.OPTIMIZED -> R.string.battery_optimized
                BatteryCheck.State.RESTRICTED -> R.string.battery_restricted
            }
        )
        v.setTextColor(ContextCompat.getColor(activity, if (state == BatteryCheck.State.RESTRICTED) R.color.warning else R.color.text_primary))
    }

    /** "" = phone language. Android 13+ remembers it in the system; older versions in AppCompat + our settings. */
    private fun setLanguage(tag: String) {
        settingsStore.language = tag
        AppCompatDelegate.setApplicationLocales(
            if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag)
        )
        AppSync.onDataChanged(activity.applicationContext)
    }

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }

    private fun rowButton(text: CharSequence, outlined: Boolean = true, onClick: () -> Unit) =
        MaterialButton(activity, null, if (outlined) com.google.android.material.R.attr.materialButtonOutlinedStyle else com.google.android.material.R.attr.materialButtonStyle).apply {
            this.text = text
            isAllCaps = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
            setOnClickListener { onClick() }
        }

    private fun hint(text: Int) = TextView(activity).apply {
        setText(text)
        setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
        textSize = 13f
    }

    // ---------------- jobs ----------------

    private fun openJobs(onClosed: () -> Unit) {
        val box = column()
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.settings_jobs)
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton(R.string.close, null)
            .setOnDismissListener { onClosed() }
            .create()
        fun render() {
            box.removeAllViews()
            box.addView(hint(R.string.jobs_explain))
            val p = settingsStore.profile
            box.addView(rowButton(activity.getString(R.string.job_main)) {}.apply { isEnabled = false })
            p.jobs.forEach { j ->
                val label = if (j.hourlyRate > 0) activity.getString(R.string.job_with_rate, j.name, Money.format(j.hourlyRate, locale)) else j.name
                box.addView(rowButton(label) { editJob(j) { render() } })
            }
            if (p.jobs.size < 19) box.addView(rowButton(activity.getString(R.string.job_add), outlined = false) { editJob(Job(0, "")) { render() } })
        }
        render()
        dialog.show()
    }

    private fun editJob(job: Job, done: () -> Unit) {
        val box = column()
        val nameIn = EditText(activity).apply {
            hint = activity.getString(R.string.job_name); setText(job.name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val rateIn = EditText(activity).apply {
            hint = activity.getString(R.string.settings_rate)
            if (job.hourlyRate > 0) setText(plain(job.hourlyRate))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(nameIn)
        box.addView(rateIn)
        val b = MaterialAlertDialogBuilder(activity)
            .setTitle(if (job.id == 0) R.string.job_add else R.string.job_edit)
            .setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val n = nameIn.text.toString().trim().take(40)
                if (n.isEmpty()) return@setPositiveButton
                val r = rateIn.text.toString().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..100000.0 } ?: 0.0
                val p = settingsStore.profile
                val id = if (job.id == 0) (p.jobs.maxOfOrNull { it.id } ?: 0) + 1 else job.id
                val list = if (job.id == 0) p.jobs + Job(id, n, r) else p.jobs.map { if (it.id == id) Job(id, n, r) else it }
                settingsStore.saveProfile(p.copy(jobs = list))
                onChanged()
                done()
            }
            .setNegativeButton(R.string.cancel, null)
        if (job.id != 0) b.setNeutralButton(R.string.delete) { _, _ ->
            val p = settingsStore.profile
            settingsStore.saveProfile(p.copy(jobs = p.jobs.filterNot { it.id == job.id }, currentJob = if (p.currentJob == job.id) 0 else p.currentJob))
            onChanged()
            done()
        }
        b.show()
    }

    // ---------------- backup / restore ----------------

    private fun writeBackup(uri: Uri) {
        try {
            DataBackup.write(activity, uri)
            val n = WorkStore(activity).all().size
            snack(activity.resources.getQuantityString(R.plurals.backup_saved, n, n), null, null)
        } catch (e: Exception) {
            snack(activity.getString(R.string.backup_failed, e.message ?: e.javaClass.simpleName), null, null)
        }
    }

    private fun readBackup(uri: Uri, password: String? = null) {
        val contents = try {
            DataBackup.read(activity, uri, password)
        } catch (e: DataBackup.NeedPassword) {
            return askBackupPassword(e.wrong) { readBackup(uri, it) }
        } catch (e: DataBackup.BadBackup) {
            return snack(activity.getString(e.reason), null, null)
        } catch (e: Exception) {
            return snack(activity.getString(R.string.backup_err_not_backup), null, null)
        }
        val now = WorkStore(activity).all().size
        var message = activity.resources.getQuantityString(R.plurals.restore_question, contents.sessions.size, contents.sessions.size, now)
        if (contents.skipped > 0) {
            message += "\n\n" + activity.resources.getQuantityString(R.plurals.restore_skipped, contents.skipped, contents.skipped)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.restore_title)
            .setMessage(message)
            .setPositiveButton(R.string.restore_replace) { _, _ -> applyRestore(contents, replace = true) }
            .setNeutralButton(R.string.restore_merge) { _, _ -> applyRestore(contents, replace = false) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun applyRestore(contents: DataBackup.Contents, replace: Boolean) {
        val n = DataBackup.apply(activity, contents, replace)
        onChanged()
        val msg = if (replace) activity.resources.getQuantityString(R.plurals.restore_done_replace, n, n)
        else activity.resources.getQuantityString(R.plurals.restore_done_merge, n, n)
        snack(msg, activity.getString(R.string.undo)) {
            if (DataBackup.undoRestore(activity)) {
                onChanged()
                snack(activity.getString(R.string.restore_undone), null, null)
            }
        }
    }

    // ---------------- backup password and import ----------------

    private fun passwordField(hint: Int) = TextInputEditText(activity).apply {
        this.hint = activity.getString(hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun askBackupPassword(wrong: Boolean, then: (String) -> Unit) {
        val input = passwordField(R.string.backup_password)
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.backup_password_needed)
            .setMessage(if (wrong) R.string.backup_password_wrong else R.string.backup_password_needed_msg)
            .setView(LinearLayout(activity).apply { setPadding(dp(24), 0, dp(24), 0); addView(input) })
            .setPositiveButton(R.string.restore) { _, _ -> then(input.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Set, change or remove the password that protects backup files (also the weekly ones). */
    private fun editBackupPassword(done: () -> Unit) {
        val box = column()
        box.addView(hint(R.string.backup_password_explain))
        val a = passwordField(R.string.backup_password)
        val b = passwordField(R.string.backup_password_again)
        box.addView(a)
        box.addView(b)
        val d = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.settings_backup_password)
            .setView(box)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .apply { if (BackupPassword.isSet(activity)) setNeutralButton(R.string.backup_password_remove) { _, _ -> BackupPassword.set(activity, null); done() } }
            .create()
        d.setOnShowListener {
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pw = a.text.toString()
                when {
                    pw.length < 6 -> a.error = activity.getString(R.string.backup_password_short)
                    pw != b.text.toString() -> b.error = activity.getString(R.string.backup_password_mismatch)
                    else -> {
                        BackupPassword.set(activity, pw)
                        d.dismiss()
                        snack(activity.getString(R.string.backup_password_saved), null, null)
                        done()
                    }
                }
            }
        }
        d.show()
    }

    private fun importFrom(uri: Uri) {
        val r = try {
            Importer.read(activity, uri)
        } catch (e: Exception) {
            return snack(activity.getString(R.string.import_failed), null, null)
        }
        if (r.sessions.isEmpty()) return snack(activity.getString(R.string.import_failed), null, null)
        var msg = activity.resources.getQuantityString(R.plurals.import_found, r.sessions.size, r.sessions.size)
        if (r.skipped > 0) msg += "\n" + activity.resources.getQuantityString(R.plurals.restore_skipped, r.skipped, r.skipped)
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.import_title)
            .setMessage(msg)
            .setPositiveButton(R.string.import_add) { _, _ ->
                DataBackup.saveUndo(activity)
                val n = Importer.apply(activity, r)
                onChanged()
                snack(activity.resources.getQuantityString(R.plurals.import_done, n, n), activity.getString(R.string.undo)) {
                    if (DataBackup.undoRestore(activity)) onChanged()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------- auto check-in: workplaces and their zones ----------------

    private var refreshLocationDialog: (() -> Unit)? = null
    private var refreshPlaceDialog: (() -> Unit)? = null
    /** The workplace waiting for "add my current spot" after the permission prompts. */
    private var pendingSpotFor: Int = 0

    fun autoSummary(): String {
        val places = AutoCheckIn.places(activity).filter { it.spots.isNotEmpty() }
        return when {
            !AutoCheckIn.isEnabled(activity) -> activity.getString(R.string.auto_state_off)
            places.isEmpty() -> activity.getString(R.string.auto_state_no_place)
            !AutoCheckIn.hasForegroundPermission(activity) -> activity.getString(R.string.auto_state_need_permission)
            !AutoCheckIn.hasBackgroundPermission(activity) -> activity.getString(R.string.auto_state_need_always)
            else -> activity.resources.getQuantityString(R.plurals.auto_state_places, places.size, places.size)
        }
    }

    @SuppressLint("InflateParams")
    private fun openLocationDialog(onClosed: () -> Unit) {
        val v = activity.layoutInflater.inflate(R.layout.dialog_location, null)
        val switch = v.findViewById<MaterialSwitch>(R.id.autoSwitch)
        val state = v.findViewById<TextView>(R.id.autoState)
        val list = v.findViewById<LinearLayout>(R.id.placesList)
        val add = v.findViewById<View>(R.id.addPlaceButton)

        fun refresh() {
            val on = AutoCheckIn.isEnabled(activity)
            if (switch.isChecked != on) switch.isChecked = on
            state.text = autoSummary()
            val places = AutoCheckIn.places(activity)
            add.isEnabled = on && places.size < AutoCheckIn.MAX_PLACES
            list.removeAllViews()
            places.forEach { w ->
                val label = activity.resources.getQuantityString(R.plurals.place_row, w.spots.size, w.name, w.spots.size, w.radius)
                list.addView(rowButton(label) { editPlace(w) }.apply { isEnabled = on })
            }
        }
        refresh()
        switch.setOnCheckedChangeListener { _, on ->
            if (on == AutoCheckIn.isEnabled(activity)) return@setOnCheckedChangeListener
            if (!on) {
                AutoCheckIn.setEnabled(activity, false)
                AutoCheckIn.register(activity)            // removes the zones
                refresh()
            } else if (!AutoCheckIn.isAvailable(activity)) {
                switch.isChecked = false
                snack(activity.getString(R.string.auto_no_play_services), null, null)
            } else {
                switch.isChecked = false                    // only on after the user agrees
                showDisclosure {
                    AutoCheckIn.setEnabled(activity, true)
                    if (AutoCheckIn.places(activity).isEmpty()) {
                        AutoCheckIn.upsert(activity, AutoCheckIn.Workplace(0, activity.getString(R.string.workplace_default_name), emptyList()))
                    }
                    refresh()
                    continueLocationSetup()
                }
            }
        }
        add.setOnClickListener {
            val n = AutoCheckIn.places(activity).size + 1
            val id = AutoCheckIn.upsert(activity, AutoCheckIn.Workplace(0, activity.getString(R.string.workplace_numbered, n), emptyList()))
            refresh()
            AutoCheckIn.places(activity).firstOrNull { it.id == id }?.let { editPlace(it) }
        }
        refreshLocationDialog = { refresh() }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.auto_title)
            .setView(v)
            .setPositiveButton(R.string.close, null)
            .setOnDismissListener {
                refreshLocationDialog = null
                onClosed()
            }
            .show()
    }

    /** One workplace: name, size of the area around each spot, the spots (a big site can have several), its job. */
    private fun editPlace(w0: AutoCheckIn.Workplace) {
        var w = w0
        val box = column()
        val nameIn = EditText(activity).apply {
            setText(w.name); hint = activity.getString(R.string.workplace_name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val radiusLabel = TextView(activity).apply {
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary)); setPadding(0, dp(12), 0, 0)
        }
        val slider = Slider(activity).apply {
            valueFrom = AutoCheckIn.MIN_RADIUS.toFloat(); valueTo = AutoCheckIn.MAX_RADIUS.toFloat(); stepSize = 50f
            value = (w.radius.coerceIn(AutoCheckIn.MIN_RADIUS, AutoCheckIn.MAX_RADIUS) / 50 * 50).toFloat()
            contentDescription = activity.getString(R.string.auto_radius)
        }
        val spotsText = TextView(activity).apply {
            setPadding(0, dp(8), 0, 0); setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
        }
        fun save() {
            val latest = AutoCheckIn.places(activity).firstOrNull { it.id == w.id } ?: w
            w = latest.copy(name = nameIn.text.toString().trim().ifEmpty { w.name }.take(40), radius = slider.value.toInt(), job = w.job)
            AutoCheckIn.upsert(activity, w)
            AutoCheckIn.register(activity)
        }
        fun render() {
            radiusLabel.text = activity.getString(R.string.workplace_radius, slider.value.toInt())
            spotsText.text = if (w.spots.isEmpty()) activity.getString(R.string.workplace_no_spots)
            else activity.resources.getQuantityString(R.plurals.workplace_spots, w.spots.size, w.spots.size)
        }
        slider.addOnChangeListener { _, _, _ -> render() }
        box.addView(hint(R.string.workplace_explain))
        box.addView(nameIn)
        box.addView(radiusLabel)
        box.addView(slider)
        box.addView(spotsText)
        box.addView(rowButton(activity.getString(R.string.workplace_add_here), outlined = false) {
            save()
            if (w.spots.size >= AutoCheckIn.MAX_SPOTS) return@rowButton snack(activity.getString(R.string.workplace_full), null, null)
            pendingSpotFor = w.id
            continueLocationSetup()
        })
        box.addView(rowButton(activity.getString(R.string.workplace_add_coords)) {
            if (w.spots.size >= AutoCheckIn.MAX_SPOTS) return@rowButton snack(activity.getString(R.string.workplace_full), null, null)
            val input = EditText(activity).apply { hint = "32.0853, 34.7818"; inputType = InputType.TYPE_CLASS_TEXT }
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.workplace_add_coords)
                .setMessage(R.string.workplace_coords_help)
                .setView(LinearLayout(activity).apply { setPadding(dp(24), 0, dp(24), 0); addView(input) })
                .setPositiveButton(R.string.save) { _, _ ->
                    val spot = AutoCheckIn.parseCoordinates(input.text.toString())
                    if (spot == null) snack(activity.getString(R.string.workplace_bad_coords), null, null)
                    else {
                        save()
                        w = w.copy(spots = w.spots + spot)
                        AutoCheckIn.upsert(activity, w)
                        continueLocationSetup()
                        render()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        })
        box.addView(rowButton(activity.getString(R.string.workplace_remove_spot)) {
            if (w.spots.isNotEmpty()) {
                save()
                w = w.copy(spots = w.spots.dropLast(1))
                AutoCheckIn.upsert(activity, w)
                AutoCheckIn.register(activity)
                render()
            }
        })
        val p = settingsStore.profile
        if (p.hasJobs) {
            val jobs = listOf(Job(0, activity.getString(R.string.job_main))) + p.jobs
            val jobButton = rowButton("") {}
            fun jobLabel() = activity.getString(R.string.workplace_job_is, jobs.firstOrNull { it.id == w.job }?.name ?: jobs[0].name)
            jobButton.text = jobLabel()
            jobButton.setOnClickListener {
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.workplace_job)
                    .setSingleChoiceItems(jobs.map { it.name }.toTypedArray(), jobs.indexOfFirst { it.id == w.job }.coerceAtLeast(0)) { d, i ->
                        w = w.copy(job = jobs[i].id); save(); jobButton.text = jobLabel(); d.dismiss()
                    }
                    .show()
            }
            box.addView(jobButton)
        }
        box.addView(hint(R.string.workplace_tip).apply { setPadding(0, dp(10), 0, 0) })
        render()
        refreshPlaceDialog = {
            w = AutoCheckIn.places(activity).firstOrNull { it.id == w.id } ?: w
            render()
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.workplace_title)
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton(R.string.done) { _, _ -> save() }
            .setNeutralButton(R.string.delete) { _, _ ->
                AutoCheckIn.remove(activity, w.id)
                AutoCheckIn.register(activity)
            }
            .setOnDismissListener {
                refreshPlaceDialog = null
                refreshLocationDialog?.invoke()
            }
            .show()
    }

    /** Google Play requires telling people clearly, before asking, why location is used in the background. */
    private fun showDisclosure(onAgree: () -> Unit) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.auto_disclosure_title)
            .setMessage(R.string.auto_disclosure)
            .setPositiveButton(R.string.auto_disclosure_ok) { _, _ -> onAgree() }
            .setNegativeButton(R.string.auto_disclosure_no, null)
            .show()
    }

    /** Step by step: precise location → (a spot, if one was asked for) → "Allow all the time" → start watching. */
    private fun continueLocationSetup() {
        if (!AutoCheckIn.isEnabled(activity)) return
        when {
            !AutoCheckIn.hasForegroundPermission(activity) -> foregroundLocation.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
            pendingSpotFor != 0 -> addCurrentSpot(pendingSpotFor)
            !AutoCheckIn.hasBackgroundPermission(activity) && AutoCheckIn.hasSpots(activity) -> askBackground()
            else -> {
                AutoCheckIn.register(activity)
                refreshLocationDialog?.invoke()
            }
        }
    }

    private fun addCurrentSpot(placeId: Int) {
        pendingSpotFor = 0
        val waiting = MaterialAlertDialogBuilder(activity).setMessage(R.string.auto_finding).setCancelable(false).show()
        AutoCheckIn.currentLocation(activity) { loc ->
            if (activity.isFinishing || activity.isDestroyed) return@currentLocation
            waiting.dismiss()
            val w = AutoCheckIn.places(activity).firstOrNull { it.id == placeId }
            if (loc == null || w == null) {
                snack(activity.getString(R.string.auto_no_location), null, null)
            } else if (w.spots.size < AutoCheckIn.MAX_SPOTS) {
                AutoCheckIn.upsert(activity, w.copy(spots = w.spots + AutoCheckIn.Spot(loc.latitude, loc.longitude)))
                snack(activity.getString(R.string.auto_place_saved), null, null)
            }
            refreshPlaceDialog?.invoke()
            refreshLocationDialog?.invoke()
            if (loc != null) continueLocationSetup()
        }
    }

    private fun askBackground() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            AutoCheckIn.register(activity)
            return
        }
        val label = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            activity.packageManager.backgroundPermissionOptionLabel else activity.getString(R.string.auto_allow_all_time)
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.auto_always_title)
            .setMessage(activity.getString(R.string.auto_always_msg, label))
            .setPositiveButton(R.string.auto_always_ok) { _, _ ->
                backgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> refreshLocationDialog?.invoke() }
            .show()
    }

    /** Android said no without asking (asked too often): the app's settings page is the way. */
    private fun offerAppSettings() {
        MaterialAlertDialogBuilder(activity)
            .setMessage(R.string.auto_open_settings)
            .setPositiveButton(R.string.auto_open_settings_btn) { _, _ ->
                activity.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
