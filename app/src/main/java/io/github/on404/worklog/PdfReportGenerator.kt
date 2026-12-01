package io.github.on404.worklog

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

/**
 * Draws the monthly report on A4 pages:
 * one line per entry (date, check in, check out, hours) and a summary
 * with the number of work days and the total hours at the end.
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

    // Column x positions
    private const val COL_DATE = MARGIN + 12
    private const val COL_IN = 270f
    private const val COL_OUT = 370f
    private const val COL_HOURS_RIGHT = PAGE_W - MARGIN - 12

    fun write(month: YearMonth, sessions: List<WorkSession>, out: OutputStream) {
        val doc = PdfDocument()
        Writer(doc, month).run {
            render(sessions.sortedBy { it.time })
        }
        doc.writeTo(out)
        doc.close()
    }

    private class Writer(val doc: PdfDocument, val month: YearMonth) {
        private val locale = Locale.getDefault()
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

        fun render(sessions: List<WorkSession>) {
            newPage(first = true)
            tableHeader()

            if (sessions.isEmpty()) {
                y += 20f
                c.drawText("No entries for this month.", COL_DATE, y, text.muted())
            }

            // Group by day: one line per check-in/out session, the date on the first line,
            // and a "Day total" line when the day has more than one session.
            sessions.groupBy { it.time.toLocalDate() }.values.forEachIndexed { dayIndex, day ->
                day.forEachIndexed { i, s -> row(dayIndex, s, showDate = i == 0) }
                if (day.size > 1) dayTotalRow(dayIndex, day)
            }

            summary(sessions.summarize())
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
                c.drawText("Work Hours Report", MARGIN, 50f, bold.sized(24f, Color.WHITE))
                c.drawText(month.atDay(1).format(monthFmt).replaceFirstChar { it.titlecase(locale) },
                    MARGIN, 76f, text.sized(15f, Color.WHITE))
                val generated = "Generated " + LocalDateTime.now()
                    .format(DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", locale))
                val gp = text.sized(9f, Color.WHITE).apply { textAlign = Paint.Align.RIGHT }
                c.drawText(generated, PAGE_W - MARGIN, 76f, gp)
                y = 124f
            } else {
                y = MARGIN + 10f
            }
        }

        private fun finishPage() {
            val p = page ?: return
            val footer = text.sized(9f, MUTED).apply { textAlign = Paint.Align.CENTER }
            c.drawText("Page $pageNo", PAGE_W / 2f, PAGE_H - 24f, footer)
            doc.finishPage(p)
            page = null
        }

        private fun tableHeader() {
            fill.color = HEAD_BG
            c.drawRoundRect(RectF(MARGIN, y, PAGE_W - MARGIN, y + 28f), 6f, 6f, fill)
            val h = bold.sized(11f, PRIMARY)
            val base = y + 18f
            c.drawText("Date", COL_DATE, base, h)
            c.drawText("Check in", COL_IN, base, h)
            c.drawText("Check out", COL_OUT, base, h)
            c.drawText("Hours", COL_HOURS_RIGHT, base, h.right())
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
                c.drawRect(MARGIN, y, PAGE_W - MARGIN, y + ROW_H, fill)
            }
            return brokePage
        }

        private fun dayTotalRow(dayIndex: Int, day: List<WorkSession>) {
            startRow(dayIndex)
            val base = y + 15f
            val total = day.filter { it.isComplete }.sumOf { it.duration() }
            val label = text.sized(10f, MUTED)
            c.drawText("Day total · ${day.size} sessions", COL_IN, base, label)
            c.drawText(formatDuration(total), COL_HOURS_RIGHT, base, bold.sized(11f, PRIMARY).right())
            y += ROW_H
        }

        private fun row(dayIndex: Int, s: WorkSession, showDate: Boolean) {
            val pageBroke = startRow(dayIndex)
            val base = y + 15f
            if (showDate || pageBroke) c.drawText(s.time.toLocalDateTime().format(dateFmt), COL_DATE, base, text)

            val inTime = s.checkIn?.toLocalDateTime()
            val outTime = s.checkOut?.toLocalDateTime()

            if (inTime != null) c.drawText(inTime.format(timeFmt), COL_IN, base, text)
            else c.drawText("— missing", COL_IN, base, text.muted())

            when {
                outTime != null -> {
                    var outLabel = outTime.format(timeFmt)
                    if (inTime != null && outTime.toLocalDate() != inTime.toLocalDate()) outLabel += " (+1)"
                    c.drawText(outLabel, COL_OUT, base, text)
                }
                s.isActive() -> c.drawText("In progress", COL_OUT, base, text.muted())
                else -> c.drawText("— missing", COL_OUT, base, text.muted())
            }

            if (s.isComplete) c.drawText(formatDuration(s.duration()), COL_HOURS_RIGHT, base, bold.right())
            else c.drawText("—", COL_HOURS_RIGHT, base, text.muted().right())
            y += ROW_H
        }

        private fun summary(sum: MonthSummary) {
            val boxH = if (sum.incomplete > 0) 120f else 96f
            if (y + 20f + boxH > BOTTOM_LIMIT) {
                finishPage()
                newPage(first = false)
            }
            y += 20f
            val box = RectF(MARGIN, y, PAGE_W - MARGIN, y + boxH)
            fill.color = HEAD_BG
            c.drawRoundRect(box, 10f, 10f, fill)
            fill.color = PRIMARY
            c.drawRoundRect(RectF(MARGIN, y, MARGIN + 6f, y + boxH), 3f, 3f, fill)

            val label = text.sized(12f, TEXT)
            val value = bold.sized(13f, PRIMARY).right()
            val left = MARGIN + 22f
            val right = PAGE_W - MARGIN - 18f

            c.drawText("Summary", left, y + 24f, bold.sized(14f, TEXT))
            c.drawText("Number of work days", left, y + 50f, label)
            c.drawText(sum.workDays.toString(), right, y + 50f, value)
            c.drawText("Total hours worked", left, y + 76f, label)
            c.drawText(
                "${formatDuration(sum.totalMillis)}  (${formatDecimalHours(sum.totalMillis)} h)",
                right, y + 76f, value
            )
            if (sum.incomplete > 0) {
                c.drawText(
                    "${sum.incomplete} incomplete entr${if (sum.incomplete == 1) "y" else "ies"} " +
                        "(missing check-in or check-out) not counted",
                    left, y + 102f, text.sized(10f, MUTED)
                )
            }
            y += boxH
        }

        // Small helpers to derive paints
        private fun Paint.sized(size: Float, col: Int) = Paint(this).apply { textSize = size; color = col }
        private fun Paint.muted() = Paint(this).apply { color = MUTED }
        private fun Paint.right() = Paint(this).apply { textAlign = Paint.Align.RIGHT }
    }
}
