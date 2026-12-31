package com.solarwidget.sunsynk

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.abs
import kotlin.math.roundToInt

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

/** One day in the 7-day chart. */
class WeekDay(val label: String, val title: String, val minutes: Double, val wh: Double, val solarWh: Double, val tracked: Boolean)

/**
 * The last 7 days: each day's heating (or running) time in hours, split into solar and battery or grid.
 * Works like the history charts: an hour grid, and tap or drag across the bars to see a day's figures.
 */
class DeviceWeekView(context: Context, attrs: AttributeSet? = null) : ChartView(context, attrs) {
    private var days: List<WeekDay> = emptyList()
    private var solarColor = 0
    private var otherColor = 0
    private var verb = "Heated"
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boldText = Paint(textPaint).apply { isFakeBoldText = true }

    fun set(days: List<WeekDay>, solarColor: Int, otherColor: Int, verb: String) {
        this.days = days; this.solarColor = solarColor; this.otherColor = otherColor; this.verb = verb
        selected = -1
        contentDescription = "Last 7 days: " + days.joinToString(", ") { "${it.label} ${DeviceTracks.dur(it.minutes)}" }
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (150 * dp).toInt())

    /** Called with the tapped day's figures (or null), for a readout line above the chart instead of a bubble. */
    var onReadout: ((String?) -> Unit)? = null

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        val before = selected
        val r = super.onTouchEvent(event)
        if (selected != before) onReadout?.invoke(readout(selected))
        return r
    }

    private fun readout(i: Int): String? {
        val d = days.getOrNull(i) ?: return null
        return d.title + " · " + when {
            !d.tracked -> "not tracked yet"
            d.minutes < 0.5 -> "didn't run"
            else -> listOfNotNull("${verb.lowercase()} ${DeviceTracks.dur(d.minutes)}",
                if (d.wh > 0) DeviceTracks.kwh(d.wh) else null,
                if (d.wh > 0) "${(d.solarWh / d.wh * 100).roundToInt()}% solar" else null).joinToString(" · ")
        }
    }

    override fun fmtTick(v: Float): String =
        if (v == 0f) "0" else if (abs(v - v.toInt()) < 1e-3f) "${v.toInt()} h" else "%.1f h".format(v)

    override fun indexAt(x: Float): Int {
        if (days.isEmpty()) return -1
        return ((x - pl) / ((pr - pl) / days.size)).toInt().coerceIn(0, days.size - 1)
    }

    override fun onDraw(c: Canvas) {
        if (days.isEmpty()) return
        scale(0f, maxOf(2f, (days.maxOf { it.minutes } / 60).toFloat()), null)
        layoutPlot()
        drawGrid(c)
        val group = (pr - pl) / days.size
        val barW = minOf(22 * dp, group * 0.55f)
        val base = y(0f)
        days.forEachIndexed { i, d ->
            val cx = pl + group * i + group / 2
            val alpha = if (selected >= 0 && selected != i) 110 else 255
            val top = y((d.minutes / 60).toFloat())
            if (d.minutes > 0) {
                val share = if (d.wh > 0) (d.solarWh / d.wh).coerceIn(0.0, 1.0) else 1.0
                val split = base - (base - top) * share.toFloat()
                p.color = solarColor; p.alpha = alpha
                c.drawRoundRect(RectF(cx - barW / 2, split, cx + barW / 2, base), 3 * dp, 3 * dp, p)
                if (split - top > 0.5f) {
                    p.color = otherColor; p.alpha = alpha
                    c.drawRoundRect(RectF(cx - barW / 2, top, cx + barW / 2, minOf(base, split + 3 * dp)), 3 * dp, 3 * dp, p)
                }
            }
            val paint = if (i == days.lastIndex) boldText else textPaint
            val w = paint.measureText(d.label)
            c.drawText(d.label, cx - w / 2, height - paddingBottom - 2 * dp, paint)
        }
        if (selected in days.indices) {
            val d = days[selected]
            val lines = mutableListOf(d.title)
            when {
                !d.tracked -> lines += "Not tracked yet"
                d.minutes < 0.5 -> lines += "Didn't run"
                else -> {
                    lines += "$verb ${DeviceTracks.dur(d.minutes)}"
                    if (d.wh > 0) {
                        lines += "Energy ${DeviceTracks.kwh(d.wh)}"
                        val pct = (d.solarWh / d.wh * 100).roundToInt()
                        lines += "Solar $pct% · battery or grid ${100 - pct}%"
                    }
                }
            }
            val cx = pl + group * (selected + 0.5f)
            c.drawLine(cx, pt, cx, base, markerPaint)
            if (onReadout == null) drawTip(c, cx, lines)
        }
    }
}
