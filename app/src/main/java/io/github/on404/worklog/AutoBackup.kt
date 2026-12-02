package io.github.on404.worklog

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Weekly backup into a folder the user picked (for example a Drive or Downloads folder).
 * Runs only while charging, once a week; keeps the 4 newest files.
 */
object AutoBackup {
    private const val JOB_ID = 4600
    private const val PREFIX = "worklog-auto-"
    private const val KEEP = 4
    private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("auto_backup", Context.MODE_PRIVATE)

    fun fileName(day: LocalDate = LocalDate.now()) = "$PREFIX$day.json"

    /** The folder the user picked: keep access to it, remember it, back up now and every week. */
    fun useFolder(c: Context, tree: Uri): Boolean {
        return try {
            c.contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            val store = SettingsStore(c)
            store.saveProfile(store.profile.copy(backupFolder = tree.toString()))
            schedule(c)
            runNow(c)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun stop(c: Context) {
        val store = SettingsStore(c)
        val folder = store.profile.backupFolder
        store.saveProfile(store.profile.copy(backupFolder = ""))
        c.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        if (folder.isNotEmpty()) try {
            c.contentResolver.releasePersistableUriPermission(
                Uri.parse(folder), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) { /* already gone */ }
    }

    /** Once a week while charging (no wake-ups of its own). Nothing when no folder is set. */
    fun schedule(c: Context) {
        val js = c.getSystemService(JobScheduler::class.java) ?: return
        if (SettingsStore(c).profile.backupFolder.isEmpty()) {
            js.cancel(JOB_ID)
            return
        }
        if (js.allPendingJobs.any { it.id == JOB_ID }) return
        js.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(c, BackupJob::class.java))
                .setPeriodic(WEEK_MS)
                .setRequiresCharging(true)
                .setPersisted(true)
                .build()
        )
    }

    /** Writes today's backup file and removes the oldest ones. False if the folder can't be used. */
    fun runNow(c: Context): Boolean {
        val folder = SettingsStore(c).profile.backupFolder
        if (folder.isEmpty()) return false
        return try {
            val tree = Uri.parse(folder)
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val existing = children(c, tree)
            val name = fileName()
            val target = existing.firstOrNull { it.second == name }?.first
                ?: DocumentsContract.createDocument(c.contentResolver, parent, DataBackup.MIME, name)
                ?: return false
            DataBackup.write(c, target)
            // keep the newest few (the names sort by date)
            children(c, tree).filter { it.second.startsWith(PREFIX) }.sortedByDescending { it.second }.drop(KEEP).forEach {
                try { DocumentsContract.deleteDocument(c.contentResolver, it.first) } catch (e: Exception) { /* keep going */ }
            }
            prefs(c).edit { putLong("last", System.currentTimeMillis()); putBoolean("failed", false) }
            true
        } catch (e: Exception) {
            prefs(c).edit { putBoolean("failed", true) }
            false
        }
    }

    private fun children(c: Context, tree: Uri): List<Pair<Uri, String>> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = mutableListOf<Pair<Uri, String>>()
        c.contentResolver.query(
            uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
        )?.use { cur ->
            while (cur.moveToNext()) {
                val id = cur.getString(0) ?: continue
                val name = cur.getString(1) ?: continue
                out += DocumentsContract.buildDocumentUriUsingTree(tree, id) to name
            }
        }
        return out
    }

    fun status(c: Context): String {
        if (SettingsStore(c).profile.backupFolder.isEmpty()) return c.getString(R.string.auto_backup_off)
        if (prefs(c).getBoolean("failed", false)) return c.getString(R.string.auto_backup_failed)
        val last = prefs(c).getLong("last", 0)
        if (last == 0L) return c.getString(R.string.auto_backup_never)
        val day = last.toLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(c.appLocale()))
        return c.getString(R.string.auto_backup_last, day)
    }
}

/** Runs the weekly backup (JobScheduler: while charging). */
class BackupJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            AutoBackup.runNow(applicationContext)
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
