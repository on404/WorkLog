package io.github.on404.worklog

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.min

/** A ring that fills as today's goal is reached (green when done). Drawn into the Today's goal widget. */
class GoalRingView(context: Context) : View(context) {
    private val accent = Look.accent(context)
    private val done = ContextCompat.getColor(context, R.color.check_in)
    private val track = Look.color(context, R.attr.wlTrack, R.color.ring_track)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val rect = RectF()
    private var fraction = 0f
    private var reached = false

    fun setProgress(worked: Long, target: Long) {
        fraction = if (target > 0) (worked.toFloat() / target).coerceIn(0f, 1f) else 0f
        reached = target > 0 && worked >= target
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
    }
}
