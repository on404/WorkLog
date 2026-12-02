package io.github.on404.worklog

import android.animation.ArgbEvaluator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat

/**
 * Page dots under the pages. The current dot is a pill that flows into the next dot
 * while you swipe. Tap a dot to jump to that page.
 */
class PageIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var count: Int = 4
        set(value) {
            field = value
            requestLayout()
        }

    /** Called with the page index when a dot is tapped. */
    var onDotTapped: ((Int) -> Unit)? = null

    private var position = 0
    private var offset = 0f

    private val density = resources.displayMetrics.density
    private val dot = 8f * density
    private val pill = 26f * density
    private val gap = 9f * density
    private val activeColor = ContextCompat.getColor(context, R.color.accent_text)
    private val idleColor = (ContextCompat.getColor(context, R.color.text_secondary) and 0x00FFFFFF) or 0x66000000
    private val evaluator = ArgbEvaluator()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** From ViewPager2.OnPageChangeCallback.onPageScrolled. */
    fun onPageScrolled(position: Int, offset: Float) {
        this.position = position
        this.offset = offset
        invalidate()
    }

    private val isRtl get() = layoutDirection == LAYOUT_DIRECTION_RTL

    private fun contentWidth() = count * dot + (count - 1) * gap + (pill - dot)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (contentWidth() + paddingLeft + paddingRight).toInt()
        val h = (dot + paddingTop + paddingBottom).toInt()
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        var x = paddingLeft + (width - paddingLeft - paddingRight - contentWidth()) / 2f
        val top = paddingTop + (height - paddingTop - paddingBottom - dot) / 2f
        for (i in 0 until count) {
            val weight = when (i) {
                position -> 1f - offset
                position + 1 -> offset
                else -> 0f
            }
            val w = dot + (pill - dot) * weight
            // right to left (Hebrew): the first page's dot is on the right
            if (isRtl) rect.set(width - x - w, top, width - x, top + dot) else rect.set(x, top, x + w, top + dot)
            paint.color = evaluator.evaluate(weight, idleColor, activeColor) as Int
            canvas.drawRoundRect(rect, dot / 2f, dot / 2f, paint)
            x += w + gap
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val start = paddingLeft + (width - paddingLeft - paddingRight - contentWidth()) / 2f
            val slot = contentWidth() / count
            val touchX = if (isRtl) width - event.x else event.x
            val index = ((touchX - start) / slot).toInt().coerceIn(0, count - 1)
            onDotTapped?.invoke(index)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
