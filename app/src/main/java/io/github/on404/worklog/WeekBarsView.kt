package io.github.on404.worklog

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import kotlin.math.max
import kotlin.math.min

/**
 * Seven columns, one per day of the week: hours worked, with a dashed line at the daily goal.
 * Today is highlighted; days off and days outside this month are drawn faintly.
 */
class WeekBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Day(
        val label: String,
        val millis: Long,
        val isWorkDay: Boolean,
        val isToday: Boolean,
        val inThisMonth: Boolean,
        val isFuture: Boolean
    )

    private var days: List<Day> = emptyList()
    private var goalMillis = 0L

    fun setData(days: List<Day>, dailyGoalMillis: Long) {
        this.days = days
        this.goalMillis = dailyGoalMillis
        contentDescription = days.joinToString { "${it.label} ${formatDuration(it.millis)}" }
        invalidate()
    }

    private val density = resources.displayMetrics.density
    private val accent = ContextCompat.getColor(context, R.color.accent_text)
    private val done = ContextCompat.getColor(context, R.color.check_in)
    private val track = ContextCompat.getColor(context, R.color.ring_track)
    private val secondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val primaryText = ContextCompat.getColor(context, R.color.text_primary)

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val goalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = secondary
        alpha = 140
        pathEffect = DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
        typeface = ResourcesCompat.getFont(context, R.font.manrope_semibold)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
        typeface = ResourcesCompat.getFont(context, R.font.manrope_bold)
        fontFeatureSettings = "tnum"
    }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = resolveSize((150 * density).toInt(), heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (days.isEmpty()) return
        val labelH = 22f * density
        val valueH = 18f * density
        val top = valueH
        val bottom = height - labelH
        val chartH = max(1f, bottom - top)
        val slot = width / days.size.toFloat()
        val barW = min(slot * 0.52f, 30f * density)
        val maxMillis = max(days.maxOf { it.millis }, (goalMillis * 1.15).toLong()).coerceAtLeast(1)

        val rtl = context.isRtl()            // Hebrew: the week runs right to left
        days.forEachIndexed { i, d ->
            val cx = if (rtl) width - (slot * i + slot / 2f) else slot * i + slot / 2f
            // background track
            rect.set(cx - barW / 2, top, cx + barW / 2, bottom)
            barPaint.color = track
            barPaint.alpha = if (d.isWorkDay && d.inThisMonth) 255 else 110
            canvas.drawRoundRect(rect, barW / 2, barW / 2, barPaint)
            // worked
            if (d.millis > 0) {
                val h = max(barW, chartH * d.millis / maxMillis)
                rect.set(cx - barW / 2, bottom - h, cx + barW / 2, bottom)
                barPaint.color = if (goalMillis > 0 && d.millis >= goalMillis) done else accent
                barPaint.alpha = if (d.inThisMonth) 255 else 120
                canvas.drawRoundRect(rect, barW / 2, barW / 2, barPaint)
                // hour labels only when there is room for them (small widgets skip them)
                if (slot >= 30f * density && chartH >= 70f * density) {
                    valuePaint.color = primaryText
                    valuePaint.alpha = if (d.inThisMonth) 255 else 140
                    canvas.drawText(shortHours(d.millis), cx, bottom - h - 5f * density, valuePaint)
                }
            }
            // day label
            labelPaint.color = if (d.isToday) accent else secondary
            labelPaint.alpha = if (d.inThisMonth) 255 else 120
            labelPaint.isFakeBoldText = d.isToday
            canvas.drawText(d.label, cx, height - 6f * density, labelPaint)
        }
        // daily goal line
        if (goalMillis > 0) {
            val y = bottom - chartH * goalMillis / maxMillis
            canvas.drawLine(0f, y, width.toFloat(), y, goalPaint)
        }
    }

    /** e.g. 8h 24m -> "8:24" */
    private fun shortHours(millis: Long): String {
        val m = millis / 60_000
        return String.format(java.util.Locale.US, "%d:%02d", m / 60, m % 60)
    }
}
