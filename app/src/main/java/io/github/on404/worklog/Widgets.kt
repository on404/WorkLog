package io.github.on404.worklog

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.createBitmap
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

// ---------------- The five home-screen widgets ----------------

/** Check in / out (2x2): status, live timer, today's progress and the button. */
class CheckInWidget : BaseWidget()

/** This week (4x2): weekly goal, today's goal, bars per day. */
class WeekWidget : BaseWidget()

/** Month (4x3): monthly goal, totals, heat-map calendar. */
class MonthWidget : BaseWidget()

/** Today's entries (4x2). */
class EntriesWidget : BaseWidget()

/** Today's goal (2x2): a ring with today's hours, what's left and when it will be reached. */
class TodayGoalWidget : BaseWidget()

abstract class BaseWidget : AppWidgetProvider() {
    // Widget providers must be reachable by the launcher, so any app can send them an update.
    // Only our own widgets are ever drawn, whatever ids such a message names.
    private fun ours(context: Context, manager: AppWidgetManager, ids: IntArray): IntArray {
        val mine = manager.getAppWidgetIds(ComponentName(context, this::class.java)).toHashSet()
        return ids.filter { it in mine }.distinct().toIntArray()
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val valid = ours(context, manager, ids)
        if (valid.isNotEmpty()) WidgetUpdater.update(context, manager, this::class.java, valid)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        val valid = ours(context, manager, intArrayOf(id))
        if (valid.isNotEmpty()) WidgetUpdater.update(context, manager, this::class.java, valid)  // resized: redraw charts
    }

}

/** Builds and pushes the widget views. Called whenever the data changes. */
object WidgetUpdater {

    private val providers = listOf(
        CheckInWidget::class.java, WeekWidget::class.java, MonthWidget::class.java, EntriesWidget::class.java,
        TodayGoalWidget::class.java
    )

    fun hasWidgets(c: Context): Boolean {
        val manager = AppWidgetManager.getInstance(c) ?: return false
        return providers.any { manager.getAppWidgetIds(ComponentName(c, it)).isNotEmpty() }
    }

    @Volatile private var lastStamp = ""
    @Volatile private var lastAt = 0L

    /**
     * Redraws every placed widget. Saves battery: the same data, language and theme within a minute
     * (e.g. opening the app twice) is not drawn again.
     */
    fun updateAll(appContext: Context, force: Boolean = false) {
        val context = appContext.localized()
        val manager = AppWidgetManager.getInstance(context) ?: return
        val stamp = listOf(
            WorkStore(context).dataStamp(), SettingsStore(context).load().hashCode(), context.appLocale(),
            context.resources.configuration.uiMode, java.time.LocalDate.now()
        ).joinToString("|")
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && stamp == lastStamp && now - lastAt < 60_000) return
        lastStamp = stamp
        lastAt = now
        for (cls in providers) {
            val ids = manager.getAppWidgetIds(ComponentName(context, cls))
            if (ids.isNotEmpty()) update(context, manager, cls, ids)
        }
    }

    fun update(appContext: Context, manager: AppWidgetManager, cls: Class<*>, ids: IntArray) {
        val context = appContext.localized()
        val now = LocalDateTime.now()
        val data = Data(context, now)
        for (id in ids) {
            val options = manager.getAppWidgetOptions(id)
            val sizes = exactSizes(options)
            val views = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && sizes.isNotEmpty()) {
                // Android 12+: a layout for each size the widget can have (portrait and landscape);
                // the launcher shows the right one instantly when the widget is resized or rotated.
                // The chart pictures of all sizes share one memory budget.
                val perSize = bitmapBudget(context) / sizes.size
                RemoteViews(sizes.associateWith { build(context, cls, data, it.width.toInt(), it.height.toInt(), perSize) })
            } else {
                val (w, h) = sizeDp(options, cls)
                build(context, cls, data, w, h, bitmapBudget(context))
            }
            manager.updateAppWidget(id, views)
        }
    }

    /** The exact sizes (dp) the launcher reports for this widget (Android 12+). */
    private fun exactSizes(options: Bundle?): List<SizeF> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || options == null) return emptyList()
        val list: List<SizeF>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
        } else {
            @Suppress("DEPRECATION")
            options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES)
        }
        return list.orEmpty().filter { it.width > 0 && it.height > 0 }.distinct().take(4)
    }

    /** Everything the widgets show, computed once per update. */
    class Data(context: Context, val now: LocalDateTime) {
        val settings = SettingsStore(context).load()
        val sessions = WorkStore(context).all()
        val active = sessions.activeSession(now.toEpochMillis())
        val week = computeWeek(sessions, settings, now)
        val month = computeMonth(sessions, settings, YearMonth.from(now), now)
        val totals = dailyTotals(sessions, now)
    }

    /** Builds the views for one widget type (also used by the tests to render previews). */
    fun build(
        context: Context, cls: Class<*>, data: Data, widthDp: Int, heightDp: Int,
        maxBitmapBytes: Long = bitmapBudget(context) / 4
    ): RemoteViews = when (cls) {
        CheckInWidget::class.java -> checkIn(context, data, widthDp, heightDp)
        WeekWidget::class.java -> week(context, data, widthDp, heightDp, maxBitmapBytes)
        MonthWidget::class.java -> month(context, data, widthDp, heightDp, maxBitmapBytes)
        TodayGoalWidget::class.java -> todayGoal(context, data, widthDp, heightDp, maxBitmapBytes)
        else -> entries(context, data, widthDp, heightDp)
    }.also { Look.widget(context, it) }

    private fun openApp(context: Context, page: Int): PendingIntent = PendingIntent.getActivity(
        context, 100 + page,
        Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_PAGE, page)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Text size (sp) that grows with the widget, within limits. */
    private fun scaled(value: Float, min: Float, max: Float) = value.coerceIn(min, max)

    private fun RemoteViews.textSp(id: Int, sp: Float) = setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, sp)

    private fun progress(worked: Long, target: Long) =
        if (target > 0) (worked * 1000 / target).toInt().coerceIn(0, 1000) else 0

    // ---------- Check in / out ----------

    private enum class CheckInLook { TINY, ROW, SMALL, SQUARE }

    private fun checkInLook(w: Int, h: Int) = when {
        h < 100 && w < 150 -> CheckInLook.TINY      // just the button
        h < 100 -> CheckInLook.ROW                  // one row: numbers left, button right
        w < 170 && h < 150 -> CheckInLook.SMALL     // small square: timer + short button
        h < 140 -> CheckInLook.ROW                  // wide and short
        w < 150 || h < 150 -> CheckInLook.SMALL     // narrow
        else -> CheckInLook.SQUARE
    }

    private fun checkIn(context: Context, d: Data, widthDp: Int, heightDp: Int): RemoteViews {
        val look = checkInLook(widthDp, heightDp)
        val v = RemoteViews(
            context.packageName,
            when (look) {
                CheckInLook.TINY -> R.layout.widget_checkin_tiny
                CheckInLook.ROW -> R.layout.widget_checkin_row
                CheckInLook.SMALL -> R.layout.widget_checkin_small
                CheckInLook.SQUARE -> R.layout.widget_checkin
            }
        )
        // The big number fills the space it has (about 4.3 sp per dp of width for "2:00:00")
        val big = when (look) {
            CheckInLook.TINY -> 14f
            CheckInLook.ROW -> {
                val pill = widthDp >= 280
                v.setViewVisibility(R.id.w_button, if (pill) View.VISIBLE else View.GONE)
                v.setViewVisibility(R.id.w_button_icon, if (pill) View.GONE else View.VISIBLE)
                v.setViewVisibility(R.id.w_status, if (heightDp >= 64) View.VISIBLE else View.GONE)
                v.setViewVisibility(R.id.w_today_label, if (heightDp >= 110 && widthDp >= 250) View.VISIBLE else View.GONE)
                val left = widthDp - 24 - 10 - (if (pill) 100 else 44)
                scaled(min(left / 4.4f, heightDp * 0.34f), 14f, 32f)
            }
            CheckInLook.SMALL -> scaled(min((widthDp - 20) / 4.4f, (heightDp - 20 - 42 - 6) * 0.6f), 14f, 30f)
            CheckInLook.SQUARE -> {
                val tall = heightDp >= 260
                v.setViewVisibility(R.id.w_extra, if (tall) View.VISIBLE else View.GONE)
                v.textSp(R.id.w_status, scaled(widthDp * 0.06f, 11f, 16f))
                v.textSp(R.id.w_today_label, scaled(widthDp * 0.055f, 11f, 15f))
                val free = heightDp - 28 - 18 - 8 - 22 - 52 - (if (tall) 32 else 0)
                scaled(min((widthDp - 28) / 4.2f, free * 0.72f), 20f, 76f)
            }
        }
        v.textSp(R.id.w_timer, big)
        v.textSp(R.id.w_today_big, big)
        v.setTextViewText(
            R.id.w_extra,
            context.getString(R.string.widget_week_line, formatDuration(d.week.workedMillis), formatDuration(d.week.targetMillis))
        )
        val toggle = Channels.action(context, WidgetActionReceiver.ACTION_TOGGLE, 1)
        v.setOnClickPendingIntent(R.id.w_button_icon, toggle)
        v.setOnClickPendingIntent(android.R.id.background, openApp(context, MainActivity.PAGE_MAIN))
        v.setOnClickPendingIntent(R.id.w_button, toggle)
        val active = d.active
        val start = active?.checkIn
        if (active != null && start != null) {
            v.setTextViewText(
                R.id.w_status,
                context.getString(R.string.widget_status_on, start.toLocalDateTime().format(DateTimeFormatter.ofPattern("HH:mm")))
            )
            // Chronometer counts up on its own: no updates needed while it ticks
            val base = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - start)
            v.setChronometer(R.id.w_timer, base, null, true)
            v.setViewVisibility(R.id.w_timer, View.VISIBLE)
            v.setViewVisibility(R.id.w_today_big, View.GONE)
            v.setTextViewText(R.id.w_button, context.getString(R.string.btn_check_out))
            v.setInt(R.id.w_button, "setBackgroundResource", R.drawable.bg_widget_btn_out)
            v.setImageViewResource(R.id.w_button_icon, R.drawable.ic_widget_logout)
            v.setInt(R.id.w_button_icon, "setBackgroundResource", R.drawable.bg_widget_circle_out)
            v.setContentDescription(R.id.w_button_icon, context.getString(R.string.btn_check_out))
        } else {
            v.setTextViewText(R.id.w_status, context.getString(R.string.widget_status_off))
            v.setChronometer(R.id.w_timer, SystemClock.elapsedRealtime(), null, false)
            v.setViewVisibility(R.id.w_timer, View.GONE)
            v.setViewVisibility(R.id.w_today_big, View.VISIBLE)
            v.setTextViewText(R.id.w_today_big, formatDuration(d.week.workedTodayMillis))
            v.setTextViewText(R.id.w_button, context.getString(R.string.btn_check_in))
            v.setInt(R.id.w_button, "setBackgroundResource", R.drawable.bg_widget_btn_in)
            v.setImageViewResource(R.id.w_button_icon, R.drawable.ic_widget_login)
            v.setInt(R.id.w_button_icon, "setBackgroundResource", R.drawable.bg_widget_circle_in)
            v.setContentDescription(R.id.w_button_icon, context.getString(R.string.btn_check_in))
        }
        val w = d.week
        v.setTextViewText(
            R.id.w_today_label,
            when {
                !w.isWorkDayToday -> context.getString(R.string.widget_today_off, formatDuration(w.workedTodayMillis))
                w.weekDoneBeforeToday -> context.getString(R.string.today_only, formatDuration(w.workedTodayMillis))
                else -> context.getString(R.string.widget_today_short, formatDuration(w.workedTodayMillis), formatDuration(w.todayTargetMillis))
            }
        )
        // Two bars (accent / green): RemoteViews can't recolour a progress bar on older Android
        val p = progress(w.workedTodayMillis, w.todayTargetMillis)
        v.setProgressBar(R.id.w_today_progress, 1000, p, false)
        v.setProgressBar(R.id.w_today_progress_done, 1000, p, false)
        v.setViewVisibility(R.id.w_today_progress, if (w.todayReached) View.GONE else View.VISIBLE)
        v.setViewVisibility(R.id.w_today_progress_done, if (w.todayReached) View.VISIBLE else View.GONE)
        return v
    }

    // ---------- Today's goal ----------

    private fun todayGoal(context: Context, d: Data, widthDp: Int, heightDp: Int, maxBytes: Long): RemoteViews {
        // short (or wide and short): the ring on the side; otherwise the ring in the middle
        val row = heightDp < 100 || (heightDp < 150 && widthDp >= heightDp * 1.6f)
        val v = RemoteViews(context.packageName, if (row) R.layout.widget_today_row else R.layout.widget_today)
        val w = d.week
        val goal = w.isWorkDayToday && w.todayTargetMillis > 0
        val hebrew = if (Durations.hebrew) 0.85f else 1f

        v.setTextViewText(R.id.w_goal_worked, formatDuration(w.workedTodayMillis))
        v.setTextViewText(R.id.w_goal_of, if (goal) context.getString(R.string.widget_today_of, formatDuration(w.todayTargetMillis))
            else context.getString(if (w.weekDoneBeforeToday) R.string.goal_done else R.string.day_off))
        // at work: the goal is reached at this time if work goes on without a break
        val reachedAt = if (d.active != null && goal && !w.todayReached) d.now.toEpochMillis() + w.todayLeftMillis else null
        v.setTextViewText(
            R.id.w_goal_status,
            when {
                !goal -> ""
                w.todayReached -> if (w.workedTodayMillis - w.todayTargetMillis >= 60_000)
                    context.getString(R.string.widget_today_extra, formatDuration(w.workedTodayMillis - w.todayTargetMillis))
                    else context.getString(R.string.today_goal_reached_line)
                reachedAt != null && (!row || widthDp >= 340) -> context.getString(R.string.widget_today_left_at, formatDurationUp(w.todayLeftMillis),
                    java.time.Instant.ofEpochMilli(reachedAt).atZone(java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm")))
                else -> context.getString(R.string.widget_today_left, formatDurationUp(w.todayLeftMillis))
            }
        )

        // sizes: the ring and the number inside it grow with the widget
        val showStatus = goal && if (row) heightDp >= 90 else heightDp >= 150
        val ringDp = if (row) heightDp - 20 else min(widthDp - 24, heightDp - 24 - 30 - 4 - (if (showStatus) 34 else 0))
        v.setViewVisibility(R.id.w_goal_status, if (showStatus) View.VISIBLE else View.GONE)
        if (row) {
            val narrow = widthDp < 200
            val tiny = widthDp < 160                      // no room for the ring: just the numbers
            v.setViewVisibility(R.id.w_goal_ring, if (tiny) View.GONE else View.VISIBLE)
            val textRoom = widthDp - 20 - (if (tiny) 0 else heightDp - 20 + 10) - (if (widthDp >= 220) 48 else 0)
            v.textSp(R.id.w_goal_worked, hebrew * scaled(min(heightDp * 0.22f, textRoom / 3.6f), 12f, 24f))
            v.setViewVisibility(R.id.w_goal_title, if (heightDp >= 80 && !narrow) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.w_button_icon, if (widthDp >= 220) View.VISIBLE else View.GONE)
        } else {
            v.textSp(R.id.w_goal_worked, hebrew * scaled(ringDp * 0.19f, 11f, 34f))
            v.textSp(R.id.w_goal_of, scaled(ringDp * 0.085f, 10f, 15f))
            v.setViewVisibility(R.id.w_goal_of, if (ringDp < 70) View.GONE else View.VISIBLE)   // inside a small ring: just the hours
            v.textSp(R.id.w_goal_status, scaled(widthDp * 0.07f, 11f, 15f))
        }
        val ring = GoalRingView(Look.themed(context)).apply {
            layoutDirection = context.resources.configuration.layoutDirection
            setProgress(w.workedTodayMillis, if (goal) w.todayTargetMillis else 0L)
        }
        val side = max(40, ringDp)
        v.setImageViewBitmap(R.id.w_goal_ring, render(context, ring, side, side, maxBytes))
        v.setContentDescription(
            R.id.w_goal_ring,
            if (goal) context.getString(R.string.widget_today_short, formatDuration(w.workedTodayMillis), formatDuration(w.todayTargetMillis))
            else context.getString(R.string.widget_today_off, formatDuration(w.workedTodayMillis))
        )

        val toggle = Channels.action(context, WidgetActionReceiver.ACTION_TOGGLE, 1)
        v.setOnClickPendingIntent(R.id.w_button_icon, toggle)
        v.setOnClickPendingIntent(android.R.id.background, openApp(context, MainActivity.PAGE_MAIN))
        if (d.active != null) {
            v.setImageViewResource(R.id.w_button_icon, R.drawable.ic_widget_logout)
            v.setInt(R.id.w_button_icon, "setBackgroundResource", R.drawable.bg_widget_circle_out)
            v.setContentDescription(R.id.w_button_icon, context.getString(R.string.btn_check_out))
        } else {
            v.setImageViewResource(R.id.w_button_icon, R.drawable.ic_widget_login)
            v.setInt(R.id.w_button_icon, "setBackgroundResource", R.drawable.bg_widget_circle_in)
            v.setContentDescription(R.id.w_button_icon, context.getString(R.string.btn_check_in))
        }
        return v
    }

    // ---------- This week ----------

    private fun week(context: Context, d: Data, widthDp: Int, heightDp: Int, maxBytes: Long): RemoteViews {
        val tall = widthDp >= 150 && heightDp >= 220        // chart below the numbers
        val compact = !tall && (widthDp < 230 || heightDp < 140)   // no room for a readable chart
        val v = RemoteViews(
            context.packageName,
            when {
                compact -> R.layout.widget_week_compact
                tall -> R.layout.widget_week_tall
                else -> R.layout.widget_week
            }
        )
        v.setViewVisibility(R.id.w_week_range, if (widthDp >= 200) View.VISIBLE else View.GONE)
        if (widthDp < 230) {
            v.textSp(R.id.w_week_target, 12f)
            v.textSp(R.id.w_week_today, 12f)
        }
        val longUnits = if (Durations.hebrew) 0.82f else 1f      // "12 ש׳ 45 ד׳" is wider than "12h 45m"
        v.textSp(
            R.id.w_week_worked,
            longUnits * when {
                compact -> scaled(min(widthDp * 0.14f, heightDp * 0.2f), 18f, 30f)
                tall -> scaled(widthDp * 0.09f, 22f, 40f)
                else -> scaled(heightDp * 0.17f, 20f, 30f)
            }
        )
        if (compact) v.setViewVisibility(R.id.w_week_today, if (heightDp >= 125) View.VISIBLE else View.GONE)
        v.setOnClickPendingIntent(android.R.id.background, openApp(context, MainActivity.PAGE_WEEK))
        v.setTextViewText(R.id.w_week_title, context.getString(R.string.week_title))
        val w = d.week
        val fmt = DateTimeFormatter.ofPattern("d MMM", context.appLocale())
        v.setTextViewText(
            R.id.w_week_range,
            if (w.weekStart == w.weekEnd) w.weekStart.format(fmt) else "${w.weekStart.format(fmt)} – ${w.weekEnd.format(fmt)}"
        )
        v.setTextViewText(R.id.w_week_worked, formatDuration(w.workedMillis))
        v.setTextViewText(R.id.w_week_target, context.getString(R.string.week_of_target, formatDuration(w.targetMillis)))
        v.setProgressBar(R.id.w_week_progress, 1000, progress(w.workedMillis, w.targetMillis), false)
        v.setTextViewText(
            R.id.w_week_today,
            when {
                !w.isWorkDayToday -> context.getString(R.string.day_off)
                w.weekDoneBeforeToday -> context.getString(R.string.week_goal_reached_line)
                w.todayReached -> context.getString(R.string.widget_week_today_done, formatDuration(w.todayTargetMillis))
                else -> context.getString(R.string.widget_week_today, formatDuration(w.todayTargetMillis), formatDurationUp(w.todayLeftMillis))
            }
        )
        // Bars per day, drawn by the same view the app uses
        val today = d.now.toLocalDate()
        val start = today.with(TemporalAdjusters.previousOrSame(d.settings.weekStart))
        val workDays = d.settings.workDays.toSet()
        val days = (0..6L).map { i ->
            val day = start.plusDays(i)
            WeekBarsView.Day(
                label = dayLabel(day.dayOfWeek, context.appLocale(), narrow = true),
                millis = d.totals[day] ?: 0L,
                isWorkDay = day.dayOfWeek in workDays,
                isToday = day == today,
                inThisMonth = day.month == today.month,
                isFuture = day.isAfter(today)
            )
        }
        if (!compact) {
            val chart = WeekBarsView(Look.themed(context)).apply { setData(days, d.settings.dailyShareMillis) }
            val (chartW, chartH) = if (tall) {
                (widthDp - 32) to (heightDp - 32 - 118)       // below header, numbers, bar and today line
            } else {
                ((widthDp - 28 - 12) * 1.1f / 2.1f).toInt() to (heightDp - 28 - 26)
            }
            // a chart taller than ~260dp only looks stretched: fitCenter keeps it in the middle
            v.setImageViewBitmap(R.id.w_week_bars, render(context, chart, chartW, min(chartH, 330), maxBytes))
        }
        return v
    }

    // ---------- Month ----------

    private fun month(context: Context, d: Data, widthDp: Int, heightDp: Int, maxBytes: Long): RemoteViews {
        val withCalendar = heightDp >= 220 && widthDp >= 200      // otherwise the calendar would be too small to read
        val v = RemoteViews(context.packageName, if (withCalendar) R.layout.widget_month else R.layout.widget_month_compact)
        v.setInt(R.id.w_month_summary, "setMaxLines", if (heightDp < 120) 1 else 2)
        v.textSp(R.id.w_month_percent, scaled(widthDp * 0.065f, 16f, 28f))
        v.setOnClickPendingIntent(android.R.id.background, openApp(context, MainActivity.PAGE_MONTH))
        val m = d.month
        val locale = context.appLocale()
        v.setTextViewText(
            R.id.w_month_title,
            m.month.atDay(1).format(DateTimeFormatter.ofPattern(if (widthDp < 200) "LLL" else "LLLL yyyy", locale))
                .replaceFirstChar { it.titlecase(locale) }
        )
        v.setTextViewText(
            R.id.w_month_percent,
            context.getString(R.string.percent, if (m.targetMillis > 0) (m.workedMillis * 100 / m.targetMillis).toInt() else 0)
        )
        v.setProgressBar(R.id.w_month_progress, 1000, progress(m.workedMillis, m.targetMillis), false)
        val summary = d.sessions.filter { YearMonth.from(it.time.toLocalDate()) == m.month }.summarize()
        v.setTextViewText(
            R.id.w_month_summary,
            if (widthDp < 230) context.getString(R.string.widget_month_short, formatDuration(summary.totalMillis), formatDuration(m.targetMillis))
            else context.resources.getQuantityString(
                R.plurals.widget_month_summary, summary.workDays,
                summary.workDays, formatDuration(summary.totalMillis), formatDuration(m.targetMillis)
            )
        )
        if (withCalendar) {
            val map = MonthHeatmapView(Look.themed(context)).apply {
                setData(
                    m.month, d.settings.weekStart, d.settings.workDays.toSet(),
                    d.totals.filterKeys { YearMonth.from(it) == m.month },
                    d.settings.dailyShareMillis, d.now.toLocalDate()
                )
            }
            // the calendar never needs more than 7 x 48dp cells: anything bigger is just empty space
            v.setImageViewBitmap(R.id.w_month_heatmap, render(context, map, min(widthDp - 28, 340), min(heightDp - 28 - 66, 330), maxBytes))
        }
        return v
    }

    // ---------- Today's entries ----------

    private fun entries(context: Context, d: Data, widthDp: Int, heightDp: Int): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_entries)
        v.setOnClickPendingIntent(android.R.id.background, openApp(context, MainActivity.PAGE_ENTRIES))
        val today = d.now.toLocalDate()
        val nowMillis = d.now.toEpochMillis()
        val list = d.sessions.filter { it.time.toLocalDate() == today }.sortedBy { it.time }
        val time = DateTimeFormatter.ofPattern("HH:mm")
        val title = if (widthDp < 230) context.getString(R.string.widget_entries_title)
        else context.getString(R.string.widget_entries_title) + " · " +
            today.format(DateTimeFormatter.ofPattern("EEE d MMM", context.appLocale()))
        v.setTextViewText(R.id.w_entries_title, title)
        v.setTextViewText(R.id.w_entries_total, formatDuration(d.totals[today] ?: 0L))

        // Lines of ~22dp below the title; "+ N more" (16dp) only when there is room for it
        val room = heightDp - 28 - 26
        val fitAll = (room / 22).coerceIn(1, 12)
        val withMore = ((room - 16) / 22).coerceAtMost(12)
        val showMore = list.size > fitAll && withMore >= 1
        val maxLines = when {
            list.size <= fitAll -> fitAll
            showMore -> withMore
            else -> 1                       // tiny widget: one line, the title already shows the total
        }
        v.setInt(R.id.w_entries_list, "setMaxLines", maxLines)
        v.textSp(R.id.w_entries_list, if (widthDp < 220) 12f else 14f)
        val missing = context.getString(R.string.time_missing)
        val lines = list.take(maxLines).map { s ->
            val inT = s.checkIn?.toLocalDateTime()?.format(time) ?: missing
            val outT = when {
                s.checkOut != null -> s.checkOut.toLocalDateTime().format(time)
                s.isActive(nowMillis) -> context.getString(R.string.session_now)
                else -> missing
            }
            val dur = if (s.isComplete || s.isActive(nowMillis)) formatDuration(s.duration(nowMillis))
            else context.getString(R.string.no_value)
            if (widthDp < 200) context.getString(R.string.session_range, inT, outT)   // narrow: times only
            else "${context.getString(R.string.session_range, inT, outT)}   $dur"
        }
        v.setTextViewText(
            R.id.w_entries_list,
            if (lines.isEmpty()) context.getString(R.string.widget_entries_empty) else lines.joinToString("\n")
        )
        val extra = list.size - maxLines
        if (extra > 0 && showMore) {
            v.setViewVisibility(R.id.w_entries_more, View.VISIBLE)
            v.setTextViewText(R.id.w_entries_more, context.resources.getQuantityString(R.plurals.widget_entries_more, extra, extra))
        } else {
            v.setViewVisibility(R.id.w_entries_more, View.GONE)
        }
        return v
    }

    // ---------- helpers ----------

    /** The widget's size in dp (portrait width, landscape height), with sensible defaults. */
    private fun sizeDp(options: Bundle?, cls: Class<*>): Pair<Int, Int> {
        val defaults = when (cls) {
            CheckInWidget::class.java, TodayGoalWidget::class.java -> 170 to 170
            MonthWidget::class.java -> 340 to 250
            else -> 340 to 170
        }
        val w = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0
        val h = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) ?: 0
        return (if (w > 0) w else defaults.first) to (if (h > 0) h else defaults.second)
    }

    /**
     * Android limits the memory of a widget's pictures to 6 bytes per screen pixel, all sizes
     * together (from Android 17 an update over the limit is rejected). Stay well under it.
     */
    fun bitmapBudget(context: Context): Long {
        val dm = context.resources.displayMetrics
        return (6L * dm.widthPixels * dm.heightPixels * 6 / 10).coerceAtLeast(400_000L)
    }

    /** Draws a chart view into a bitmap for an ImageView in the widget, within [maxBytes]. */
    fun render(context: Context, view: View, widthDp: Int, heightDp: Int, maxBytes: Long = Long.MAX_VALUE): Bitmap {
        // Keep bitmaps small (widgets have a memory budget): cap the size and the pixel density
        val wDp = max(60, min(widthDp, 420))
        val hDp = max(50, min(heightDp, 330))
        var density = min(context.resources.displayMetrics.density, 2.5f)
        val bytes = wDp * density * hDp * density * 4
        if (bytes > maxBytes) density *= kotlin.math.sqrt(maxBytes / bytes)   // a little softer, never rejected
        val w = (wDp * density).toInt().coerceAtLeast(1)
        val h = (hDp * density).toInt().coerceAtLeast(1)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        val bitmap = createBitmap(w, h)
        view.draw(Canvas(bitmap))
        return bitmap
    }
}
