package io.github.on404.worklog

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.min

/** A ring that fills as today's goal is reached (green when done). On the main page and in the Today's goal widget. */
class GoalRingView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val accent = Look.accent(context)
    private val done = ContextCompat.getColor(context, R.color.check_in)
    private val track = Look.color(context, R.attr.wlTrack, R.color.ring_track)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val rect = RectF()
    private var fraction = 0f
    private var reached = false
    private var label = ""
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = ContextCompat.getColor(context, R.color.text_primary)
    }

    /** [label] is drawn in the middle (e.g. "52%"); "" for none. */
    fun setProgress(worked: Long, target: Long, label: String = "") {
        val f = if (target > 0) (worked.toFloat() / target).coerceIn(0f, 1f) else 0f
        val r = target > 0 && worked >= target
        if (f == fraction && r == reached && label == this.label) return     // called every second: draw only on change
        fraction = f
        reached = r
        this.label = label
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val stroke = size * 0.11f
        paint.strokeWidth = stroke
        val r = (size - stroke) / 2f
        val cx = width / 2f
        val cy = height / 2f
        rect.set(cx - r, cy - r, cx + r, cy + r)
        paint.color = track
        canvas.drawOval(rect, paint)
        if (fraction > 0f) {
            paint.color = if (reached) done else accent
            // clockwise from the top; mirrored for right-to-left languages
            val sweep = 360f * fraction
            if (layoutDirection == LAYOUT_DIRECTION_RTL) canvas.drawArc(rect, -90f, -sweep, false, paint)
            else canvas.drawArc(rect, -90f, sweep, false, paint)
        }
        if (label.isNotEmpty()) {
            text.textSize = size * 0.22f
            canvas.drawText(label, cx, cy - (text.descent() + text.ascent()) / 2, text)
        }
    }
}
