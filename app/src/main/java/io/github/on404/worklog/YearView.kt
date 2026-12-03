package io.github.on404.worklog

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

/** Twelve bars: hours in each month of a year. */
class YearBarsView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val accent = Look.accent(context)
    private val track = Look.color(context, R.attr.wlTrack, R.color.ring_track)
    private val secondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 11 * resources.displayMetrics.scaledDensity; color = secondary }
    private val rect = RectF()
    private var values = LongArray(12)
    private var current = -1
    private var labels = Array(12) { "" }

    fun setData(hours: LongArray, currentMonth: Int, locale: java.util.Locale) {
        values = hours
        current = currentMonth
        labels = Array(12) { Month.of(it + 1).getDisplayName(TextStyle.NARROW_STANDALONE, locale) }
        contentDescription = (0 until 12).joinToString(", ") { "${Month.of(it + 1).getDisplayName(TextStyle.FULL_STANDALONE, locale)} ${formatDuration(values[it])}" }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (150 * density).toInt())

    override fun onDraw(canvas: Canvas) {
        val labelH = 18 * density
        val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L)
        val slot = width / 12f
        val w = slot * 0.6f
        val top = 4 * density
        val bottom = height - labelH
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        for (i in 0 until 12) {
            val cx = if (rtl) width - (i + 0.5f) * slot else (i + 0.5f) * slot
            rect.set(cx - w / 2, top, cx + w / 2, bottom)
            bar.color = track
            canvas.drawRoundRect(rect, w / 2, w / 2, bar)
            if (values[i] > 0) {
                val h = (bottom - top) * values[i] / max
                rect.set(cx - w / 2, bottom - h.coerceAtLeast(w), cx + w / 2, bottom)
                bar.color = if (i == current) accent else (accent and 0x00FFFFFF) or 0x99000000.toInt()
                canvas.drawRoundRect(rect, w / 2, w / 2, bar)
            }
            canvas.drawText(labels[i], cx, height - 4 * density, label)
        }
    }
}

/** The year at a glance: hours by month, totals, averages, the longest day, overtime and days off. */
class YearSheet(private val activity: AppCompatActivity) {
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    fun show(year: Int = LocalDate.now().year) {
        val sheet = BottomSheetDialog(activity)
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(24)) }
        val title = TextView(activity, null, 0, R.style.WorkLog_PageTitle).apply { textSize = 24f }
        val prev = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_chevron_left); background = ContextCompat.getDrawable(activity, R.drawable.bg_chip)
            contentDescription = activity.getString(R.string.prev_year)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        }
        val next = ImageButton(activity).apply {
            setImageResource(R.drawable.ic_chevron_right); background = ContextCompat.getDrawable(activity, R.drawable.bg_chip)
            contentDescription = activity.getString(R.string.next_year)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) }
        }
        box.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(prev); addView(next)
        })
        val bars = YearBarsView(activity).apply { setPadding(0, dp(12), 0, 0) }
        box.addView(bars)
        val stats = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, 0) }
        box.addView(stats)
        var shown = year
        fun render() {
            title.text = shown.toString()
            next.isEnabled = shown < LocalDate.now().year
            next.alpha = if (next.isEnabled) 1f else 0.35f
            stats.removeAllViews()
            fill(shown, bars, stats)
        }
        prev.setOnClickListener { shown--; render() }
        next.setOnClickListener { shown++; render() }
        render()
        sheet.setContentView(android.widget.ScrollView(activity).apply { addView(box) })
        sheet.show()
    }

    private fun fill(year: Int, bars: YearBarsView, stats: LinearLayout) {
        val locale = activity.appLocale()
        val now = System.currentTimeMillis()
        val settings = SettingsStore(activity).load()
        val profile = SettingsStore(activity).profile
        val sessions = WorkStore(activity).all()
        val days = dailyTotals(sessions, java.time.LocalDateTime.now()).filterKeys { it.year == year }.filterValues { it > 0 }
        val months = LongArray(12) { m -> days.filterKeys { it.monthValue == m + 1 }.values.sum() }
        val today = LocalDate.now()
        bars.setData(months, if (year == today.year) today.monthValue - 1 else -1, locale)
        fun line(text: String, strong: Boolean = false) = stats.addView(TextView(activity).apply {
            this.text = text
            textSize = if (strong) 17f else 15f
            setPadding(0, dp(4), 0, dp(4))
            setTextColor(if (strong) Look.accent(activity) else ContextCompat.getColor(activity, R.color.text_primary))
        })
        val total = months.sum()
        if (total == 0L) {
            line(activity.getString(R.string.year_empty))
            return
        }
        line(activity.getString(R.string.year_total, formatDuration(total)), strong = true)
        line(activity.getString(R.string.year_days, days.size))
        line(activity.getString(R.string.year_average, formatDuration(total / days.size.coerceAtLeast(1))))
        days.maxByOrNull { it.value }?.let { (d, ms) ->
            line(activity.getString(R.string.year_longest, d.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)), formatDuration(ms)))
        }
        val lastMonth = if (year == today.year) today.monthValue else 12
        val pay = (1..lastMonth).map { PayCalc.forMonth(sessions, settings, profile, YearMonth.of(year, it), now) }
        val overtime = pay.sumOf { it.overtimeMs }
        if (overtime > 0) line(activity.getString(R.string.year_overtime, formatDuration(overtime)))
        if (profile.hourlyRate > 0 || profile.jobs.any { it.hourlyRate > 0 })
            line(activity.getString(R.string.year_pay, Money.format(Math.round(pay.sumOf { it.pay }).toDouble(), locale)))
        val off = settings.daysOff.filterKeys { it.year == year }.values
        val vac = off.count { it == DayOff.VACATION }
        val sick = off.count { it == DayOff.SICK }
        if (vac + sick > 0) line(activity.getString(R.string.year_off, vac, sick))
    }
}
