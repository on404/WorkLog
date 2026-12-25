package io.github.on404.worklog

import android.content.Context
import androidx.core.content.edit
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** The user's weekly goal. Work days are the first [workDaysPerWeek] days from [weekStart]. */
data class GoalSettings(
    val weeklyTargetMinutes: Int = 42 * 60,
    val workDaysPerWeek: Int = 5,
    val weekStart: DayOfWeek = defaultWeekStart(),
    val notifications: Boolean = true,
    /** Show a notification with a live timer while checked in. */
    val ongoingNotification: Boolean = true,
    /** Remind me to check out after this many hours at work (0 = never). */
    val reminderHours: Int = 10,
    /** Days marked as vacation, sick or holiday: not counted as work days. */
    val daysOff: Map<LocalDate, DayOff> = emptyMap(),
    /** Israel's holidays (Rosh Hashana, Yom Kippur, Sukkot, Pesach, Shavuot, Independence Day) are days off. */
    val israeliHolidays: Boolean = false
) {
    /** A work day that is marked off (or a holiday) needs no work and lowers the goal by its share. */
    fun isOff(date: LocalDate): Boolean =
        date in daysOff || (israeliHolidays && IsraeliHolidays.isHoliday(date))

    fun offKind(date: LocalDate): DayOff? =
        daysOff[date] ?: if (israeliHolidays && IsraeliHolidays.isHoliday(date)) DayOff.HOLIDAY else null

    val weeklyTargetMillis: Long get() = weeklyTargetMinutes * 60_000L

    /** e.g. Sunday + 5 days -> Sun..Thu, Monday + 6 days -> Mon..Sat */
    val workDays: List<DayOfWeek> get() = (0 until workDaysPerWeek).map { weekStart.plus(it.toLong()) }
}

/** Israel works Sunday-Thursday (or Friday); most other places Monday-Friday. */
fun defaultWeekStart(locale: Locale = Locale.getDefault()): DayOfWeek =
    if (locale.country == "IL" || locale.language == "he" || locale.language == "iw") DayOfWeek.SUNDAY
    else DayOfWeek.MONDAY

/**
 * Where the user stands this week, at a given moment. All values in milliseconds.
 * The week never crosses a month: it is cut at the 1st and the last day of the month.
 */
data class WeekStatus(
    /** First day counted: the week start, or the 1st of the month if later. */
    val weekStart: LocalDate,
    /** Last day counted: the week end, or the last day of the month if earlier. */
    val weekEnd: LocalDate,
    /** Weekly target for the work days that fall inside this month. */
    val targetMillis: Long,
    /** Work days of this week that fall inside this month. */
    val workDaysInWeek: Int,
    /** Work days in a full week (5 or 6). */
    val workDaysPerWeek: Int,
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
    /** A work day with nothing left to do: the week's goal was reached before today. */
    val weekDoneBeforeToday: Boolean get() = isWorkDayToday && todayTargetMillis <= 0
    val todayReached: Boolean get() = isWorkDayToday && todayTargetMillis > 0 && todayLeftMillis <= 0
    val extraMillis: Long get() = (workedMillis - targetMillis).coerceAtLeast(0)
    /** True for the short week at the start or end of a month. */
    val isPartial: Boolean get() = workDaysInWeek != workDaysPerWeek
}

/**
 * The counter restarts every month: a week that crosses a month boundary is cut at the boundary,
 * and its goal is the weekly goal minus one day's share (weekly / work days) for every work day
 * that falls in the other month. Example: Sun-Thu week, month starts on Monday ->
 * 42h - 8h24m = 33h36m for Mon-Thu.
 *
 * Today's goal = (this week's goal - worked before today) / work days left including today.
 * Time worked on days off still counts toward the week.
 */
fun computeWeek(sessions: List<WorkSession>, settings: GoalSettings, now: LocalDateTime): WeekStatus {
    val nowMillis = now.toEpochMillis()
    val today = now.toLocalDate()
    val calendarStart = today.with(TemporalAdjusters.previousOrSame(settings.weekStart))
    val calendarEnd = calendarStart.plusDays(6)
    val monthStart = today.withDayOfMonth(1)
    val monthEnd = today.withDayOfMonth(today.lengthOfMonth())
    val start = if (calendarStart.isBefore(monthStart)) monthStart else calendarStart
    val end = if (calendarEnd.isAfter(monthEnd)) monthEnd else calendarEnd
    val workDates = settings.workDays
        .map { d -> calendarStart.with(TemporalAdjusters.nextOrSame(d)) }
        .filter { !it.isBefore(start) && !it.isAfter(end) && !settings.isOff(it) }
        .sorted()

    val counted = sessions.filter {
        val d = it.time.toLocalDate()
        !d.isBefore(start) && !d.isAfter(end) && (it.isComplete || it.isActive(nowMillis))
    }
    val before = counted.filter { it.time.toLocalDate().isBefore(today) }.sumOf { it.duration(nowMillis) }
    val todayWorked = counted.filter { it.time.toLocalDate() == today }.sumOf { it.duration(nowMillis) }
    val worked = counted.sumOf { it.duration(nowMillis) }

    val target = settings.weeklyTargetMillis * workDates.size / settings.workDaysPerWeek
    val isWorkDay = today in workDates
    val daysFromToday = workDates.count { !it.isBefore(today) }
    val todayTarget = if (isWorkDay && daysFromToday > 0) ceilToMinute((target - before).coerceAtLeast(0) / daysFromToday) else 0L
    val weekLeft = (target - worked).coerceAtLeast(0)
    val after = workDates.filter { it.isAfter(today) }

    return WeekStatus(
        weekStart = start,
        weekEnd = end,
        targetMillis = target,
        workDaysInWeek = workDates.size,
        workDaysPerWeek = settings.workDaysPerWeek,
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

/** Monthly goal and progress for one month. Shown in the app only, never in the PDF report. */
data class MonthStatus(
    val month: YearMonth,
    /** Work days in the month x one day's share (weekly goal / work days per week). */
    val targetMillis: Long,
    val workDaysInMonth: Int,
    /** Complete entries in the month, plus the running session. */
    val workedMillis: Long,
    /** What is still missing for the month if you stop working now. */
    val leftMillis: Long,
    /** Work days in the month after today (0 for past months). */
    val workDaysAfterToday: Int,
    /** [leftMillis] spread over [workDaysAfterToday]. */
    val perDayAfterTodayMillis: Long,
    val isCurrentMonth: Boolean,
    val isPastMonth: Boolean
) {
    val reached: Boolean get() = targetMillis > 0 && leftMillis <= 0
    val extraMillis: Long get() = (workedMillis - targetMillis).coerceAtLeast(0)
}

/** The monthly goal equals the sum of that month's (possibly cut) weekly goals. */
fun computeMonth(sessions: List<WorkSession>, settings: GoalSettings, month: YearMonth, now: LocalDateTime): MonthStatus {
    val nowMillis = now.toEpochMillis()
    val today = now.toLocalDate()
    val workDays = settings.workDays.toSet()
    val dates = (1..month.lengthOfMonth()).map { month.atDay(it) }
        .filter { it.dayOfWeek in workDays && !settings.isOff(it) }
    val target = settings.weeklyTargetMillis * dates.size / settings.workDaysPerWeek
    val worked = sessions
        .filter { YearMonth.from(it.time.toLocalDate()) == month && (it.isComplete || it.isActive(nowMillis)) }
        .sumOf { it.duration(nowMillis) }
    val current = YearMonth.from(today) == month
    val after = if (current) dates.count { it.isAfter(today) } else 0
    val left = (target - worked).coerceAtLeast(0)
    return MonthStatus(
        month = month,
        targetMillis = target,
        workDaysInMonth = dates.size,
        workedMillis = worked,
        leftMillis = left,
        workDaysAfterToday = after,
        perDayAfterTodayMillis = if (after == 0) 0 else ceilToMinute(left / after),
        isCurrentMonth = current,
        isPastMonth = month.isBefore(YearMonth.from(today))
    )
}

/** Time worked per day (complete entries plus the running session), by the entry's day. */
fun dailyTotals(sessions: List<WorkSession>, now: LocalDateTime): Map<LocalDate, Long> {
    val nowMillis = now.toEpochMillis()
    return sessions
        .filter { it.isComplete || it.isActive(nowMillis) }
        .groupBy { it.time.toLocalDate() }
        .mapValues { (_, list) -> list.sumOf { it.duration(nowMillis) } }
}

/** One work day's share of the weekly goal, e.g. 42h / 5 = 8h 24m. */
val GoalSettings.dailyShareMillis: Long get() = weeklyTargetMillis / workDaysPerWeek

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
            notifications = prefs.getBoolean(KEY_NOTIFY, d.notifications),
            ongoingNotification = prefs.getBoolean(KEY_ONGOING, d.ongoingNotification),
            reminderHours = prefs.getInt(KEY_REMINDER, d.reminderHours).coerceIn(0, 20),
            daysOff = DayOff.decode(prefs.getString(KEY_DAYS_OFF, "") ?: ""),
            israeliHolidays = prefs.getBoolean(KEY_HOLIDAYS, defaultHolidays())
        )
    }

    /** Hebrew / Israel phones get Israel's holidays by default. */
    private fun defaultHolidays(): Boolean {
        val l = java.util.Locale.getDefault()
        return l.country == "IL" || l.language == "he" || l.language == "iw"
    }

    fun setDayOff(date: LocalDate, kind: DayOff?) {
        val map = load().daysOff.toMutableMap()
        if (kind == null) map.remove(date) else map[date] = kind
        // keep two years back: older marks no longer change anything shown
        val oldest = LocalDate.now().minusYears(2)
        prefs.edit { putString(KEY_DAYS_OFF, DayOff.encode(map.filterKeys { !it.isBefore(oldest) })) }
    }

    /** Everything that isn't part of the work-week goal. */
    val profile: Profile get() = Profile.load(prefs)
    fun saveProfile(p: Profile) = p.save(prefs)

    fun save(s: GoalSettings) = prefs.edit {
        putInt(KEY_MINUTES, s.weeklyTargetMinutes)
        putInt(KEY_DAYS, s.workDaysPerWeek)
        putString(KEY_START, s.weekStart.name)
        putBoolean(KEY_NOTIFY, s.notifications)
        putBoolean(KEY_ONGOING, s.ongoingNotification)
        putInt(KEY_REMINDER, s.reminderHours)
        putString(KEY_DAYS_OFF, DayOff.encode(s.daysOff))
        putBoolean(KEY_HOLIDAYS, s.israeliHolidays)
    }

    /** App language: "" follows the phone, otherwise "en" or "he". */
    var language: String
        get() = prefs.getString(KEY_LANGUAGE, "") ?: ""
        set(v) = prefs.edit { putString(KEY_LANGUAGE, v) }

    /** When to remind about an open session (per session, so snoozing works). */
    fun reminderAt(sessionId: Long): Long = prefs.getLong("reminder_at_$sessionId", 0L)
    fun setReminderAt(sessionId: Long, at: Long) = prefs.edit {
        // keep only the current session's value
        prefs.all.keys.filter { it.startsWith("reminder_at_") }.forEach { remove(it) }
        putLong("reminder_at_$sessionId", at)
    }

    fun wasGoalNotified(day: LocalDate) = prefs.getBoolean("notified_$day", false)
    /** Only today's mark is kept: settings don't grow by one entry every day. */
    fun markGoalNotified(day: LocalDate) = prefs.edit {
        prefs.all.keys.filter { it.startsWith("notified_") }.forEach { remove(it) }
        putBoolean("notified_$day", true)
    }

    var notificationPermissionAsked: Boolean
        get() = prefs.getBoolean(KEY_ASKED, false)
        set(v) = prefs.edit { putBoolean(KEY_ASKED, v) }

    companion object {
        private const val KEY_MINUTES = "weekly_target_minutes"
        private const val KEY_DAYS = "work_days_per_week"
        private const val KEY_START = "week_start"
        private const val KEY_NOTIFY = "notify_daily_goal"
        private const val KEY_ASKED = "notification_permission_asked"
        private const val KEY_ONGOING = "ongoing_notification"
        private const val KEY_REMINDER = "reminder_hours"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_DAYS_OFF = "days_off"
        private const val KEY_HOLIDAYS = "israeli_holidays"
    }
}
