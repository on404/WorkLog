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
import java.time.YearMonth

/** Saves the PDF report. Android 10+: public Downloads folder. Older: app documents folder. */
object ReportExporter {

    fun fileName(month: YearMonth) = "work_report_$month.pdf" // e.g. work_report_2026-11.pdf

    fun export(context: Context, month: YearMonth, sessions: List<WorkSession>): Uri {
        val name = fileName(month)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create file in Downloads")
            resolver.openOutputStream(uri)?.use { PdfReportGenerator.write(month, sessions, it) }
                ?: throw IllegalStateException("Could not write file")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                ?: File(context.filesDir, "reports")
            dir.mkdirs()
            val file = File(dir, name)
            FileOutputStream(file).use { PdfReportGenerator.write(month, sessions, it) }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }
    }
}
