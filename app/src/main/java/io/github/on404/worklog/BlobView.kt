package io.github.on404.worklog

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Two soft, slowly morphing blobs drawn behind the big check-in / check-out button.
 * Calm while you are off work, a little livelier while you are checked in.
 * Respects the system "remove animations" setting (then the blob simply stays still).
 */
class BlobView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Blob colour (the button colour). */
    var color: Int = Color.GRAY
        set(value) {
            field = value
            invalidate()
        }

    /** Livelier movement while checked in. */
    var lively: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            animator.duration = if (value) LIVELY_MS else CALM_MS
        }

    /** Radius of the button in the middle, so the blob hugs it. */
    var coreRadius: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    private var phase = 0f
    private var pulse = -1f   // 0..1 while a pulse ring is expanding, -1 when idle
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 700
        addUpdateListener {
            pulse = it.animatedValue as Float
            invalidate()
        }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                pulse = -1f
                invalidate()
            }
        })
    }

    /** A ring that ripples out from the button: played on check in / check out. */
    fun pulse() {
        if (!animationsOn()) return
        pulseAnimator.cancel()
        pulseAnimator.start()
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val xs = FloatArray(POINTS)
    private val ys = FloatArray(POINTS)

    private val animator = ValueAnimator.ofFloat(0f, (2 * PI).toFloat()).apply {
        duration = CALM_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            // The slow wobble looks the same at 30 frames a second: draw at most that often
            // (half the work on a 60 Hz screen, a quarter on 120 Hz).
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastFrame >= FRAME_MS) {
                lastFrame = now
                invalidate()
            }
        }
    }
    private var lastFrame = 0L

    /** True while another page is shown: the main page stays loaded off screen, but needn't move. */
    var offScreen: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            startIfAllowed()
        }

    private fun startIfAllowed() {
        // Off when the user (or a test run) turned animations off, or Battery Saver is on.
        if (animationsOn() && !offScreen && !BatteryCheck.isPowerSaveOn(context) && windowVisibility == VISIBLE) {
            if (!animator.isStarted) animator.start()
        } else {
            animator.cancel()
        }
    }

    /** Battery Saver switched on or off while the app is open. */
    private val powerSaveReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) = startIfAllowed()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        androidx.core.content.ContextCompat.registerReceiver(
            context, powerSaveReceiver,
            android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        startIfAllowed()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        pulseAnimator.cancel()
        try {
            context.unregisterReceiver(powerSaveReceiver)
        } catch (e: IllegalArgumentException) {
            // was not registered
        }
        super.onDetachedFromWindow()
    }

    /** App in the background (all Android versions): no drawing at all. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startIfAllowed() else animator.cancel()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) startIfAllowed() else animator.cancel()     // e.g. swiped to another page
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val room = min(width, height) / 2f
        if (room <= 0f) return
        val base = if (coreRadius > 0f) min(coreRadius * 1.28f, room / 1.15f) else room * 0.75f
        // outer, fainter blob
        drawBlob(canvas, cx, cy, base * 1.13f, 0.075f, 38, phase, 1.7f)
        // inner blob
        drawBlob(canvas, cx, cy, base, 0.06f, 64, -phase, 0.4f)
        // pulse ring
        if (pulse >= 0f) {
            val start = if (coreRadius > 0f) coreRadius else base * 0.8f
            ringPaint.color = color
            ringPaint.alpha = ((1f - pulse) * 200).toInt()
            ringPaint.strokeWidth = (1f - pulse) * 10f * resources.displayMetrics.density + 1f
            canvas.drawCircle(cx, cy, start + (room - start) * pulse, ringPaint)
        }
    }

    /** A closed, smooth shape whose radius wobbles with two sine waves (periodic over 2π). */
    private fun drawBlob(c: Canvas, cx: Float, cy: Float, r: Float, amp: Float, alpha: Int, t: Float, seed: Float) {
        for (i in 0 until POINTS) {
            val a = (2 * PI * i / POINTS).toFloat()
            val wobble = 0.6f * sin(2 * a + t + seed) + 0.4f * sin(3 * a - 2 * t + 2 * seed)
            val rr = r * (1f + amp * wobble)
            xs[i] = cx + rr * cos(a)
            ys[i] = cy + rr * sin(a)
        }
        // Catmull-Rom spline through the points, as cubic Béziers
        path.reset()
        path.moveTo(xs[0], ys[0])
        for (i in 0 until POINTS) {
            val p0 = (i - 1 + POINTS) % POINTS
            val p2 = (i + 1) % POINTS
            val p3 = (i + 2) % POINTS
            path.cubicTo(
                xs[i] + (xs[p2] - xs[p0]) / 6f, ys[i] + (ys[p2] - ys[p0]) / 6f,
                xs[p2] - (xs[p3] - xs[i]) / 6f, ys[p2] - (ys[p3] - ys[i]) / 6f,
                xs[p2], ys[p2]
            )
        }
        path.close()
        paint.color = color
        paint.alpha = alpha
        c.drawPath(path, paint)
    }

    private companion object {
        const val POINTS = 8
        const val CALM_MS = 14_000L
        const val LIVELY_MS = 7_000L
        const val FRAME_MS = 32L
    }

    /** "Remove animations" (accessibility) turns the blob still. Android 6-7 read the setting directly. */
    private fun animationsOn(): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) ValueAnimator.areAnimatorsEnabled()
        else android.provider.Settings.Global.getFloat(
            context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) != 0f
}
