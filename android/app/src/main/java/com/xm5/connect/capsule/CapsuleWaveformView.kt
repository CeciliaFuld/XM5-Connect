package com.xm5.connect.capsule

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Pure Canvas animated blue audio waveform view used inside the Dynamic Capsule
 * during active TTS voice announcements (`CapsuleUiMode.VOICE_READING`).
 */
class CapsuleWaveformView(context: Context) : View(context) {

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val barRect = RectF()
    private val barCount = 7
    private var phase: Float = 0f

    private val barColors = intArrayOf(
        Color.parseColor("#E8E2D6"),
        Color.parseColor("#D9BF94"),
        Color.parseColor("#FFF6E7"),
        Color.parseColor("#E8E2D6"),
        Color.parseColor("#D9BF94"),
        Color.parseColor("#FFF6E7"),
        Color.parseColor("#E8E2D6")
    )

    private var animator: ValueAnimator? = null

    fun startAnimating() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                phase = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopAnimating() {
        animator?.cancel()
        animator = null
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow) {
            startAnimating()
        } else {
            stopAnimating()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) {
            startAnimating()
        }
    }

    override fun onDetachedFromWindow() {
        stopAnimating()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val spacing = w / (barCount * 2f - 1f)
        val barWidth = spacing.coerceAtLeast(3f)
        val centerY = h / 2f
        val minBarH = h * 0.22f
        val maxBarH = h * 0.90f

        for (i in 0 until barCount) {
            val weight = 1f - kotlin.math.abs(i - (barCount - 1) / 2f) / ((barCount + 1) / 2f)
            val wave = ((sin((phase + i * 0.85f).toDouble()) + 1.0) * 0.5).toFloat()
            val barH = minBarH + (maxBarH - minBarH) * (0.28f + 0.72f * wave * (0.65f + 0.35f * weight))
            val left = i * (barWidth + spacing * 0.85f)
            val top = centerY - barH / 2f
            barRect.set(left, top, (left + barWidth).coerceAtMost(w), top + barH)
            barPaint.color = barColors[i % barColors.size]
            canvas.drawRoundRect(barRect, barWidth / 2f, barWidth / 2f, barPaint)
        }
    }
}
