package io.github.on404.worklog

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * "You usually start at 08:10 — not checked in yet" and "You usually finish at 17:20 — still at work?".
 * Learns the usual times per weekday from the last 6 weeks (needs at least 3 days of that weekday).
 * At most one of each a day; nothing on days off.
 */
object SmartReminders {
    const val START_ID = 46
    const val END_ID = 47
    private const val RC_START = 4202
    private const val RC_END = 4203
    private const val LATE_MIN = 30L
    private const val OVER_MIN = 60L
    private val HH_MM = DateTimeFormatter.ofPattern("HH:mm")

    private fun prefs(c: Context) = c.getSharedPreferences("smart_reminders", Context.MODE_PRIVATE)

    private fun alarm(c: Context, rc: Int) = PendingIntent.getBroadcast(
        c, rc, Intent(c, GoalAlarmReceiver::class.java).setAction("smart.$rc"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** The usual first check-in and last check-out on [day] (null: not enough history). */
    fun usual(sessions: List<WorkSession>, day: DayOfWeek, today: LocalDate): Pair<LocalTime?, LocalTime?> {
        val from = today.minusDays(42)
        val byDate = sessions.filter { it.isComplete }.groupBy { it.checkIn!!.toLocalDate() }
            .filterKeys { it.dayOfWeek == day && it >= from && it < today }
        if (byDate.size < 3) return null to null
        fun median(times: List<LocalTime>) = times.sorted()[times.size / 2]
        val starts = byDate.values.map { d -> d.minOf { it.checkIn!! }.toLocalDateTime().toLocalTime() }
        val ends = byDate.values.map { d -> d.maxOf { it.checkOut!! }.toLocalDateTime().toLocalTime() }
        return median(starts) to median(ends)
    }

    fun reschedule(c: Context, now: LocalDateTime = LocalDateTime.now()) {
        val alarms = c.getSystemService(AlarmManager::class.java)
        alarms.cancel(alarm(c, RC_START))
        alarms.cancel(alarm(c, RC_END))
        if (!SettingsStore(c).profile.smartReminders) {
            Channels.cancel(c, START_ID); Channels.cancel(c, END_ID)
            return
        }
        val settings = SettingsStore(c).load()
        val sessions = WorkStore(c).all()
        val today = now.toLocalDate()
        val active = sessions.activeSession(now.toEpochMillis())
        if (active != null) {
            Channels.cancel(c, START_ID)
            val end = usual(sessions, today.dayOfWeek, today).second ?: return
            val at = today.atTime(end).plusMinutes(OVER_MIN)
            val since = active.checkIn?.toLocalDateTime() ?: return
            if (since >= at) return                                    // started late: no "usual finish" today
            if (at <= now) {
                if (prefs(c).getLong("end_for", 0) != active.id) {
                    prefs(c).edit { putLong("end_for", active.id) }
                    notify(c, END_ID, c.getString(R.string.smart_end_title), c.getString(R.string.smart_end_text, end.format(HH_MM)),
                        R.drawable.ic_logout, R.string.action_check_out_now, WidgetActionReceiver.ACTION_CHECK_OUT)
                }
            } else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMillis(), alarm(c, RC_END))
            return
        }
        Channels.cancel(c, END_ID)
        // the next work day that has a usual start and hasn't started yet
        for (i in 0..7) {
            val d = today.plusDays(i.toLong())
            if (d.dayOfWeek !in settings.workDays || settings.isOff(d)) continue
            if (i == 0 && sessions.any { (it.checkIn ?: it.checkOut ?: 0L).toLocalDate() == d }) continue
            val start = usual(sessions, d.dayOfWeek, today).first ?: continue
            val at = d.atTime(start).plusMinutes(LATE_MIN)
            if (at <= now) {
                if (i == 0 && now < at.plusHours(3) && prefs(c).getString("start_on", "") != d.toString()) {
                    prefs(c).edit { putString("start_on", d.toString()) }
                    notify(c, START_ID, c.getString(R.string.smart_start_title), c.getString(R.string.smart_start_text, start.format(HH_MM)),
                        R.drawable.ic_login, R.string.action_check_in, WidgetActionReceiver.ACTION_CHECK_IN)
                }
                continue
            }
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMillis(), alarm(c, RC_START))
            return
        }
    }

    private fun notify(c: Context, id: Int, title: String, text: String, icon: Int, action: Int, actionName: String) {
        if (!Channels.canNotify(c)) return
        Channels.ensure(c)
        val n = NotificationCompat.Builder(c, Channels.REMINDER)
            .setSmallIcon(R.drawable.ic_stat_reminder)
            .setColor(ContextCompat.getColor(c, R.color.launcher_bg))
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(Channels.openApp(c))
            .addAction(icon, c.getString(action), Channels.action(c, actionName, 20 + id))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(Channels.publicVersion(c, Channels.REMINDER, R.drawable.ic_stat_reminder, title))
            .build()
        Channels.post(c, id, n)
    }
}
