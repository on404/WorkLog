package io.github.on404.worklog

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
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
import java.time.format.DateTimeFormatter

private const val HOUR = 3_600_000L
private val HH_MM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** Notification channels (Android 8+) and the shared pieces of every notification. */
object Channels {
    const val GOAL = "daily_goal"
    const val AT_WORK = "at_work"
    const val REMINDER = "reminders"
    const val AUTO = "auto_check_in"

    fun ensure(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return    // Android 6-7 have no channels
        val nm = context.getSystemService(NotificationManager::class.java)
        fun ch(id: String, name: Int, desc: Int, importance: Int) =
            NotificationChannel(id, context.getString(name), importance).apply {
                description = context.getString(desc)
                if (importance <= NotificationManager.IMPORTANCE_LOW) setShowBadge(false)
            }
        nm.createNotificationChannels(
            listOf(
                ch(GOAL, R.string.notif_channel_name, R.string.notif_channel_desc, NotificationManager.IMPORTANCE_DEFAULT),
                ch(AT_WORK, R.string.channel_at_work, R.string.channel_at_work_desc, NotificationManager.IMPORTANCE_LOW),
                ch(REMINDER, R.string.channel_reminder, R.string.channel_reminder_desc, NotificationManager.IMPORTANCE_HIGH),
                ch(AUTO, R.string.channel_auto, R.string.channel_auto_desc, NotificationManager.IMPORTANCE_DEFAULT)
            )
        )
    }

    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /** Opens the app, on a page. */
    fun openApp(context: Context, page: Int = MainActivity.PAGE_MAIN): PendingIntent = PendingIntent.getActivity(
        context, 200 + page,
        Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_PAGE, page)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** A button on a notification or widget; handled by [WidgetActionReceiver] (not reachable by other apps). */
    fun action(context: Context, action: String, requestCode: Int): PendingIntent = PendingIntent.getBroadcast(
        context, requestCode,
        Intent(context, WidgetActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Lock screen shows only the title, never your times or hours. */
    fun publicVersion(context: Context, channel: String, icon: Int, title: CharSequence): Notification =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(icon)
            .setColor(ContextCompat.getColor(context, R.color.launcher_bg))
            .setContentTitle(title)
            .build()

    @SuppressLint("MissingPermission") // checked in canNotify()
    fun post(context: Context, id: Int, notification: Notification) {
        if (!canNotify(context)) return
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (e: SecurityException) {
            // Permission was revoked between the check and the call: nothing to do.
        }
    }

    fun cancel(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)
}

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
    const val NOTIFICATION_ID = 42

    fun canNotify(context: Context): Boolean = Channels.canNotify(context)

    fun notifyGoalReached(context: Context, status: WeekStatus) {
        if (!canNotify(context)) return
        Channels.ensure(context)
        val text = context.getString(
            R.string.notif_goal_text,
            formatDuration(status.workedTodayMillis),
            formatDuration(status.todayTargetMillis),
            formatDuration(status.workedMillis),
            formatDuration(status.targetMillis)
        )
        val title = context.getString(R.string.notif_goal_title)
        val notification = NotificationCompat.Builder(context, Channels.GOAL)
            .setSmallIcon(R.drawable.ic_stat_goal)
            .setColor(ContextCompat.getColor(context, R.color.launcher_bg))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(Channels.openApp(context))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(Channels.publicVersion(context, Channels.GOAL, R.drawable.ic_stat_goal, title))
            .build()
        Channels.post(context, NOTIFICATION_ID, notification)
    }
}

/** The "At work" notification: a live timer and a Check out button, shown while checked in. */
object WorkNotifications {
    const val ONGOING_ID = 43

    fun updateOngoing(context: Context, now: LocalDateTime = LocalDateTime.now()) {
        val settings = SettingsStore(context).load()
        val sessions = WorkStore(context).all()
        val active = sessions.activeSession(now.toEpochMillis())
        val start = active?.checkIn
        if (active == null || start == null || !settings.ongoingNotification || !Channels.canNotify(context)) {
            Channels.cancel(context, ONGOING_ID)
            return
        }
        Channels.ensure(context)
        val week = computeWeek(sessions, settings, now)
        val since = context.getString(R.string.notif_at_work_since, start.toLocalDateTime().format(HH_MM))
        val goal = when {
            !week.isWorkDayToday || week.todayTargetMillis <= 0 -> null
            week.todayReached -> context.getString(R.string.today_goal_reached_line)
            else -> context.getString(
                R.string.notif_at_work_goal_at,
                (now.toEpochMillis() + week.todayLeftMillis).toLocalDateTime().format(HH_MM)
            )
        }
        val title = context.getString(R.string.notif_at_work_title)
        val n = NotificationCompat.Builder(context, Channels.AT_WORK)
            .setSmallIcon(R.drawable.ic_stat_work)
            .setColor(ContextCompat.getColor(context, R.color.launcher_bg))
            .setContentTitle(title)
            .setContentText(if (goal == null) since else "$since · $goal")
            // the system counts up from check-in by itself
            .setWhen(start)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            // Android 16+: the running time also shows as a small chip in the status bar ("Live Update")
            .setRequestPromotedOngoing(true)
            .setContentIntent(Channels.openApp(context))
            .addAction(
                R.drawable.ic_logout, context.getString(R.string.action_check_out),
                Channels.action(context, WidgetActionReceiver.ACTION_CHECK_OUT, 11)
            )
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(Channels.publicVersion(context, Channels.AT_WORK, R.drawable.ic_stat_work, title))
            .build()
        Channels.post(context, ONGOING_ID, n)
    }
}

/**
 * "Forgot to check out?": one reminder per session after [GoalSettings.reminderHours] at work.
 * "Still working" snoozes it for an hour.
 */
object ReminderScheduler {
    const val NOTIFICATION_ID = 44
    private const val REQUEST_CODE = 4201
    private const val SNOOZE_MS = HOUR

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST_CODE, Intent(context, GoalAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** When the reminder for the open session is due (null: none). */
    fun dueAt(context: Context, now: Long = System.currentTimeMillis()): Long? {
        val settings = SettingsStore(context).load()
        if (settings.reminderHours <= 0) return null
        val active = WorkStore(context).activeSession() ?: return null
        val start = active.checkIn ?: return null
        val override = SettingsStore(context).reminderAt(active.id)
        return when (override) {
            0L -> start + settings.reminderHours * HOUR
            Long.MAX_VALUE -> null                      // already reminded for this session
            else -> override
        }?.takeIf { now - start < ACTIVE_WINDOW_MS }
    }

    /** Returns when the alarm was set for, or null (none needed, or shown now). */
    fun reschedule(context: Context, now: Long = System.currentTimeMillis()): Long? {
        val alarms = context.getSystemService(AlarmManager::class.java)
        alarms.cancel(alarmIntent(context))
        val active = WorkStore(context).all().activeSession(now)
        if (active == null) {
            Channels.cancel(context, NOTIFICATION_ID)         // checked out: the reminder is no longer needed
            return null
        }
        val at = dueAt(context, now) ?: return null
        if (at <= now) {
            notifyForgot(context, active)
            SettingsStore(context).setReminderAt(active.id, Long.MAX_VALUE)
            return null
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmIntent(context))
        return at
    }

    fun snooze(context: Context, now: Long = System.currentTimeMillis()) {
        val active = WorkStore(context).all().activeSession(now) ?: return
        SettingsStore(context).setReminderAt(active.id, now + SNOOZE_MS)
        Channels.cancel(context, NOTIFICATION_ID)
        reschedule(context, now)
    }

    private fun notifyForgot(context: Context, active: WorkSession) {
        val start = active.checkIn ?: return
        Channels.ensure(context)
        val title = context.getString(R.string.notif_forgot_title)
        val text = context.getString(
            R.string.notif_forgot_text,
            start.toLocalDateTime().format(HH_MM),
            formatDuration(System.currentTimeMillis() - start)
        )
        val n = NotificationCompat.Builder(context, Channels.REMINDER)
            .setSmallIcon(R.drawable.ic_stat_reminder)
            .setColor(ContextCompat.getColor(context, R.color.launcher_bg))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            // tap: open the entries to fix the time
            .setContentIntent(Channels.openApp(context, MainActivity.PAGE_ENTRIES))
            .addAction(
                R.drawable.ic_logout, context.getString(R.string.action_check_out_now),
                Channels.action(context, WidgetActionReceiver.ACTION_CHECK_OUT, 12)
            )
            .addAction(
                R.drawable.ic_login, context.getString(R.string.action_still_working),
                Channels.action(context, WidgetActionReceiver.ACTION_SNOOZE_REMINDER, 13)
            )
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(Channels.publicVersion(context, Channels.REMINDER, R.drawable.ic_stat_reminder, title))
            .build()
        Channels.post(context, NOTIFICATION_ID, n)
    }
}

/**
 * The app's own buttons: widget check in/out, notification "Check out", "Still working",
 * "Undo" for an automatic check-in. Not exported: only our own PendingIntents reach it.
 */
class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext.localized()
        when (intent.action) {
            ACTION_TOGGLE -> WorkActions.toggle(c)
            ACTION_CHECK_IN -> {
                WorkActions.checkIn(c)
                Channels.cancel(c, SmartReminders.START_ID)
            }
            ACTION_CHECK_OUT -> {
                WorkActions.checkOut(c)
                Channels.cancel(c, ReminderScheduler.NOTIFICATION_ID)
                Channels.cancel(c, SmartReminders.END_ID)
            }
            ACTION_SNOOZE_REMINDER -> ReminderScheduler.snooze(c)
            ACTION_UNDO_AUTO -> AutoCheckIn.undo(c)
        }
    }

    companion object {
        const val ACTION_TOGGLE = "io.github.on404.worklog.action.TOGGLE_CHECK_IN"
        const val ACTION_CHECK_IN = "io.github.on404.worklog.action.CHECK_IN"
        const val ACTION_CHECK_OUT = "io.github.on404.worklog.action.CHECK_OUT"
        const val ACTION_SNOOZE_REMINDER = "io.github.on404.worklog.action.SNOOZE_REMINDER"
        const val ACTION_UNDO_AUTO = "io.github.on404.worklog.action.UNDO_AUTO"
    }
}

/** Fires when today's goal should be reached, or the check-out reminder is due. */
class GoalAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // notifies if due, updates "done ✓" on the widgets, the new day after midnight
        AppSync.onDataChanged(context, forceWidgets = true)
    }
}

/** Alarms and geofences are cleared on reboot and app update: set them again. */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            AppSync.onDataChanged(context, forceWidgets = true)
            AutoCheckIn.register(context.applicationContext, force = true)     // Android forgets zones on restart / update
            AutoBackup.schedule(context.applicationContext)
        }
    }
}
