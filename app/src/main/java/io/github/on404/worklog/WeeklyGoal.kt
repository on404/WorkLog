package io.github.on404.worklog

import android.content.Context
import androidx.core.content.edit
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** The user's weekly goal. Work days are the first [workDaysPerWeek] days from [weekStart]. */
data class GoalSettings(
    val weeklyTargetMinutes: Int = 42 * 60,
    val workDaysPerWeek: Int = 5,
    val weekStart: DayOfWeek = defaultWeekStart(),
    val notifications: Boolean = true
) {
    val weeklyTargetMillis: Long get() = weeklyTargetMinutes * 60_000L

    /** e.g. Sunday + 5 days -> Sun..Thu, Monday + 6 days -> Mon..Sat */
    val workDays: List<DayOfWeek> get() = (0 until workDaysPerWeek).map { weekStart.plus(it.toLong()) }
}

/** Israel works Sunday-Thursday (or Friday); most other places Monday-Friday. */
fun defaultWeekStart(locale: Locale = Locale.getDefault()): DayOfWeek =
    if (locale.country == "IL" || locale.language == "he" || locale.language == "iw") DayOfWeek.SUNDAY
    else DayOfWeek.MONDAY

/** Where the user stands this week, at a given moment. All values in milliseconds. */
data class WeekStatus(
    val weekStart: LocalDate,
    val weekEnd: LocalDate,
    val targetMillis: Long,
    /** Everything worked this week, including the running session. */
    val workedMillis: Long,
    val workedBeforeTodayMillis: Long,
    val workedTodayMillis: Long,
    val isWorkDayToday: Boolean,
    /** Today's share of what is still needed; fixed for the whole day. 0 on a day off. */
    val todayTargetMillis: Long,
    /** How much more to work today to reach today's goal. */
    val todayLeftMillis: Long,
    /** What is still missing for the week if you stop working now. */
    val weekLeftMillis: Long,
    /** Work days still to come after today. */
    val workDaysAfterToday: List<LocalDate>,
    /** [weekLeftMillis] spread over [workDaysAfterToday]. */
    val perDayAfterTodayMillis: Long
) {
    val weekReached: Boolean get() = weekLeftMillis <= 0
    val todayReached: Boolean get() = isWorkDayToday && todayTargetMillis > 0 && todayLeftMillis <= 0
    val extraMillis: Long get() = (workedMillis - targetMillis).coerceAtLeast(0)
}

/**
 * Today's goal = (weekly target - worked before today) / work days left including today.
 * Time worked on days off still counts toward the week.
 */
fun computeWeek(sessions: List<WorkSession>, settings: GoalSettings, now: LocalDateTime): WeekStatus {
    val nowMillis = now.toEpochMillis()
    val today = now.toLocalDate()
    val start = today.with(TemporalAdjusters.previousOrSame(settings.weekStart))
    val end = start.plusDays(6)
    val workDates = settings.workDays.map { d -> start.with(TemporalAdjusters.nextOrSame(d)) }.sorted()

    val counted = sessions.filter {
        val d = it.time.toLocalDate()
        !d.isBefore(start) && !d.isAfter(end) && (it.isComplete || it.isActive(nowMillis))
    }
    val before = counted.filter { it.time.toLocalDate().isBefore(today) }.sumOf { it.duration(nowMillis) }
    val todayWorked = counted.filter { it.time.toLocalDate() == today }.sumOf { it.duration(nowMillis) }
    val worked = counted.sumOf { it.duration(nowMillis) }

    val target = settings.weeklyTargetMillis
    val isWorkDay = today in workDates
    val daysFromToday = workDates.count { !it.isBefore(today) }
    val todayTarget = if (isWorkDay && daysFromToday > 0) ceilToMinute((target - before).coerceAtLeast(0) / daysFromToday) else 0L
    val weekLeft = (target - worked).coerceAtLeast(0)
    val after = workDates.filter { it.isAfter(today) }

    return WeekStatus(
        weekStart = start,
        weekEnd = end,
        targetMillis = target,
        workedMillis = worked,
        workedBeforeTodayMillis = before,
        workedTodayMillis = todayWorked,
        isWorkDayToday = isWorkDay,
        todayTargetMillis = todayTarget,
        todayLeftMillis = (todayTarget - todayWorked).coerceAtLeast(0),
        weekLeftMillis = weekLeft,
        workDaysAfterToday = after,
        perDayAfterTodayMillis = if (after.isEmpty()) 0 else ceilToMinute(weekLeft / after.size)
    )
}

/** Goals are whole minutes, rounded up, so the goal shown is never a few seconds short. */
private fun ceilToMinute(millis: Long): Long = (millis + 59_999) / 60_000 * 60_000

/** Stores [GoalSettings] in SharedPreferences. */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(): GoalSettings {
        val d = GoalSettings()
        return GoalSettings(
            weeklyTargetMinutes = prefs.getInt(KEY_MINUTES, d.weeklyTargetMinutes),
            workDaysPerWeek = prefs.getInt(KEY_DAYS, d.workDaysPerWeek).coerceIn(1, 7),
            weekStart = prefs.getString(KEY_START, null)
                ?.let { runCatching { DayOfWeek.valueOf(it) }.getOrNull() } ?: d.weekStart,
            notifications = prefs.getBoolean(KEY_NOTIFY, d.notifications)
        )
    }

    fun save(s: GoalSettings) = prefs.edit {
        putInt(KEY_MINUTES, s.weeklyTargetMinutes)
        putInt(KEY_DAYS, s.workDaysPerWeek)
        putString(KEY_START, s.weekStart.name)
        putBoolean(KEY_NOTIFY, s.notifications)
    }

    fun wasGoalNotified(day: LocalDate) = prefs.getBoolean("notified_$day", false)
    fun markGoalNotified(day: LocalDate) = prefs.edit { putBoolean("notified_$day", true) }

    var notificationPermissionAsked: Boolean
        get() = prefs.getBoolean(KEY_ASKED, false)
        set(v) = prefs.edit { putBoolean(KEY_ASKED, v) }

    companion object {
        private const val KEY_MINUTES = "weekly_target_minutes"
        private const val KEY_DAYS = "work_days_per_week"
        private const val KEY_START = "week_start"
        private const val KEY_NOTIFY = "notify_daily_goal"
        private const val KEY_ASKED = "notification_permission_asked"
    }
}
