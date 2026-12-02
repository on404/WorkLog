package io.github.on404.worklog

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.annotation.SuppressLint
import android.graphics.DashPathEffect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.min

/**
 * A month calendar where each day is coloured by the hours worked
 * (stronger = closer to the daily goal; green = goal reached). Today has a ring;
 * vacation, sick and holiday days have a dashed outline. Tap a day for its actions.
 */
class MonthHeatmapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var month: YearMonth = YearMonth.now()
    private var weekStart: DayOfWeek = DayOfWeek.MONDAY
    private var workDays: Set<DayOfWeek> = emptySet()
    private var hours: Map<LocalDate, Long> = emptyMap()
    private var goalMillis = 0L
    private var today: LocalDate = LocalDate.now()
    private var daysOff: Map<LocalDate, DayOff> = emptyMap()
    /** A day was tapped. */
    var onDayTapped: ((LocalDate) -> Unit)? = null

    fun setData(
        month: YearMonth, weekStart: DayOfWeek, workDays: Set<DayOfWeek>,
        hours: Map<LocalDate, Long>, dailyGoalMillis: Long, today: LocalDate,
        daysOff: Map<LocalDate, DayOff> = emptyMap()
    ) {
        this.daysOff = daysOff
        this.month = month
        this.weekStart = weekStart
        this.workDays = workDays
        this.hours = hours
        this.goalMillis = dailyGoalMillis
        this.today = today
        contentDescription = hours.entries.sortedBy { it.key }
            .joinToString { "${it.key.dayOfMonth}: ${formatDuration(it.value)}" }
        requestLayout()
        invalidate()
    }

    private val density = resources.displayMetrics.density
    private val accent = ContextCompat.getColor(context, R.color.accent_text)
    private val done = ContextCompat.getColor(context, R.color.check_in)
    private val empty = ContextCompat.getColor(context, R.color.heat_empty)
    private val bg = ContextCompat.getColor(context, R.color.bg)
    private val primaryText = ContextCompat.getColor(context, R.color.text_primary)
    private val secondary = ContextCompat.getColor(context, R.color.text_secondary)

    private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = accent
    }
    private val dayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
        fontFeatureSettings = "tnum"
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
        color = secondary
        typeface = ResourcesCompat.getFont(context, R.font.manrope_semibold)
    }
    private val offPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = secondary
        pathEffect = DashPathEffect(floatArrayOf(4f * density, 3f * density), 0f)
    }
    private val rect = RectF()

    /** Where the grid was drawn, for taps. */
    private var gridLeft = 0f
    private var gridTop = 0f
    private var cellSize = 0f

    @SuppressLint("ClickableViewAccessibility")  // performClick is called on a tap
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (onDayTapped == null || cellSize <= 0f) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val cx = ((e.x - gridLeft) / cellSize).toInt()
                val r = ((e.y - gridTop) / cellSize).toInt()
                if (e.x < gridLeft || e.y < gridTop || cx !in 0..6 || r !in 0 until rows()) return true
                val c = if (context.isRtl()) 6 - cx else cx
                val lead = (month.atDay(1).dayOfWeek.value - weekStart.value + 7) % 7
                val d = r * 7 + c - lead + 1
                if (d in 1..month.lengthOfMonth()) {
                    performClick()
                    onDayTapped?.invoke(month.atDay(d))
                }
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun rows(): Int {
        val lead = (month.atDay(1).dayOfWeek.value - weekStart.value + 7) % 7
        return (lead + month.lengthOfMonth() + 6) / 7
    }

    private val headerH get() = 20f * density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val wanted = (headerH + rows() * min(w / 7f, 44f * density)).toInt()
        setMeasuredDimension(w, resolveSize(wanted, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rows = rows()
        val cell = min(min(width / 7f, (height - headerH) / rows), 48f * density)
        val gridW = cell * 7
        val left = (width - gridW) / 2f
        val top = headerH + ((height - headerH) - cell * rows) / 2f
        gridLeft = left
        gridTop = top
        cellSize = cell
        val gap = 3f * density
        val radius = cell * 0.28f
        dayPaint.textSize = min(13f * density, cell * 0.36f)

        // Hebrew: the calendar runs right to left
        val rtl = context.isRtl()
        fun col(c: Int) = if (rtl) 6 - c else c

        // weekday letters
        val locale = context.appLocale()
        for (c in 0 until 7) {
            val dow = weekStart.plus(c.toLong())
            val label = dayLabel(dow, locale, narrow = true)
            canvas.drawText(label, left + cell * col(c) + cell / 2, headerH - 6f * density, headPaint)
        }

        val lead = (month.atDay(1).dayOfWeek.value - weekStart.value + 7) % 7
        for (d in 1..month.lengthOfMonth()) {
            val index = lead + d - 1
            val r = index / 7
            val c = index % 7
            val date = month.atDay(d)
            val x = left + col(c) * cell
            val y = top + r * cell
            rect.set(x + gap, y + gap, x + cell - gap, y + cell - gap)

            val worked = hours[date] ?: 0L
            val off = daysOff[date]
            val isWork = date.dayOfWeek in workDays && off == null
            val color = when {
                worked <= 0 -> if (isWork) empty else ColorUtils.blendARGB(empty, bg, 0.55f)
                goalMillis > 0 && worked >= goalMillis -> done
                else -> {
                    val f = if (goalMillis > 0) (worked.toFloat() / goalMillis).coerceIn(0.15f, 1f) else 0.6f
                    ColorUtils.blendARGB(empty, accent, 0.25f + 0.65f * f)
                }
            }
            cellPaint.color = color
            canvas.drawRoundRect(rect, radius, radius, cellPaint)
            if (off != null && worked <= 0) canvas.drawRoundRect(rect, radius, radius, offPaint)
            if (date == today) canvas.drawRoundRect(rect, radius, radius, ringPaint)

            val strong = worked > 0 && (goalMillis <= 0 || worked.toFloat() / goalMillis > 0.45f)
            dayPaint.color = if (strong) android.graphics.Color.WHITE else if (isWork) primaryText else secondary
            dayPaint.alpha = if (date.isAfter(today)) 120 else 255
            val ty = rect.centerY() - (dayPaint.descent() + dayPaint.ascent()) / 2
            canvas.drawText(d.toString(), rect.centerX(), ty, dayPaint)
        }
    }
}
