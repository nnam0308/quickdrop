package com.example.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Lightweight Android View rendering a Material 3 Expressive wavy progress indicator
 * matching `LinearWavyProgressIndicator`: animated sine wave for the active segment,
 * rounded flat track for the remaining segment, and a subtle stop dot on the right.
 */
class WavyProgressView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float): Float = value * density

    private val strokeWidthPx = dp(4f)
    private val amplitudePx = dp(3.0f)
    private val wavelengthPx = dp(28f)
    private val gapPx = dp(6f)
    private val stopDotRadiusPx = dp(2.0f)

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val wavePath = Path()

    private var progress: Float = 0f
    private var phase: Float = 0f
    private var waveAnimator: ValueAnimator? = null

    fun setColors(activeColor: Int, trackColor: Int) {
        activePaint.color = activeColor
        dotPaint.color = activeColor
        trackPaint.color = trackColor
        invalidate()
    }

    fun setProgress(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (progress != clamped) {
            progress = clamped
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = dp(16f).toInt()
        val width = resolveSize(dp(240f).toInt(), widthMeasureSpec)
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startWaveAnimation()
    }

    override fun onDetachedFromWindow() {
        waveAnimator?.cancel()
        waveAnimator = null
        super.onDetachedFromWindow()
    }

    private fun startWaveAnimation() {
        if (waveAnimator != null) return
        waveAnimator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 1400L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                phase = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cy = height / 2f
        val startX = strokeWidthPx / 2f + dp(1f)
        val endX = width - strokeWidthPx / 2f - dp(1f)
        val totalW = (endX - startX).coerceAtLeast(1f)
        val activeEndX = startX + totalW * progress

        // Draw animated sine wave for active portion
        if (progress > 0.005f) {
            wavePath.reset()
            val step = dp(1.5f).coerceAtLeast(1f)
            val freq = (2.0 * PI) / wavelengthPx
            var x = startX
            val firstY = cy + sin((x * freq) - phase).toFloat() * amplitudePx
            wavePath.moveTo(x, firstY)
            while (x < activeEndX) {
                x = (x + step).coerceAtMost(activeEndX)
                val y = cy + sin((x * freq) - phase).toFloat() * amplitudePx
                wavePath.lineTo(x, y)
            }
            canvas.drawPath(wavePath, activePaint)
        }

        // Draw flat muted inactive track after gap
        val trackStartX = if (progress > 0.005f) activeEndX + gapPx else startX
        val trackEndX = endX - stopDotRadiusPx * 2f - dp(1.5f)
        if (trackStartX < trackEndX) {
            canvas.drawLine(trackStartX, cy, trackEndX, cy, trackPaint)
        }

        // Draw subtle stop dot at the right end of the track (matches M3 Expressive indicator)
        if (progress < 0.995f) {
            canvas.drawCircle(endX - stopDotRadiusPx, cy, stopDotRadiusPx, dotPaint)
        }
    }
}
