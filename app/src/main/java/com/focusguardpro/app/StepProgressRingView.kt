package com.focusguardpro.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.min

/**
 * Lifecycle-aware, density-scaled circular progress ring for the Physical Activity dashboard.
 *
 * Guarantees:
 * - Never fabricates progress (0f draws an empty track).
 * - Skips redundant animations when the target fraction has not materially changed.
 * - Respects Android's animator-duration scale / reduced-motion setting.
 * - Cancels active animators when hidden or detached to prevent leaks or post-destroy work.
 */
class StepProgressRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val strokeWidthPx = 12f * density
    private val arcRect = RectF()
    private var animator: ValueAnimator? = null

    var ringColor: Int = ContextCompat.getColor(context, R.color.success_green)
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var targetProgress: Float = 0f
        private set

    var displayedProgress: Float = 0f
        private set

    var progress: Float
        get() = targetProgress
        set(value) {
            setProgress(value, animate = true)
        }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.card_border)
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx * 1.45f
        strokeCap = Paint.Cap.ROUND
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
    }

    fun setProgress(value: Float, animate: Boolean = true) {
        val clamped = value.coerceIn(0f, 1f)
        val alreadyAtTarget = abs(clamped - targetProgress) < 0.0005f &&
            abs(clamped - displayedProgress) < 0.0005f
        if (alreadyAtTarget) {
            return
        }
        targetProgress = clamped

        val shouldAnimate = animate &&
            isAttachedToWindow &&
            visibility == View.VISIBLE &&
            ValueAnimator.areAnimatorsEnabled()

        animator?.cancel()
        animator = null

        if (!shouldAnimate) {
            displayedProgress = clamped
            invalidate()
            return
        }

        val start = displayedProgress
        animator = ValueAnimator.ofFloat(start, clamped).apply {
            duration = 420L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                displayedProgress = (anim.animatedValue as Float).coerceIn(0f, 1f)
                invalidate()
            }
            start()
        }
    }

    fun isAnimating(): Boolean = animator?.isRunning == true

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val side = min(w, h).toFloat()
        val inset = strokeWidthPx * 0.85f + 2f * density
        val left = (w - side) / 2f + inset
        val top = (h - side) / 2f + inset
        val right = left + (side - inset * 2f).coerceAtLeast(0f)
        val bottom = top + (side - inset * 2f).coerceAtLeast(0f)
        arcRect.set(left, top, right, bottom)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (arcRect.width() <= 0f || arcRect.height() <= 0f) return

        val isLight = UiThemePrefs.isWhiteBackgroundActive(context)
        trackPaint.color = if (isLight) Color.parseColor("#E2E8F0") else Color.parseColor("#1B2838")
        canvas.drawArc(arcRect, 0f, 360f, false, trackPaint)

        val sweep = 360f * displayedProgress.coerceIn(0f, 1f)
        if (sweep > 0.25f) {
            glowPaint.color = ringColor
            glowPaint.alpha = if (isLight) 40 else 58
            canvas.drawArc(arcRect, -90f, sweep, false, glowPaint)

            progressPaint.color = ringColor
            progressPaint.alpha = 255
            canvas.drawArc(arcRect, -90f, sweep, false, progressPaint)
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) {
            animator?.cancel()
            animator = null
            displayedProgress = targetProgress
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
