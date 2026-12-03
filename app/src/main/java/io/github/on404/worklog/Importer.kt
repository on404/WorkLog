package io.github.on404.worklog

import android.content.Context
import android.net.Uri
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream

/**
 * Brings in hours from a CSV or Excel (.xlsx) file: WorkLog's own reports, or another app's export.
 * It looks for a header row with a date, a check-in and a check-out column (English or Hebrew),
 * reads each row, and skips what it can't understand. Nothing is changed until the user agrees.
 */
object Importer {
    data class Result(val sessions: List<WorkSession>, val skipped: Int)

    class BadFile : Exception()

    private const val MAX_BYTES = 8L * 1024 * 1024
    private const val MAX_ROWS = 20_000

    private val dateWords = listOf("date", "day", "תאריך", "יום")
    private val inWords = listOf("in", "check in", "check-in", "start", "from", "כניסה", "התחלה", "משעה")
    private val outWords = listOf("out", "check out", "check-out", "end", "to", "יציאה", "סיום", "עד שעה")
    private val noteWords = listOf("note", "notes", "comment", "הערה", "הערות")

    fun read(context: Context, uri: Uri): Result {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_BYTES) throw BadFile()
            }
            out.toByteArray()
        } ?: throw BadFile()
        val rows = if (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) xlsxRows(bytes) else csvRows(String(bytes, Charsets.UTF_8))
        return fromRows(rows)
    }

    fun fromRows(rows: List<List<String>>): Result {
        val headerIndex = rows.take(30).indexOfFirst { row -> column(row, dateWords) >= 0 && (column(row, inWords) >= 0 || column(row, outWords) >= 0) }
        if (headerIndex < 0) throw BadFile()
        val header = rows[headerIndex]
        val cDate = column(header, dateWords)
        val cIn = column(header, inWords)
        val cOut = column(header, outWords)
        val cNote = column(header, noteWords)
        val out = mutableListOf<WorkSession>()
        var skipped = 0
        for (row in rows.drop(headerIndex + 1).take(MAX_ROWS)) {
            if (row.all { it.isBlank() }) continue
            val date = parseDate(row.getOrNull(cDate)) ?: run { skipped++; null } ?: continue
            val tin = if (cIn >= 0) parseTime(row.getOrNull(cIn)) else null
            val tout = if (cOut >= 0) parseTime(row.getOrNull(cOut)) else null
            if (tin == null && tout == null) { skipped++; continue }
            val inMs = tin?.let { date.atTime(it).toEpochMillis() }
            var outMs = tout?.let { date.atTime(it).toEpochMillis() }
            if (inMs != null && outMs != null && outMs <= inMs) outMs += 86_400_000L      // past midnight
            if (inMs != null && outMs != null && outMs - inMs > 24 * 3_600_000L) { skipped++; continue }
            val note = if (cNote >= 0) row.getOrNull(cNote)?.trim()?.take(SessionCodec.MAX_NOTE)?.ifEmpty { null } else null
            out += WorkSession(0, inMs, outMs, note)
        }
        return Result(out, skipped)
    }

    private fun column(row: List<String>, words: List<String>): Int =
        row.indexOfFirst { cell -> val c = cell.trim().lowercase(); words.any { w -> c == w || c.startsWith("$w ") || c.endsWith(" $w") || (w.length > 3 && c.contains(w)) } }

    private val dateFormats = listOf("d/M/yyyy", "d.M.yyyy", "d-M-yyyy", "yyyy-M-d", "d/M/yy", "d.M.yy", "M/d/yyyy")
        .map { DateTimeFormatter.ofPattern(it) }

    fun parseDate(text: String?): LocalDate? {
        val t = text?.trim()?.substringBefore(' ')?.trim().orEmpty()
        if (t.isEmpty()) return null
        t.toDoubleOrNull()?.let { serial ->               // Excel's day number
            if (serial in 20_000.0..80_000.0) return LocalDate.of(1899, 12, 30).plusDays(serial.toLong())
        }
        for (f in dateFormats) runCatching { return LocalDate.parse(t, f) }
        return runCatching { LocalDateTime.parse(text!!.trim()).toLocalDate() }.getOrNull()
    }

    fun parseTime(text: String?): LocalTime? {
        val t = text?.trim().orEmpty()
        if (t.isEmpty() || t == "—" || t == "-") return null
        t.toDoubleOrNull()?.let { f ->                    // Excel keeps times as a part of a day
            if (f in 0.0..1.0) return LocalTime.ofSecondOfDay(((f * 86_400).toLong() + 30) / 60 * 60 % 86_400)
        }
        val m = Regex("""(\d{1,2})[:.](\d{2})""").find(t) ?: return null
        val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
        val pm = t.contains("pm", true) && h < 12
        val am12 = t.contains("am", true) && h == 12
        return if (h in 0..23 && min in 0..59) LocalTime.of(if (pm) h + 12 else if (am12) 0 else h, min) else null
    }

    /** CSV with commas, semicolons or tabs, and quoted cells. */
    fun csvRows(text: String): List<List<String>> {
        val body = text.removePrefix(0xFEFF.toChar().toString())   // a byte-order mark some programs put first
        val first = body.lineSequence().firstOrNull().orEmpty()
        val sep = listOf(',', ';', '\t').maxByOrNull { c -> first.count { it == c } } ?: ','
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < body.length && rows.size < MAX_ROWS + 30) {
            val ch = body[i]
            when {
                quoted && ch == '"' && i + 1 < body.length && body[i + 1] == '"' -> { cell.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                !quoted && ch == sep -> { row += cell.toString(); cell.clear() }
                !quoted && (ch == '\n' || ch == '\r') -> {
                    if (ch == '\r' && i + 1 < body.length && body[i + 1] == '\n') i++
                    row += cell.toString(); cell.clear(); rows += row; row = mutableListOf()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row += cell.toString(); rows += row }
        return rows
    }

    /** The first sheet of an .xlsx file (shared strings and plain values). */
    fun xlsxRows(bytes: ByteArray): List<List<String>> {
        var shared: ByteArray? = null
        var sheet: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var total = 0L
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name == "xl/sharedStrings.xml" || e.name == "xl/worksheets/sheet1.xml") {
                    val data = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        data.write(buf, 0, n)
                        total += n
                        if (total > 4 * MAX_BYTES) throw BadFile()      // a "zip bomb"
                    }
                    if (e.name.endsWith("sharedStrings.xml")) shared = data.toByteArray() else sheet = data.toByteArray()
                }
            }
        }
        val strings = mutableListOf<String>()
        shared?.let { s ->
            val p = Xml.newPullParser().apply { setInput(ByteArrayInputStream(s), "UTF-8") }
            val sb = StringBuilder()
            var inSi = false
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> if (p.name == "si") { inSi = true; sb.clear() }
                    XmlPullParser.TEXT -> if (inSi) sb.append(p.text)
                    XmlPullParser.END_TAG -> if (p.name == "si") { inSi = false; strings += sb.toString() }
                }
            }
        }
        val rows = mutableListOf<List<String>>()
        val p = Xml.newPullParser().apply { setInput(ByteArrayInputStream(sheet ?: throw BadFile()), "UTF-8") }
        var row = mutableListOf<String>()
        var col = 0
        var type = ""
        val value = StringBuilder()
        var inValue = false
        while (p.next() != XmlPullParser.END_DOCUMENT && rows.size < MAX_ROWS + 30) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "row" -> row = mutableListOf()
                    "c" -> {
                        type = p.getAttributeValue(null, "t") ?: ""
                        col = colIndex(p.getAttributeValue(null, "r") ?: "")
                        value.clear()
                    }
                    "v", "t" -> inValue = true
                }
                XmlPullParser.TEXT -> if (inValue) value.append(p.text)
                XmlPullParser.END_TAG -> when (p.name) {
                    "v", "t" -> inValue = false
                    "c" -> {
                        val v = if (type == "s") strings.getOrNull(value.toString().trim().toIntOrNull() ?: -1).orEmpty() else value.toString()
                        while (row.size < col) row += ""
                        if (row.size == col) row += v
                    }
                    "row" -> rows += row
                }
            }
        }
        return rows
    }

    private fun colIndex(ref: String): Int {
        var n = 0
        for (ch in ref) { if (ch !in 'A'..'Z') break; n = n * 26 + (ch - 'A' + 1) }
        return (n - 1).coerceIn(0, 200)
    }

    /** Adds the entries; ones already there (same check-in and check-out) are left out. Returns how many were added. */
    fun apply(context: Context, r: Result): Int = WorkStore(context).merge(r.sessions)
}
