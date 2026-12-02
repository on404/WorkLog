package io.github.on404.worklog

import android.content.Context
import java.io.OutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The monthly report as a spreadsheet (Excel .xlsx or CSV): one row per entry with the date,
 * check-in, check-out and hours, then the number of work days and the total hours.
 * Like the PDF: no goals. Real dates, times and durations, so Excel can sum and sort them.
 */
object SheetExport {

    /** Column titles and summary labels, in the app's language. */
    data class Labels(
        val date: String = "Date",
        val checkIn: String = "Check in",
        val checkOut: String = "Check out",
        val hours: String = "Hours",
        val decimal: String = "Hours (decimal)",
        val workDays: String = "Number of work days",
        val totalHours: String = "Total hours worked",
        val rtl: Boolean = false,
        val note: String = "Note",
        /** "Name: …", "Employer: …", "Job: …" lines under the totals. */
        val about: List<String> = emptyList()
    ) {
        companion object {
            fun from(context: Context, job: String? = null): Labels {
                val c = context.localized()
                val p = SettingsStore(c).profile
                val about = listOfNotNull(
                    p.name.takeIf { it.isNotBlank() }?.let { c.getString(R.string.report_name, it) },
                    p.employer.takeIf { it.isNotBlank() }?.let { c.getString(R.string.report_employer, it) },
                    job?.let { c.getString(R.string.report_job, it) }
                )
                return Labels(
                    c.getString(R.string.report_col_date), c.getString(R.string.report_col_in),
                    c.getString(R.string.report_col_out), c.getString(R.string.report_col_hours),
                    c.getString(R.string.report_col_decimal), c.getString(R.string.report_work_days),
                    c.getString(R.string.report_total_hours), c.isRtl(),
                    note = c.getString(R.string.report_col_note), about = about
                )
            }
        }
    }

    private class Row(val date: LocalDate, val checkIn: LocalDateTime?, val checkOut: LocalDateTime?, val millis: Long?, val note: String?)

    private fun rows(sessions: List<WorkSession>) = sessions.sortedBy { it.time }.map { s ->
        Row(s.time.toLocalDate(), s.checkIn?.toLocalDateTime(), s.checkOut?.toLocalDateTime(), if (s.isComplete) s.duration() else null, s.note)
    }

    // ---------------- CSV ----------------

    fun writeCsv(context: Context, month: YearMonth, sessions: List<WorkSession>, out: OutputStream, job: String? = null) =
        writeCsv(sessions, out, Labels.from(context, job))

    fun writeCsv(sessions: List<WorkSession>, out: OutputStream, l: Labels = Labels()) {
        val time = DateTimeFormatter.ofPattern("HH:mm")
        val withNotes = sessions.any { !it.note.isNullOrBlank() }
        val sb = StringBuilder("\uFEFF")            // BOM: Excel opens UTF-8 (and Hebrew) correctly
        fun line(vararg cells: String) {
            sb.append(cells.joinToString(",") { csv(it) }).append("\r\n")
        }
        if (withNotes) line(l.date, l.checkIn, l.checkOut, l.hours, l.decimal, l.note)
        else line(l.date, l.checkIn, l.checkOut, l.hours, l.decimal)
        for (r in rows(sessions)) {
            val cells = mutableListOf(
                r.date.toString(),
                r.checkIn?.format(time) ?: "",
                r.checkOut?.let { o -> o.format(time) + if (r.checkIn != null && o.toLocalDate() != r.checkIn.toLocalDate()) " (+1)" else "" } ?: "",
                r.millis?.let { hm(it) } ?: "",
                r.millis?.let { formatDecimalHours(it) } ?: ""
            )
            if (withNotes) cells += r.note.orEmpty()
            line(*cells.toTypedArray())
        }
        val sum = sessions.summarize()
        line()
        line(l.workDays, sum.workDays.toString())
        line(l.totalHours, hm(sum.totalMillis), formatDecimalHours(sum.totalMillis))
        if (l.about.isNotEmpty()) {
            line()
            l.about.forEach { line(it) }
        }
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    /** A value safe for CSV, also against formula injection in spreadsheet apps. */
    private fun csv(v: String): String {
        var s = v
        if (s.isNotEmpty() && s[0] in "=+-@\t\r") s = "'$s"
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    private fun hm(millis: Long): String {
        val m = millis / 60_000
        return String.format(Locale.US, "%d:%02d", m / 60, m % 60)
    }

    // ---------------- Excel (.xlsx) ----------------

    fun writeXlsx(context: Context, month: YearMonth, sessions: List<WorkSession>, out: OutputStream, job: String? = null) =
        writeXlsx(month, sessions, out, Labels.from(context, job))

    fun writeXlsx(month: YearMonth, sessions: List<WorkSession>, out: OutputStream, l: Labels = Labels()) {
        val list = rows(sessions)
        val sum = sessions.summarize()
        val sheet = StringBuilder()
        sheet.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sheet.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
        sheet.append("""<sheetViews><sheetView workbookViewId="0"""")
        if (l.rtl) sheet.append(""" rightToLeft="1"""")
        sheet.append("""><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>""")
        sheet.append("""<cols><col min="1" max="1" width="14" customWidth="1"/><col min="2" max="4" width="12" customWidth="1"/><col min="5" max="5" width="16" customWidth="1"/><col min="6" max="6" width="40" customWidth="1"/></cols>""")
        val withNotes = list.any { !it.note.isNullOrBlank() }
        sheet.append("<sheetData>")
        var r = 1
        sheet.append(row(r++, str("A", 1, l.date, S_HEADER), str("B", 1, l.checkIn, S_HEADER), str("C", 1, l.checkOut, S_HEADER),
            str("D", 1, l.hours, S_HEADER), str("E", 1, l.decimal, S_HEADER),
            *(if (withNotes) arrayOf(str("F", 1, l.note, S_HEADER)) else emptyArray())))
        for (x in list) {
            val cells = mutableListOf(num("A", r, serial(x.date.atStartOfDay()), S_DATE))
            x.checkIn?.let { cells += num("B", r, serial(it), S_TIME) }
            x.checkOut?.let { cells += num("C", r, serial(it), S_TIME) }
            x.millis?.let {
                cells += num("D", r, it / 86_400_000.0, S_DURATION)
                cells += num("E", r, Math.round(it / 36_000.0) / 100.0, S_DECIMAL)
            }
            x.note?.takeIf { it.isNotBlank() }?.let { cells += str("F", r, it, 0) }
            sheet.append(row(r++, *cells.toTypedArray()))
        }
        val last = r - 1
        r++                                                 // empty line before the summary
        sheet.append(row(r, str("A", r, l.workDays, S_BOLD), num("D", r, sum.workDays.toDouble(), S_BOLD)))
        r++
        val total = sum.totalMillis
        val dCells = if (last >= 2) "D2:D$last" else "D2:D2"
        val eCells = if (last >= 2) "E2:E$last" else "E2:E2"
        sheet.append(row(r, str("A", r, l.totalHours, S_BOLD),
            formula("D", r, "SUM($dCells)", total / 86_400_000.0, S_BOLD_DURATION),
            formula("E", r, "SUM($eCells)", Math.round(total / 36_000.0) / 100.0, S_BOLD_DECIMAL)))
        if (l.about.isNotEmpty()) {
            r++
            l.about.forEach { line -> r++; sheet.append(row(r, str("A", r, line, S_BOLD))) }
        }
        sheet.append("</sheetData></worksheet>")

        val sheetName = esc(month.toString())
        ZipOutputStream(out).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""")
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            put("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="$sheetName" sheetId="1" r:id="rId1"/></sheets><calcPr calcId="0" fullCalcOnLoad="1"/></workbook>""")
            put("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""")
            put("xl/styles.xml", STYLES)
            put("xl/worksheets/sheet1.xml", sheet.toString())
        }
    }

    // style indexes in STYLES' cellXfs
    private const val S_DATE = 1
    private const val S_TIME = 2
    private const val S_DURATION = 3
    private const val S_DECIMAL = 4
    private const val S_HEADER = 5
    private const val S_BOLD = 6
    private const val S_BOLD_DURATION = 7
    private const val S_BOLD_DECIMAL = 8

    private const val STYLES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><numFmts count="3"><numFmt numFmtId="164" formatCode="[h]:mm"/><numFmt numFmtId="165" formatCode="hh:mm"/><numFmt numFmtId="166" formatCode="0.00"/></numFmts><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFEEF2FF"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="9"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="14" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="165" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="166" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/><xf numFmtId="164" fontId="1" fillId="0" borderId="0" xfId="0" applyNumberFormat="1" applyFont="1"/><xf numFmtId="166" fontId="1" fillId="0" borderId="0" xfId="0" applyNumberFormat="1" applyFont="1"/></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>"""

    /** Excel's day number: days since 30 Dec 1899, the time of day as a fraction. */
    private fun serial(t: LocalDateTime): Double =
        (t.toLocalDate().toEpochDay() - LocalDate.of(1899, 12, 30).toEpochDay()) + t.toLocalTime().toSecondOfDay() / 86_400.0

    private fun row(r: Int, vararg cells: String) = """<row r="$r">${cells.joinToString("")}</row>"""
    private fun num(col: String, r: Int, v: Double, s: Int) = """<c r="$col$r" s="$s"><v>$v</v></c>"""
    private fun str(col: String, r: Int, v: String, s: Int) = """<c r="$col$r" s="$s" t="inlineStr"><is><t>${esc(v)}</t></is></c>"""
    private fun formula(col: String, r: Int, f: String, cached: Double, s: Int) = """<c r="$col$r" s="$s"><f>$f</f><v>$cached</v></c>"""
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
