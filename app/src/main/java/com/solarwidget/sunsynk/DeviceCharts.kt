package com.solarwidget.sunsynk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors

/**
 * Today's timeline for a device, 06:00 to 18:00 (wider if it ran outside those hours): when it was on, and,
 * for a geyser, when the element was heating. A line marks now.
 */
class DeviceTimelineView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    var on: List<Pair<Int, Int>> = emptyList()
    var heat: List<Pair<Int, Int>> = emptyList()
    var nowMin = 12 * 60
    var onColor = 0
    var heatColor = 0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER }

    fun set(on: List<Pair<Int, Int>>, heat: List<Pair<Int, Int>>, nowMin: Int, onColor: Int, heatColor: Int) {
        this.on = on; this.heat = heat; this.nowMin = nowMin; this.onColor = onColor; this.heatColor = heatColor
        contentDescription = "Today: " + (if (on.isEmpty()) "not on yet" else on.joinToString(", ") { "${HomeTimer.hm(it.first)} to ${HomeTimer.hm(it.second)}" })
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (40 * dp).toInt())

    override fun onDraw(c: Canvas) {
        val all = on + heat
        // 06:00–18:00 normally; stretch to whole 3-hour steps around anything outside.
        var from = 6 * 60; var to = 18 * 60
        all.forEach { (a, b) -> from = minOf(from, a / 180 * 180); to = maxOf(to, ((b + 179) / 180 * 180).coerceAtMost(24 * 60)) }
        from = minOf(from, nowMin / 180 * 180); to = maxOf(to, minOf(24 * 60, (nowMin + 179) / 180 * 180))
        val left = 2 * dp; val right = width - 2 * dp
        fun x(m: Int) = left + (right - left) * (m - from).toFloat() / (to - from)
        val top = 6 * dp; val bar = 14 * dp
        p.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHighest)
        c.drawRoundRect(RectF(left, top, right, top + bar), 4 * dp, 4 * dp, p)
        p.color = onColor
        on.forEach { (a, b) -> c.drawRoundRect(RectF(x(a), top, maxOf(x(b), x(a) + 2 * dp), top + bar), 4 * dp, 4 * dp, p) }
        p.color = heatColor
        heat.forEach { (a, b) -> c.drawRoundRect(RectF(x(a), top, maxOf(x(b), x(a) + 2 * dp), top + bar), 4 * dp, 4 * dp, p) }
        // Now
        if (nowMin in from..to) {
            p.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
            c.drawRect(x(nowMin) - 1 * dp, top - 4 * dp, x(nowMin) + 1 * dp, top + bar + 4 * dp, p)
        }
        text.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val step = if (to - from > 14 * 60) 360 else 180
        var m = from
        while (m <= to) {
            val tx = x(m).coerceIn(left + 14 * dp, right - 14 * dp)
            c.drawText(HomeTimer.hm(m % (24 * 60)), tx, top + bar + 16 * dp, text)
            m += step
        }
    }
}

/** The last 7 days: each day's heating (or running) time, split into solar and battery or grid. */
class DeviceWeekView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private var days: List<Triple<String, Double, Double>> = emptyList()   // label, minutes, solar share 0..1 (NaN = unknown)
    var solarColor = 0
    var otherColor = 0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER }

    fun set(days: List<Triple<String, Double, Double>>, solarColor: Int, otherColor: Int) {
        this.days = days; this.solarColor = solarColor; this.otherColor = otherColor
        contentDescription = "Last 7 days: " + days.joinToString(", ") { "${it.first} ${DeviceTracks.dur(it.second)}" }
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (96 * dp).toInt())

    override fun onDraw(c: Canvas) {
        if (days.isEmpty()) return
        val max = maxOf(60.0, days.maxOf { it.second })
        val colW = width.toFloat() / days.size
        val barW = minOf(20 * dp, colW * 0.5f)
        val base = height - 20 * dp
        val top = 4 * dp
        text.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
        days.forEachIndexed { i, (label, min, share) ->
            val cx = colW * i + colW / 2
            val h = ((base - top) * (min / max)).toFloat()
            if (min > 0) {
                val s = if (share.isNaN()) 1.0 else share
                val solarH = (h * s).toFloat()
                p.color = solarColor
                c.drawRoundRect(RectF(cx - barW / 2, base - solarH, cx + barW / 2, base), 3 * dp, 3 * dp, p)
                if (h - solarH > 0.5f) {
                    p.color = otherColor
                    c.drawRoundRect(RectF(cx - barW / 2, base - h, cx + barW / 2, base - solarH + 2 * dp), 3 * dp, 3 * dp, p)
                }
            } else {
                p.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHighest)
                c.drawRoundRect(RectF(cx - barW / 2, base - 3 * dp, cx + barW / 2, base), 2 * dp, 2 * dp, p)
            }
            text.isFakeBoldText = i == days.lastIndex
            c.drawText(label, cx, base + 15 * dp, text)
        }
    }
}
