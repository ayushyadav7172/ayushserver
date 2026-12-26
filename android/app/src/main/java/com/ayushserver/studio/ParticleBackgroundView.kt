package com.ayushserver.studio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Lightweight, pointer-transparent decorative background dot layer.
 * Renders statically once without continuous frame invalidation so scrolling and
 * tab transitions stay at full 60-120fps without background overdraw.
 */
class ParticleBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class Dot(
        val xRatio: Float,
        val yRatio: Float,
        val radiusPx: Float,
        val color: Int
    )

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val slotColors = intArrayOf(
        ContextCompat.getColor(context, R.color.particle_dot_1),
        ContextCompat.getColor(context, R.color.particle_dot_2),
        ContextCompat.getColor(context, R.color.particle_dot_3)
    )

    private val dots: List<Dot> = buildDots()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun buildDots(): List<Dot> {
        val rng = Random(20261213L)
        return List(22) { index ->
            val phase = rng.nextFloat() * (2f * PI.toFloat())
            Dot(
                xRatio = (rng.nextFloat() + 0.015f * sin(phase)).coerceIn(0.03f, 0.97f),
                yRatio = rng.nextFloat().coerceIn(0.03f, 0.97f),
                radiusPx = (1.6f + rng.nextFloat() * 2.2f) * density,
                color = slotColors[index % slotColors.size]
            )
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean = false

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        for (dot in dots) {
            paint.color = dot.color
            canvas.drawCircle(dot.xRatio * w, dot.yRatio * h, dot.radiusPx, paint)
        }
    }
}
