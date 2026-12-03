package io.github.on404.worklog

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** The Entries page list: one card per day (newest first), its sessions in time order. */
class EntriesList(private val activity: AppCompatActivity, private val onTap: (WorkSession) -> Unit) {
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
    private val locale get() = activity.appLocale()

    fun render(container: LinearLayout, empty: View, list: List<WorkSession>, profile: Profile) {
        container.removeAllViews()
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        val inflater = LayoutInflater.from(activity)
        list.groupBy { it.time.toLocalDate() }
            .toSortedMap(compareByDescending<LocalDate> { it })
            .forEach { (date, daySessions) ->
                val dayView = inflater.inflate(R.layout.item_day, container, false)
                val ordered = daySessions.sortedBy { it.time }
                bindDayHeader(dayView, date, ordered)
                val box = dayView.findViewById<LinearLayout>(R.id.sessionsContainer)
                ordered.forEach { s -> box.addView(sessionRow(inflater, box, s, profile)) }
                container.addView(dayView)
            }
    }

    private fun bindDayHeader(view: View, date: LocalDate, day: List<WorkSession>) {
        view.findViewById<TextView>(R.id.dayNum).text = activity.getString(R.string.number, date.dayOfMonth)
        view.findViewById<TextView>(R.id.dayName).text = dayLabel(date.dayOfWeek, locale)
        view.findViewById<TextView>(R.id.dayTitle).text =
            date.format(DateTimeFormatter.ofPattern("EEEE", locale)).replaceFirstChar { it.titlecase(locale) }
        val counted = day.filter { it.isComplete || it.isActive() }
        view.findViewById<TextView>(R.id.dayTotal).text = formatDuration(counted.sumOf { it.duration() })
        val parts = mutableListOf(activity.resources.getQuantityString(R.plurals.day_sessions, day.size, day.size))
        val breakMillis = breakTime(day)
        if (breakMillis >= 60_000) parts += activity.getString(R.string.day_break, formatDuration(breakMillis))
        view.findViewById<TextView>(R.id.daySub).text = parts.joinToString(activity.getString(R.string.day_sub_separator))
    }

    /** Time between one check-out and the next check-in on the same day. */
    private fun breakTime(day: List<WorkSession>): Long =
        day.zipWithNext().sumOf { (a, b) ->
            val out = a.checkOut
            val next = b.checkIn
            if (out != null && next != null && next > out) next - out else 0L
        }

    private fun sessionRow(inflater: LayoutInflater, parent: LinearLayout, s: WorkSession, profile: Profile): View {
        val row = inflater.inflate(R.layout.item_session, parent, false)
        val times = row.findViewById<TextView>(R.id.timesText)
        val sub = row.findViewById<TextView>(R.id.subText)
        val dur = row.findViewById<TextView>(R.id.durationText)
        val c = { id: Int -> ContextCompat.getColor(activity, id) }
        row.findViewById<View>(R.id.sessionDot).background.mutate().setTint(
            when {
                s.isComplete -> Look.accent(activity)
                s.isActive() -> c(R.color.check_in)
                else -> c(R.color.warning)
            }
        )
        val missing = activity.getString(R.string.time_missing)
        val inLabel = s.checkIn?.toLocalDateTime()?.format(timeFmt) ?: missing
        val outLdt = s.checkOut?.toLocalDateTime()
        var outLabel = outLdt?.format(timeFmt) ?: missing
        if (s.checkIn != null && outLdt != null && outLdt.toLocalDate() != s.checkIn.toLocalDate()) {
            outLabel = activity.getString(R.string.session_next_day, outLabel)
        }
        // Under the times: state, job and note, as one quiet line
        val extras = mutableListOf<String>()
        var extrasColor = c(R.color.text_secondary)
        fun note(@StringRes text: Int, color: Int) {
            extras += activity.getString(text)
            extrasColor = color
        }
        when {
            s.isComplete -> {
                times.text = activity.getString(R.string.session_range, inLabel, outLabel)
                dur.text = formatDuration(s.duration())
            }
            s.isActive() -> {
                times.text = activity.getString(R.string.session_range, inLabel, activity.getString(R.string.session_now))
                note(R.string.in_progress, c(R.color.check_in))
                dur.text = formatDuration(s.duration())
                dur.setTextColor(c(R.color.check_in))
            }
            s.hasOnlyCheckIn -> {
                times.text = activity.getString(R.string.session_range, inLabel, missing)
                note(R.string.only_check_in, c(R.color.warning))
                dur.setText(R.string.no_value)
            }
            else -> {
                times.text = activity.getString(R.string.session_range, missing, outLabel)
                note(R.string.only_check_out, c(R.color.warning))
                dur.setText(R.string.no_value)
            }
        }
        if (profile.hasJobs) extras += profile.jobName(s.job, activity.getString(R.string.job_main))
        s.note?.let { extras += it }
        if (extras.isNotEmpty()) {
            sub.text = extras.joinToString(activity.getString(R.string.day_sub_separator))
            sub.setTextColor(extrasColor)
            sub.visibility = View.VISIBLE
        }
        row.setOnClickListener { onTap(s) }
        return row
    }
}
