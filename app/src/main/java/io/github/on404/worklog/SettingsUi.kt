package io.github.on404.worklog

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The ⚙ settings: work week, notifications, auto check-in by location, language,
 * Quick Settings tile, and back up / restore. Created while the activity is being built
 * (it registers for permission and file-picker results).
 */
class SettingsUi(
    private val activity: AppCompatActivity,
    private val snack: (String, String?, (() -> Unit)?) -> Unit,
    private val onChanged: () -> Unit
) {
    private val settingsStore get() = SettingsStore(activity)
    private val locale get() = activity.appLocale()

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

    private val foregroundLocation =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) continueLocationSetup()
            else {
                snack(activity.getString(R.string.auto_need_precise), null, null)
                refreshLocationDialog?.invoke()
            }
        }

    private val backgroundLocation =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            AutoCheckIn.register(activity)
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

    /** Back from the system settings (e.g. "Allow all the time", battery): show the new state. */
    fun onResume() {
        refreshLocationDialog?.invoke()
        refreshBattery?.invoke()
    }

    private var refreshBattery: (() -> Unit)? = null

    private fun showBattery(v: TextView) {
        val state = BatteryCheck.state(activity)
        v.setText(
            when (state) {
                BatteryCheck.State.UNRESTRICTED -> R.string.battery_ok
                BatteryCheck.State.OPTIMIZED -> R.string.battery_optimized
                BatteryCheck.State.RESTRICTED -> R.string.battery_restricted
            }
        )
        v.setTextColor(
            androidx.core.content.ContextCompat.getColor(
                activity, if (state == BatteryCheck.State.RESTRICTED) R.color.warning else R.color.text_primary
            )
        )
    }

    // ---------------- the settings dialog ----------------

    @SuppressLint("InflateParams") // dialog content has no parent
    fun open() {
        val view = activity.layoutInflater.inflate(R.layout.dialog_settings, null)
        val hours = view.findViewById<TextInputEditText>(R.id.weeklyHoursInput)
        val days = view.findViewById<MaterialButtonToggleGroup>(R.id.workDaysGroup)
        val start = view.findViewById<MaterialButtonToggleGroup>(R.id.weekStartGroup)
        val notifySwitch = view.findViewById<MaterialSwitch>(R.id.notifySwitch)
        val ongoingSwitch = view.findViewById<MaterialSwitch>(R.id.ongoingSwitch)
        val reminderSwitch = view.findViewById<MaterialSwitch>(R.id.reminderSwitch)
        val reminderLayout = view.findViewById<TextInputLayout>(R.id.reminderHoursLayout)
        val reminderHours = view.findViewById<TextInputEditText>(R.id.reminderHoursInput)
        val languageGroup = view.findViewById<MaterialButtonToggleGroup>(R.id.languageGroup)
        val preview = view.findViewById<TextView>(R.id.settingsPreview)
        val autoStatus = view.findViewById<TextView>(R.id.autoStatus)
        view.findViewById<Button>(R.id.startSunday).text = DayOfWeek.SUNDAY.getDisplayName(TextStyle.FULL, locale)
        view.findViewById<Button>(R.id.startMonday).text = DayOfWeek.MONDAY.getDisplayName(TextStyle.FULL, locale)

        val current = settingsStore.load()
        val h = current.weeklyTargetMinutes / 60.0
        hours.setText(if (h == h.toLong().toDouble()) String.format(Locale.US, "%d", h.toLong()) else String.format(Locale.US, "%.1f", h))
        days.check(if (current.workDaysPerWeek == 6) R.id.days6 else R.id.days5)
        start.check(if (current.weekStart == DayOfWeek.SUNDAY) R.id.startSunday else R.id.startMonday)
        notifySwitch.isChecked = current.notifications
        ongoingSwitch.isChecked = current.ongoingNotification
        reminderSwitch.isChecked = current.reminderHours > 0
        reminderHours.setText((if (current.reminderHours > 0) current.reminderHours else GoalSettings().reminderHours).toString())
        reminderLayout.visibility = if (reminderSwitch.isChecked) View.VISIBLE else View.GONE
        languageGroup.check(
            when (settingsStore.language) {
                AppLanguage.ENGLISH -> R.id.langEnglish
                AppLanguage.HEBREW -> R.id.langHebrew
                else -> R.id.langSystem
            }
        )
        autoStatus.text = autoSummary()
        val batteryStatus = view.findViewById<TextView>(R.id.batteryStatus)
        refreshBattery = { showBattery(batteryStatus) }
        showBattery(batteryStatus)
        view.findViewById<View>(R.id.batteryButton).setOnClickListener {
            try {
                val hint = BatteryCheck.openSettings(activity)
                android.widget.Toast.makeText(activity, hint, android.widget.Toast.LENGTH_LONG).show()
            } catch (e: android.content.ActivityNotFoundException) {
                snack(activity.getString(R.string.battery_no_settings), null, null)
            }
        }

        fun read(): GoalSettings? {
            val value = hours.text?.toString()?.replace(',', '.')?.toDoubleOrNull() ?: return null
            if (value < 1 || value > 100) return null
            val remind = if (!reminderSwitch.isChecked) 0
            else reminderHours.text?.toString()?.toIntOrNull()?.takeIf { it in 1..20 } ?: return null
            return GoalSettings(
                weeklyTargetMinutes = (value * 60).roundToInt(),
                workDaysPerWeek = if (days.checkedButtonId == R.id.days6) 6 else 5,
                weekStart = if (start.checkedButtonId == R.id.startSunday) DayOfWeek.SUNDAY else DayOfWeek.MONDAY,
                notifications = notifySwitch.isChecked,
                ongoingNotification = ongoingSwitch.isChecked,
                reminderHours = remind
            )
        }
        fun updatePreview() {
            val s = read()
            preview.text = if (s == null) activity.getString(R.string.settings_invalid_all)
            else activity.getString(R.string.settings_preview, workDaysLabel(s), formatDuration(s.weeklyTargetMillis / s.workDaysPerWeek))
        }
        hours.doAfterTextChanged { updatePreview() }
        reminderHours.doAfterTextChanged { updatePreview() }
        reminderSwitch.setOnCheckedChangeListener { _, on ->
            reminderLayout.visibility = if (on) View.VISIBLE else View.GONE
            updatePreview()
        }
        days.addOnButtonCheckedListener { _, _, isChecked -> if (isChecked) updatePreview() }
        start.addOnButtonCheckedListener { _, _, isChecked -> if (isChecked) updatePreview() }
        updatePreview()

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.settings_title)
            .setView(view)
            .setPositiveButton(R.string.save) { _, _ ->
                val s = read()
                if (s == null) {
                    snack(activity.getString(R.string.settings_invalid_all), null, null)
                } else {
                    settingsStore.save(s)
                    askNotificationPermissionIfNeeded(force = true)
                    onChanged()
                    val lang = when (languageGroup.checkedButtonId) {
                        R.id.langEnglish -> AppLanguage.ENGLISH
                        R.id.langHebrew -> AppLanguage.HEBREW
                        else -> AppLanguage.SYSTEM
                    }
                    if (lang != settingsStore.language) setLanguage(lang)
                    else snack(activity.getString(R.string.settings_saved), null, null)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { refreshBattery = null }
            .create()

        view.findViewById<View>(R.id.autoButton).setOnClickListener {
            openLocationDialog { autoStatus.text = autoSummary() }
        }
        view.findViewById<View>(R.id.backupButton).setOnClickListener {
            dialog.dismiss()
            backupPicker.launch(DataBackup.fileName())
        }
        view.findViewById<View>(R.id.restoreButton).setOnClickListener {
            dialog.dismiss()
            restorePicker.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            view.findViewById<View>(R.id.tileButton).apply {
                visibility = View.VISIBLE
                setOnClickListener {
                    CheckInTileService.requestAdd(activity) { added ->
                        if (added) snack(activity.getString(R.string.tile_added), null, null)
                    }
                }
            }
        }
        dialog.show()
    }

    private fun shortDay(d: DayOfWeek) = dayLabel(d, locale)
    fun workDaysLabel(s: GoalSettings) = "${shortDay(s.workDays.first())}–${shortDay(s.workDays.last())}"

    /** "" = phone language. Android 13+ remembers it in the system; older versions in AppCompat + our settings. */
    private fun setLanguage(tag: String) {
        settingsStore.language = tag
        AppCompatDelegate.setApplicationLocales(
            if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag)
        )
        // widgets and notifications follow on their next update
        AppSync.onDataChanged(activity.applicationContext)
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

    private fun readBackup(uri: Uri) {
        val contents = try {
            DataBackup.read(activity, uri)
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

    // ---------------- auto check-in by location ----------------

    private var refreshLocationDialog: (() -> Unit)? = null

    fun autoSummary(): String = activity.getString(
        when {
            !AutoCheckIn.isEnabled(activity) -> R.string.auto_state_off
            AutoCheckIn.place(activity) == null -> R.string.auto_state_no_place
            !AutoCheckIn.hasForegroundPermission(activity) -> R.string.auto_state_need_permission
            !AutoCheckIn.hasBackgroundPermission(activity) -> R.string.auto_state_need_always
            else -> R.string.auto_state_on
        }
    )

    @SuppressLint("InflateParams")
    private fun openLocationDialog(onClosed: () -> Unit) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_location, null)
        val switch = view.findViewById<MaterialSwitch>(R.id.autoSwitch)
        val state = view.findViewById<TextView>(R.id.autoState)
        val setPlace = view.findViewById<View>(R.id.setPlaceButton)
        val radius = view.findViewById<MaterialButtonToggleGroup>(R.id.radiusGroup)

        fun refresh() {
            val on = AutoCheckIn.isEnabled(activity)
            if (switch.isChecked != on) switch.isChecked = on
            state.text = autoSummary()
            setPlace.isEnabled = on
            radius.isEnabled = on && AutoCheckIn.place(activity) != null
            val r = AutoCheckIn.place(activity)?.radius ?: 200
            radius.check(when (r) { 100 -> R.id.radius100; 400 -> R.id.radius400; else -> R.id.radius200 })
        }
        refresh()
        switch.setOnCheckedChangeListener { _, on ->
            if (on == AutoCheckIn.isEnabled(activity)) return@setOnCheckedChangeListener
            if (!on) {
                AutoCheckIn.setEnabled(activity, false)
                AutoCheckIn.register(activity)            // removes the area
                refresh()
            } else if (!AutoCheckIn.isAvailable(activity)) {
                switch.isChecked = false
                snack(activity.getString(R.string.auto_no_play_services), null, null)
            } else {
                switch.isChecked = false                    // only on after the user agrees
                showDisclosure {
                    AutoCheckIn.setEnabled(activity, true)
                    refresh()
                    continueLocationSetup()
                }
            }
        }
        setPlace.setOnClickListener { saveCurrentPlace(force = true) }
        radius.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val r = when (id) { R.id.radius100 -> 100; R.id.radius400 -> 400; else -> 200 }
            if (AutoCheckIn.place(activity)?.radius != r) {
                AutoCheckIn.setRadius(activity, r)
                AutoCheckIn.register(activity)
            }
        }
        refreshLocationDialog = { refresh() }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.auto_title)
            .setView(view)
            .setPositiveButton(R.string.close, null)
            .setOnDismissListener {
                refreshLocationDialog = null
                onClosed()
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

    /** Step by step: precise location → workplace → "Allow all the time" → start watching. */
    private fun continueLocationSetup() {
        if (!AutoCheckIn.isEnabled(activity)) return
        when {
            !AutoCheckIn.hasForegroundPermission(activity) -> foregroundLocation.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
            AutoCheckIn.place(activity) == null -> saveCurrentPlace(force = false)
            !AutoCheckIn.hasBackgroundPermission(activity) -> askBackground()
            else -> {
                AutoCheckIn.register(activity)
                refreshLocationDialog?.invoke()
            }
        }
    }

    private fun saveCurrentPlace(force: Boolean) {
        if (!AutoCheckIn.hasForegroundPermission(activity)) return continueLocationSetup()
        val waiting = MaterialAlertDialogBuilder(activity)
            .setMessage(R.string.auto_finding)
            .setCancelable(false)
            .show()
        AutoCheckIn.currentLocation(activity) { loc ->
            if (activity.isFinishing) return@currentLocation
            waiting.dismiss()
            if (loc == null) {
                snack(activity.getString(R.string.auto_no_location), null, null)
            } else {
                val r = AutoCheckIn.place(activity)?.radius ?: 200
                AutoCheckIn.savePlace(activity, AutoCheckIn.Place(loc.latitude, loc.longitude, r))
                snack(activity.getString(R.string.auto_place_saved), null, null)
            }
            refreshLocationDialog?.invoke()
            if (loc != null && !force) continueLocationSetup()
            else if (loc != null) AutoCheckIn.register(activity)
        }
    }

    private fun askBackground() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return continueLocationSetup()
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
        val d: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setMessage(R.string.auto_open_settings)
            .setPositiveButton(R.string.auto_open_settings_btn) { _, _ ->
                activity.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        d.show()
    }
}
