package io.github.on404.worklog

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.graphics.toColorInt
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The words on the report, in the app's language. Only days and hours: no goals. */
data class ReportText(
    val locale: Locale = Locale.ENGLISH,
    val rtl: Boolean = false,
    val title: String = "Work Hours Report",
    val generated: String = "Generated %s",
    val date: String = "Date",
    val checkIn: String = "Check in",
    val checkOut: String = "Check out",
    val hours: String = "Hours",
    val noEntries: String = "No entries for this month.",
    val dayTotal: String = "Day total · %d sessions",
    val missing: String = "— missing",
    val inProgress: String = "In progress",
    val summary: String = "Summary",
    val workDays: String = "Number of work days",
    val totalHours: String = "Total hours worked",
    val hoursUnit: String = "h",
    val incomplete: (Int) -> String = { n -> "$n incomplete entr${if (n == 1) "y" else "ies"} (missing check-in or check-out) not counted" },
    val page: String = "Page %d",
    /** Optional header lines: "Name: …", "Employer: …", "Job: …" (empty = not shown). */
    val header: List<String> = emptyList(),
    /** Optional "Week total" lines (hours only). */
    val weekTotal: String? = null,
    val signature: String? = null
) {
    companion object {
        fun from(context: Context, job: String? = null): ReportText {
            val c = context.localized()
            val r = c.resources
            val p = SettingsStore(c).profile
            val header = listOfNotNull(
                p.name.takeIf { it.isNotBlank() }?.let { c.getString(R.string.report_name, it) },
                p.employer.takeIf { it.isNotBlank() }?.let { c.getString(R.string.report_employer, it) },
                job?.let { c.getString(R.string.report_job, it) }
            )
            return ReportText(
                header = header,
                weekTotal = if (p.weeklyTotals) c.getString(R.string.report_week_total) else null,
                signature = if (p.name.isNotBlank() || p.employer.isNotBlank()) c.getString(R.string.report_signature) else null,
                locale = c.appLocale(),
                rtl = c.isRtl(),
                title = c.getString(R.string.report_title),
                generated = c.getString(R.string.report_generated),
                date = c.getString(R.string.report_col_date),
                checkIn = c.getString(R.string.report_col_in),
                checkOut = c.getString(R.string.report_col_out),
                hours = c.getString(R.string.report_col_hours),
                noEntries = c.getString(R.string.report_no_entries),
                dayTotal = c.getString(R.string.report_day_total),
                missing = c.getString(R.string.report_missing),
                inProgress = c.getString(R.string.in_progress),
                summary = c.getString(R.string.report_summary),
                workDays = c.getString(R.string.report_work_days),
                totalHours = c.getString(R.string.report_total_hours),
                hoursUnit = c.getString(R.string.report_hours_unit),
                incomplete = { n -> r.getQuantityString(R.plurals.report_incomplete, n, n) },
                page = c.getString(R.string.report_page)
            )
        }
    }
}

/**
 * Draws the monthly report on A4 pages:
 * one line per entry (date, check in, check out, hours) and a summary
 * with the number of work days and the total hours at the end.
 * Right-to-left languages get a mirrored page.
 */
object PdfReportGenerator {

    private const val PAGE_W = 595 // A4 in PostScript points
    private const val PAGE_H = 842
    private const val MARGIN = 40f
    private const val ROW_H = 22f
    private const val BOTTOM_LIMIT = PAGE_H - 50f

    private val PRIMARY = "#4F46E5".toColorInt()
    private val TEXT = "#1F2937".toColorInt()
    private val MUTED = "#6B7280".toColorInt()
    private val STRIPE = "#F4F6FB".toColorInt()
    private val HEAD_BG = "#EEF2FF".toColorInt()

    // Column x positions (left-to-right page; mirrored for right-to-left)
    private const val COL_DATE = MARGIN + 12
    private const val COL_IN = 270f
    private const val COL_OUT = 370f
    private const val COL_HOURS_END = PAGE_W - MARGIN - 12

    fun write(month: YearMonth, sessions: List<WorkSession>, out: OutputStream, text: ReportText = ReportText()) {
        val doc = PdfDocument()
        Writer(doc, month, text).run {
            render(sessions.sortedBy { it.time })
        }
        doc.writeTo(out)
        doc.close()
    }

    fun write(context: Context, month: YearMonth, sessions: List<WorkSession>, out: OutputStream, job: String? = null) =
        write(month, sessions, out, ReportText.from(context, job))

    private class Writer(val doc: PdfDocument, val month: YearMonth, val t: ReportText) {
        private val locale = t.locale
        private val dateFmt = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy", locale)
        private val timeFmt = DateTimeFormatter.ofPattern("HH:mm", locale)
        private val monthFmt = DateTimeFormatter.ofPattern("LLLL yyyy", locale)

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = TEXT }
        private val bold = Paint(text).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }

        private var pageNo = 0
        private var page: PdfDocument.Page? = null
        private lateinit var c: Canvas
        private var y = 0f

        // ---- drawing that follows the reading direction ----
        private fun x(v: Float) = if (t.rtl) PAGE_W - v else v

        /** Text that starts at [at] (left edge in English, right edge in Hebrew). */
        private fun start(s: String, at: Float, base: Float, p: Paint) =
            c.drawText(s, x(at), base, Paint(p).apply { textAlign = if (t.rtl) Paint.Align.RIGHT else Paint.Align.LEFT })

        /** Text that ends at [at] (numbers in the last column). */
        private fun end(s: String, at: Float, base: Float, p: Paint) =
            c.drawText(s, x(at), base, Paint(p).apply { textAlign = if (t.rtl) Paint.Align.LEFT else Paint.Align.RIGHT })

        private fun rect(l: Float, top: Float, r: Float, bottom: Float) =
            if (t.rtl) RectF(PAGE_W - r, top, PAGE_W - l, bottom) else RectF(l, top, r, bottom)

        fun render(sessions: List<WorkSession>) {
            newPage(first = true)
            tableHeader()

            if (sessions.isEmpty()) {
                y += 20f
                start(t.noEntries, COL_DATE, y, text.muted())
            }

            // Group by day: one line per check-in/out session, the date on the first line,
            // and a "Day total" line when the day has more than one session.
            val days = sessions.groupBy { it.time.toLocalDate() }
            val weekOf = { d: java.time.LocalDate -> d.with(java.time.temporal.WeekFields.of(locale).dayOfWeek(), 1) }
            days.values.forEachIndexed { dayIndex, day ->
                day.forEachIndexed { i, s -> row(dayIndex, s, showDate = i == 0) }
                if (day.size > 1) dayTotalRow(dayIndex, day)
                // optional: hours of each calendar week, after its last day in the report
                val date = day.first().time.toLocalDate()
                val next = days.keys.elementAtOrNull(dayIndex + 1)
                if (t.weekTotal != null && (next == null || weekOf(next) != weekOf(date))) {
                    weekTotalRow(sessions.filter { weekOf(it.time.toLocalDate()) == weekOf(date) })
                }
            }

            summary(sessions.summarize())
            signature()
            finishPage()
        }

        private fun newPage(first: Boolean) {
            pageNo++
            val p = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
            page = p
            c = p.canvas
            if (first) {
                fill.color = PRIMARY
                c.drawRect(0f, 0f, PAGE_W.toFloat(), 96f, fill)
                start(t.title, MARGIN, 50f, bold.sized(24f, Color.WHITE))
                start(month.atDay(1).format(monthFmt).replaceFirstChar { it.titlecase(locale) },
                    MARGIN, 76f, text.sized(15f, Color.WHITE))
                val generated = String.format(
                    locale, t.generated,
                    LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", locale))
                )
                end(generated, PAGE_W - MARGIN, 76f, text.sized(9f, Color.WHITE))
                y = 124f
                for (line in t.header) {
                    start(line, MARGIN, y, bold.sized(11f, TEXT))
                    y += 16f
                }
                if (t.header.isNotEmpty()) y += 6f
            } else {
                y = MARGIN + 10f
            }
        }

        private fun finishPage() {
            val p = page ?: return
            val footer = text.sized(9f, MUTED).apply { textAlign = Paint.Align.CENTER }
            c.drawText(String.format(locale, t.page, pageNo), PAGE_W / 2f, PAGE_H - 24f, footer)
            doc.finishPage(p)
            page = null
        }

        private fun tableHeader() {
            fill.color = HEAD_BG
            c.drawRoundRect(rect(MARGIN, y, PAGE_W - MARGIN, y + 28f), 6f, 6f, fill)
            val h = bold.sized(11f, PRIMARY)
            val base = y + 18f
            start(t.date, COL_DATE, base, h)
            start(t.checkIn, COL_IN, base, h)
            start(t.checkOut, COL_OUT, base, h)
            end(t.hours, COL_HOURS_END, base, h)
            y += 32f
        }

        /** Starts a new page if needed, and shades every other day. */
        private fun startRow(dayIndex: Int): Boolean {
            var brokePage = false
            if (y + ROW_H > BOTTOM_LIMIT) {
                finishPage()
                newPage(first = false)
                tableHeader()
                brokePage = true
            }
            if (dayIndex % 2 == 1) {
                fill.color = STRIPE
                c.drawRect(rect(MARGIN, y, PAGE_W - MARGIN, y + ROW_H), fill)
            }
            return brokePage
        }

        private fun dayTotalRow(dayIndex: Int, day: List<WorkSession>) {
            startRow(dayIndex)
            val base = y + 15f
            val total = day.filter { it.isComplete }.sumOf { it.duration() }
            start(String.format(locale, t.dayTotal, day.size), COL_IN, base, text.sized(10f, MUTED))
            end(formatDuration(total), COL_HOURS_END, base, bold.sized(11f, PRIMARY))
            y += ROW_H
        }

        private fun weekTotalRow(week: List<WorkSession>) {
            if (y + ROW_H > BOTTOM_LIMIT) {
                finishPage()
                newPage(first = false)
                tableHeader()
            }
            fill.color = HEAD_BG
            c.drawRect(rect(MARGIN, y, PAGE_W - MARGIN, y + ROW_H), fill)
            val base = y + 15f
            start(t.weekTotal ?: "", COL_IN, base, bold.sized(10f, PRIMARY))
            end(formatDuration(week.filter { it.isComplete }.sumOf { it.duration() }), COL_HOURS_END, base, bold.sized(11f, PRIMARY))
            y += ROW_H
        }

        /** A line to sign, when the report carries a name or employer. */
        private fun signature() {
            val sig = t.signature ?: return
            if (y + 60f > BOTTOM_LIMIT) {
                finishPage()
                newPage(first = false)
            }
            y += 44f
            val p = Paint(text).apply { color = MUTED; strokeWidth = 0.8f }
            start(sig, MARGIN, y, text.sized(11f, TEXT))
            val from = MARGIN + 90f
            c.drawLine(x(from), y + 2f, x(from + 200f), y + 2f, p)
        }

        private fun row(dayIndex: Int, s: WorkSession, showDate: Boolean) {
            val pageBroke = startRow(dayIndex)
            val base = y + 15f
            if (showDate || pageBroke) start(s.time.toLocalDateTime().format(dateFmt), COL_DATE, base, text)

            val inTime = s.checkIn?.toLocalDateTime()
            val outTime = s.checkOut?.toLocalDateTime()

            if (inTime != null) start(inTime.format(timeFmt), COL_IN, base, text)
            else start(t.missing, COL_IN, base, text.muted())

            when {
                outTime != null -> {
                    var outLabel = outTime.format(timeFmt)
                    if (inTime != null && outTime.toLocalDate() != inTime.toLocalDate()) outLabel += " (+1)"
                    start(outLabel, COL_OUT, base, text)
                }
                s.isActive() -> start(t.inProgress, COL_OUT, base, text.muted())
                else -> start(t.missing, COL_OUT, base, text.muted())
            }

            if (s.isComplete) end(formatDuration(s.duration()), COL_HOURS_END, base, bold)
            else end("—", COL_HOURS_END, base, text.muted())
            y += ROW_H
        }

        private fun summary(sum: MonthSummary) {
            val boxH = if (sum.incomplete > 0) 120f else 96f
            if (y + 20f + boxH > BOTTOM_LIMIT) {
                finishPage()
                newPage(first = false)
            }
            y += 20f
            fill.color = HEAD_BG
            c.drawRoundRect(rect(MARGIN, y, PAGE_W - MARGIN, y + boxH), 10f, 10f, fill)
            fill.color = PRIMARY
            c.drawRoundRect(rect(MARGIN, y, MARGIN + 6f, y + boxH), 3f, 3f, fill)

            val label = text.sized(12f, TEXT)
            val value = bold.sized(13f, PRIMARY)
            val left = MARGIN + 22f
            val right = PAGE_W - MARGIN - 18f

            start(t.summary, left, y + 24f, bold.sized(14f, TEXT))
            start(t.workDays, left, y + 50f, label)
            end(sum.workDays.toString(), right, y + 50f, value)
            start(t.totalHours, left, y + 76f, label)
            end(
                "${formatDuration(sum.totalMillis)}  (${formatDecimalHours(sum.totalMillis)} ${t.hoursUnit})",
                right, y + 76f, value
            )
            if (sum.incomplete > 0) start(t.incomplete(sum.incomplete), left, y + 102f, text.sized(10f, MUTED))
            y += boxH
        }

        // Small helpers to derive paints
        private fun Paint.sized(size: Float, col: Int) = Paint(this).apply { textSize = size; color = col }
        private fun Paint.muted() = Paint(this).apply { color = MUTED }
    }
}
