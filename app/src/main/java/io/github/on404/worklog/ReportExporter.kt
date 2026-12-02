package io.github.on404.worklog

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.YearMonth

/** The monthly report as a file: PDF, Excel or CSV. The same content: days and hours only. */
enum class ReportFormat(val extension: String, val mime: String) {
    PDF("pdf", "application/pdf"),
    EXCEL("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    CSV("csv", "text/csv")
}

/** Saves a report. Android 10+: public Downloads folder. Older: the app's documents folder. */
object ReportExporter {

    fun fileName(month: YearMonth, format: ReportFormat = ReportFormat.PDF) =
        "work_report_$month.${format.extension}" // e.g. work_report_2026-11.pdf

    fun export(context: Context, month: YearMonth, sessions: List<WorkSession>): Uri =
        export(context, month, sessions, ReportFormat.PDF)

    fun export(context: Context, month: YearMonth, sessions: List<WorkSession>, format: ReportFormat): Uri =
        save(context, fileName(month, format), format.mime) { out ->
            when (format) {
                ReportFormat.PDF -> PdfReportGenerator.write(context, month, sessions, out)
                ReportFormat.EXCEL -> SheetExport.writeXlsx(context, month, sessions, out)
                ReportFormat.CSV -> SheetExport.writeCsv(context, month, sessions, out)
            }
        }

    private fun save(context: Context, name: String, mime: String, write: (OutputStream) -> Unit): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            // Replace an earlier copy of the same month's report, if we created one.
            try {
                resolver.delete(collection, "${MediaStore.MediaColumns.DISPLAY_NAME}=?", arrayOf(name))
            } catch (e: Exception) {
                // not ours or not present: ignore
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create file in Downloads")
            resolver.openOutputStream(uri)?.use(write) ?: throw IllegalStateException("Could not write file")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } else {
            // Android 6-9: no storage permission needed for the app's own folder; shared through FileProvider
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                ?: File(context.filesDir, "reports")
            dir.mkdirs()
            val file = File(dir, name)
            FileOutputStream(file).use(write)
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }
}
