package com.ayushserver.studio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Lightweight, pointer-transparent decorative background dot layer.
 * Uses theme-specific low-opacity colors (`particle_dot_1..3`) behind all UI content.
 */
class ParticleBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class Dot(
        val xRatio: Float,
        val yRatio: Float,
        val radiusDp: Float,
        val speedX: Float,
        val speedY: Float,
        val phase: Float,
        val colorSlot: Int
    )

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val slotColors = intArrayOf(
        ContextCompat.getColor(context, R.color.particle_dot_1),
        ContextCompat.getColor(context, R.color.particle_dot_2),
        ContextCompat.getColor(context, R.color.particle_dot_3)
    )

    private val dots: List<Dot> = buildDots()
    private var progress: Float = 0f
    private var driftAnimator: ValueAnimator? = null

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun buildDots(): List<Dot> {
        val rng = Random(20261213L)
        return List(26) { index ->
            Dot(
                xRatio = rng.nextFloat(),
                yRatio = rng.nextFloat(),
                radiusDp = 1.8f + rng.nextFloat() * 2.5f,
                speedX = if (index % 2 == 0) 0.14f else -0.11f,
                speedY = -0.18f - rng.nextFloat() * 0.14f,
                phase = rng.nextFloat() * (2f * PI.toFloat()),
                colorSlot = index % 3
            )
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean = false

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationState()
    }

    override fun onDetachedFromWindow() {
        stopAnimator()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimationState()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimationState()
    }

    private fun updateAnimationState() {
        val shouldAnimate = isAttachedToWindow &&
            visibility == VISIBLE &&
            windowVisibility == VISIBLE &&
            ValueAnimator.areAnimatorsEnabled()
        if (shouldAnimate) {
            startAnimator()
        } else {
            stopAnimator()
        }
    }

    private fun startAnimator() {
        if (driftAnimator?.isStarted == true) return
        driftAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 32000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                progress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimator() {
        driftAnimator?.cancel()
        driftAnimator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val twoPi = 2f * PI.toFloat()
        for (dot in dots) {
            val angle = progress * twoPi + dot.phase
            val wrappedX = wrapUnit(dot.xRatio + progress * dot.speedX + 0.018f * sin(angle))
            val wrappedY = wrapUnit(dot.yRatio + progress * dot.speedY)
            paint.color = slotColors[dot.colorSlot]
            canvas.drawCircle(wrappedX * w, wrappedY * h, dot.radiusDp * density, paint)
        }
    }

    private fun wrapUnit(v: Float): Float {
        var r = v % 1f
        if (r < 0f) r += 1f
        return r
    }
}
