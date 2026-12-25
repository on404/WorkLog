package io.github.on404.worklog

import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * One friendly sheet to add or change an entry: day, check-in, check-out, job and a note.
 * Warns about entries that overlap; deleting can be undone.
 * [onDone] gets the message to show and, after a delete, how to undo it.
 */
class EntryEditor(
    private val activity: AppCompatActivity,
    private val onDone: (message: String, undo: (() -> Unit)?) -> Unit
) {
    private val store get() = WorkStore(activity)
    private val time = DateTimeFormatter.ofPattern("HH:mm")
    private val locale get() = activity.appLocale()

    fun add(day: LocalDate, job: Int = SettingsStore(activity).profile.currentJob) =
        open(null, day, null, null, "", job)

    fun edit(s: WorkSession) = open(
        s, s.time.toLocalDate(), s.checkIn?.toLocalDateTime()?.toLocalTime(),
        s.checkOut?.toLocalDateTime()?.toLocalTime(), s.note.orEmpty(), s.job
    )

    @SuppressLint("InflateParams")
    private fun open(old: WorkSession?, day0: LocalDate, in0: LocalTime?, out0: LocalTime?, note0: String, job0: Int) {
        val v = activity.layoutInflater.inflate(R.layout.sheet_entry, null)
        val sheet = BottomSheetDialog(activity)
        sheet.setContentView(v)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        // the keyboard opens only when the note is tapped (it would hide the Save button)
        sheet.window?.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )

        var day = day0
        var inT = in0
        var outT = out0
        var job = job0
        val dateBtn = v.findViewById<MaterialButton>(R.id.sheetDate)
        val inBtn = v.findViewById<MaterialButton>(R.id.sheetIn)
        val outBtn = v.findViewById<MaterialButton>(R.id.sheetOut)
        val duration = v.findViewById<TextView>(R.id.sheetDuration)
        val note = v.findViewById<TextInputEditText>(R.id.sheetNote)
        v.findViewById<TextView>(R.id.sheetTitle).setText(if (old == null) R.string.entry_add_title else R.string.entry_edit_title)
        note.setText(note0)
        val running = old != null && old.isActive()

        fun render() {
            dateBtn.text = day.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", locale)).replaceFirstChar { it.titlecase(locale) }
            inBtn.text = inT?.format(time) ?: activity.getString(R.string.time_missing)
            outBtn.text = when {
                outT != null -> {
                    val next = inT != null && !outT!!.isAfter(inT)
                    if (next) activity.getString(R.string.session_next_day, outT!!.format(time)) else outT!!.format(time)
                }
                running -> activity.getString(R.string.session_now)
                else -> activity.getString(R.string.time_missing)
            }
            val a = inT
            val b = outT
            duration.text = if (a != null && b != null) {
                val start = day.atTime(a).toEpochMillis()
                activity.getString(R.string.entry_duration, formatDuration(checkOutAfter(day, a, b) - start))
            } else activity.getString(R.string.entry_one_time)
        }
        render()

        dateBtn.setOnClickListener {
            DatePickerDialog(activity, { _, y, m, d -> day = LocalDate.of(y, m + 1, d); render() },
                day.year, day.monthValue - 1, day.dayOfMonth).apply {
                datePicker.maxDate = System.currentTimeMillis()
                show()
            }
        }
        inBtn.setOnClickListener { pick(R.string.pick_check_in, inT ?: LocalTime.of(9, 0)) { inT = it; render() } }
        outBtn.setOnClickListener { pick(R.string.pick_check_out, outT ?: LocalTime.now().withSecond(0).withNano(0)) { outT = it; render() } }
        // long-press a time to clear it (keeps only the other one)
        inBtn.setOnLongClickListener { inT = null; render(); true }
        outBtn.setOnLongClickListener { outT = null; render(); true }

        val profile = SettingsStore(activity).profile
        val chips = v.findViewById<ChipGroup>(R.id.sheetJobs)
        if (profile.hasJobs) {
            chips.visibility = View.VISIBLE
            val all = listOf(0 to activity.getString(R.string.job_main)) + profile.jobs.map { it.id to it.name }
            all.forEach { (id, name) ->
                chips.addView(Chip(activity).apply {
                    this.id = View.generateViewId()
                    tag = id
                    text = name
                    isCheckable = true
                    isChecked = id == job
                    setOnClickListener { job = id }
                })
            }
        }

        v.findViewById<View>(R.id.sheetCancel).setOnClickListener { sheet.dismiss() }
        v.findViewById<MaterialButton>(R.id.sheetDelete).apply {
            visibility = if (old != null) View.VISIBLE else View.GONE
            setOnClickListener {
                val s = old ?: return@setOnClickListener
                store.delete(s.id)
                sheet.dismiss()
                onDone(activity.getString(R.string.entry_deleted)) { store.putBack(s) }
            }
        }
        v.findViewById<View>(R.id.sheetSave).setOnClickListener {
            val a = inT
            val b = outT
            if (a == null && b == null && !running) return@setOnClickListener snackIn(v, R.string.entry_need_time)
            val now = System.currentTimeMillis()
            val checkIn = a?.let { day.atTime(it).toEpochMillis() }
            val checkOut = when {
                b == null -> null
                a != null -> checkOutAfter(day, a, b)
                else -> day.atTime(b).toEpochMillis()
            }
            if (checkIn != null && checkIn > now) return@setOnClickListener snackIn(v, R.string.err_in_future)
            if (checkOut != null && checkOut > now) return@setOnClickListener snackIn(v, R.string.err_out_future)
            val text = note.text?.toString()?.trim()?.take(SessionCodec.MAX_NOTE)?.ifEmpty { null }
            val s = WorkSession(old?.id ?: 0, checkIn ?: if (running) old?.checkIn else null, checkOut, text, job)
            if (s.checkIn == null && s.checkOut == null) return@setOnClickListener snackIn(v, R.string.entry_need_time)
            val clash = store.all().overlapping(s)
            val save = {
                store.put(s)
                sheet.dismiss()
                onDone(activity.getString(R.string.entry_saved, day.format(DateTimeFormatter.ofPattern("d MMMM", locale))), null)
            }
            if (clash.isEmpty()) save()
            else {
                val o = clash.first()
                val range = activity.getString(
                    R.string.session_range,
                    o.checkIn?.toLocalDateTime()?.format(time) ?: "",
                    o.checkOut?.toLocalDateTime()?.format(time) ?: activity.getString(R.string.session_now)
                )
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.overlap_title)
                    .setMessage(activity.getString(R.string.overlap_msg, range))
                    .setPositiveButton(R.string.overlap_save) { _, _ -> save() }
                    .setNegativeButton(R.string.overlap_fix, null)
                    .show()
            }
        }
        sheet.show()
    }

    private fun snackIn(v: View, msg: Int) {
        com.google.android.material.snackbar.Snackbar.make(v, msg, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
    }

    private fun pick(title: Int, initial: LocalTime, onPicked: (LocalTime) -> Unit) {
        TimePickerDialog(activity, { _, h, m -> onPicked(LocalTime.of(h, m)) },
            initial.hour, initial.minute, DateFormat.is24HourFormat(activity)).apply {
            setTitle(title)
            show()
        }
    }

    companion object {
        /** Check-out on the same day, or the next day if it isn't after check-in (night shift). */
        fun checkOutAfter(day: LocalDate, checkIn: LocalTime, checkOut: LocalTime): Long {
            var end = day.atTime(checkOut)
            if (!end.isAfter(day.atTime(checkIn))) end = end.plusDays(1)
            return end.toEpochMillis()
        }
    }
}
