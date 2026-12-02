package io.github.on404.worklog

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.YearMonth
import java.time.format.DateTimeFormatter

/** "Download": PDF, Excel or CSV for a month (and a job, when there are several). */
class ReportUi(
    private val activity: AppCompatActivity,
    private val snack: (String) -> Unit,
    private val onExported: () -> Unit
) {
    private val store get() = WorkStore(activity)
    private val monthFmt get() = DateTimeFormatter.ofPattern("LLLL yyyy", activity.appLocale())

    fun choose(month: YearMonth) {
        if (store.sessionsIn(month).isEmpty()) {
            snack(activity.getString(R.string.no_entries_month, month.atDay(1).format(monthFmt)))
            return
        }
        val formats = ReportFormat.entries
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.download_as)
            .setItems(
                arrayOf(activity.getString(R.string.format_pdf), activity.getString(R.string.format_excel), activity.getString(R.string.format_csv))
            ) { _, which -> chooseJob(month, formats[which]) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** With several jobs: all of them together, or one. */
    private fun chooseJob(month: YearMonth, format: ReportFormat) {
        val profile = SettingsStore(activity).profile
        if (!profile.hasJobs) return export(month, format, null)
        val jobs = listOf(0 to activity.getString(R.string.job_main)) + profile.jobs.map { it.id to it.name }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.report_which_job)
            .setItems((listOf(activity.getString(R.string.report_all_jobs)) + jobs.map { it.second }).toTypedArray()) { _, i ->
                export(month, format, if (i == 0) null else jobs[i - 1])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun export(month: YearMonth, format: ReportFormat = ReportFormat.PDF, job: Pair<Int, String>? = null) {
        val list = store.sessionsIn(month).filter { job == null || it.job == job.first }
        if (list.isEmpty()) {
            snack(activity.getString(R.string.no_entries_month, month.atDay(1).format(monthFmt)))
            return
        }
        try {
            val uri = ReportExporter.export(activity, month, list, format, job?.second)
            if (format == ReportFormat.PDF && job == null) store.markReportExported(month)
            onExported()
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.report_saved_title)
                .setMessage(activity.getString(R.string.report_saved_msg, ReportExporter.fileName(month, format, job?.second)))
                .setPositiveButton(R.string.open) { _, _ -> open(uri, format) }
                .setNeutralButton(R.string.share) { _, _ -> share(uri, format) }
                .setNegativeButton(R.string.close, null)
                .show()
        } catch (e: Exception) {
            snack(activity.getString(R.string.report_error, e.message ?: e.javaClass.simpleName))
        }
    }

    private fun open(uri: Uri, format: ReportFormat) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, format.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            snack(activity.getString(if (format == ReportFormat.PDF) R.string.no_pdf_viewer else R.string.no_file_viewer))
        }
    }

    private fun share(uri: Uri, format: ReportFormat) {
        val intent = Intent(Intent.ACTION_SEND).setType(format.mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.share_report)))
    }
}
