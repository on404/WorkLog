package io.github.on404.worklog

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.LocalDateTime

/**
 * While the user is checked in, keeps one alarm set for the moment today's goal is reached.
 * Called after every change (check in/out, edit, settings) and on boot / app update.
 */
object GoalScheduler {
    private const val REQUEST_CODE = 4200

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST_CODE, Intent(context, GoalAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Returns the time the alarm was set for, or null if none is needed. */
    fun reschedule(context: Context, now: LocalDateTime = LocalDateTime.now()): Long? {
        val alarms = context.getSystemService(AlarmManager::class.java)
        alarms.cancel(alarmIntent(context))

        val settingsStore = SettingsStore(context)
        val settings = settingsStore.load()
        if (!settings.notifications) return null

        val sessions = WorkStore(context).all()
        val nowMillis = now.toEpochMillis()
        if (sessions.activeSession(nowMillis) == null) return null      // only while at work
        val today = now.toLocalDate()
        if (settingsStore.wasGoalNotified(today)) return null

        val status = computeWeek(sessions, settings, now)
        if (!status.isWorkDayToday || status.todayTargetMillis <= 0) return null

        if (status.todayReached) {
            GoalNotifier.notifyGoalReached(context, status)
            settingsStore.markGoalNotified(today)
            return null
        }
        // Inexact but allowed while the phone is idle; no special alarm permission needed.
        val at = nowMillis + status.todayLeftMillis
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(context))
        return at
    }
}

object GoalNotifier {
    private const val CHANNEL_ID = "daily_goal"
    const val NOTIFICATION_ID = 42

    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return    // Android 6-7 have no channels
        val channel = NotificationChannel(
            CHANNEL_ID, context.getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = context.getString(R.string.notif_channel_desc) }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    @SuppressLint("MissingPermission") // checked in canNotify()
    fun notifyGoalReached(context: Context, status: WeekStatus) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = context.getString(
            R.string.notif_goal_text,
            formatDuration(status.workedTodayMillis),
            formatDuration(status.todayTargetMillis),
            formatDuration(status.workedMillis),
            formatDuration(status.targetMillis)
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_goal)
            .setColor(ContextCompat.getColor(context, R.color.launcher_bg))
            .setContentTitle(context.getString(R.string.notif_goal_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            // Lock screen shows only the title, never your hours
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_goal)
                    .setColor(ContextCompat.getColor(context, R.color.launcher_bg))
                    .setContentTitle(context.getString(R.string.notif_goal_title))
                    .build()
            )
            .build()
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Permission was revoked between the check and the call: nothing to do.
        }
    }
}

/** Fires when today's goal should be reached; re-checks the data before notifying. */
class GoalAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        GoalScheduler.reschedule(context)
        WidgetUpdater.updateAll(context)      // e.g. "done ✓" on the widgets
    }
}

/** Alarms are cleared on reboot and app update: set the goal alarm again. */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            GoalScheduler.reschedule(context)
            WidgetUpdater.updateAll(context)
        }
    }
}
