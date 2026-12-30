package com.solarwidget.sunsynk

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

/**
 * The battery on Home: a wide bar that fills and drains, with a soft liquid edge, a dashed line at the
 * inverter's cut-off and the level in big numbers. The edge ripples gently while power flows in or out,
 * and stays still when the battery is resting or full.
 */
class BatteryBarView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    /** 0–100; set by the spring on Home. */
    var level = 0f
        set(v) { field = v.coerceIn(0f, 100f); invalidate() }
    var text = "--%"
        set(v) { field = v; invalidate() }
    var reserve = 0
        set(v) { field = v.coerceIn(0, 100); invalidate() }
    private var fill1 = 0; private var fill2 = 0; private var ink = 0; private var track = 0
    private var flowing = false
    private var phase = 0f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * dp; pathEffect = DashPathEffect(floatArrayOf(4 * dp, 4 * dp), 0f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 42 * sp; letterSpacing = -0.02f
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }
    private val clip = Path()
    private val wave = Path()

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2600; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    fun setColors(fill1: Int, fill2: Int, ink: Int, track: Int, flowing: Boolean) {
        this.fill1 = fill1; this.fill2 = fill2; this.ink = ink; this.track = track
        this.flowing = flowing
        if (flowing && Motion.on() && isAttachedToWindow) { if (!animator.isStarted) animator.start() } else animator.cancel()
        invalidate()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (flowing && Motion.on()) animator.start() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && flowing && Motion.on()) { if (!animator.isStarted) animator.start() } else animator.cancel()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val r = 22 * dp
        clip.reset(); clip.addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW)
        c.save(); c.clipPath(clip)
        trackPaint.color = track
        c.drawRect(0f, 0f, w, h, trackPaint)
        // The fill, with a gently wavy right edge.
        val x = w * level / 100f
        if (level > 0.5f) {
            fillPaint.shader = LinearGradient(0f, 0f, maxOf(x, 1f), 0f, fill1, fill2, Shader.TileMode.CLAMP)
            wave.reset(); wave.moveTo(0f, 0f)
            val amp = if (level >= 99.5f) 0f else 5 * dp
            val steps = 24
            for (i in 0..steps) {
                val y = h * i / steps
                val dx = amp * sin((i.toFloat() / steps * 2f + phase) * 2f * Math.PI.toFloat())
                wave.lineTo((x + dx).coerceAtMost(w), y)
            }
            wave.lineTo(0f, h); wave.close()
            c.drawPath(wave, fillPaint)
        }
        // The cut-off.
        if (reserve in 1..99) {
            cutPaint.color = (ink and 0x00FFFFFF) or (0x55 shl 24)
            val cx = w * reserve / 100f
            c.drawLine(cx, 10 * dp, cx, h - 10 * dp, cutPaint)
        }
        c.restore()
        textPaint.color = ink
        val fm = textPaint.fontMetrics
        c.drawText(text, 18 * dp, h / 2 - (fm.ascent + fm.descent) / 2, textPaint)
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(wSpec), (84 * dp).toInt())
}
