package com.solarwidget.sunsynk

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import kotlin.math.abs

/** Live power flow: solar, battery, grid and home around the inverter, with dots moving the way power goes. */
class FlowView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    private var snap: Snapshot? = null
    private var gridUp: Boolean? = null
    private var phase = 0f

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 4 * dp; strokeCap = Paint.Cap.ROUND }
    private val idlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2 * dp; style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(5 * dp, 5 * dp), 0f)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * dp }
    private val hubFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16 * sp; isFakeBoldText = true }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * sp }
    private val socPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15 * sp; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
    private val icBolt = icon(R.drawable.ic_bolt)

    private fun attr(a: Int) = MaterialColors.getColor(this, a)

    private val cSolar = context.getColor(R.color.chart_solar)
    private val cBatt = context.getColor(R.color.chart_battery)
    private val cGrid = context.getColor(R.color.chart_grid)
    private val cHome = context.getColor(R.color.chart_home)

    // Each part in its own colour: a soft tint behind, the icon in the chart colour.
    private val solarBg = context.getColor(R.color.tint_solar)
    private val solarFg = cSolar
    private val battBg = context.getColor(R.color.tint_batt)
    private val battFg = cBatt
    private val battOutBg = context.getColor(R.color.tint_batt_out)
    private val battOutFg = context.getColor(R.color.text_battery_out)
    private val gridBg = context.getColor(R.color.tint_grid)
    private val gridFg = cGrid
    private val homeBg = context.getColor(R.color.tint_home)
    private val homeFg = cHome
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4 * dp }
    private val dotStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * dp }
    private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG)

    private val icSun = icon(R.drawable.ic_sun)
    private val icBatt = icon(R.drawable.ic_battery)
    private val icGrid = icon(R.drawable.ic_grid)
    private val icHome = icon(R.drawable.ic_home)

    private fun icon(res: Int): Drawable = ContextCompat.getDrawable(context, res)!!.mutate()

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    init {
        val onSurface = attr(com.google.android.material.R.attr.colorOnSurface)
        hubPaint.color = onSurface
        hubFill.color = attr(com.google.android.material.R.attr.colorSurfaceContainer)
        valuePaint.color = onSurface
        captionPaint.color = attr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        dotFill.color = attr(com.google.android.material.R.attr.colorSurfaceContainer)
        idlePaint.color = attr(com.google.android.material.R.attr.colorOutlineVariant)
    }

    fun set(s: Snapshot?, grid: Boolean?) { snap = s; gridUp = grid; invalidate() }

    /** Called when someone taps solar, battery, grid or home. */
    var onPartTapped: ((Part) -> Unit)? = null
    private val centres = HashMap<Part, Pair<Float, Float>>()

    init {
        isClickable = true
        contentDescription = "Live power flow. Tap solar, battery, grid or home for details."
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_UP) {
            val hit = centres.entries.minByOrNull { (_, c) -> kotlin.math.hypot(event.x - c.first, event.y - c.second) }
            if (hit != null && kotlin.math.hypot(event.x - hit.value.first, event.y - hit.value.second) < 48 * dp) {
                playSoundEffect(android.view.SoundEffectConstants.CLICK)
                onPartTapped?.invoke(hit.key)
                return true
            }
        }
        return event.actionMasked == android.view.MotionEvent.ACTION_DOWN || super.onTouchEvent(event)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); animator.start() }
    override fun onDetachedFromWindow() { animator.cancel(); super.onDetachedFromWindow() }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) { if (!animator.isStarted) animator.start() } else animator.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        val s = snap
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h / 2
        val r = 27 * dp
        val solar = cx to (r + 4 * dp)
        val batt = cx to (h - r - 4 * dp)
        val grid = (r + 8 * dp) to cy
        val home = (w - r - 8 * dp) to cy
        val hubR = 12 * dp
        centres[Part.SOLAR] = solar; centres[Part.BATTERY] = batt; centres[Part.GRID] = grid; centres[Part.HOME] = home

        // Tiny flows (a few watts of standby, meter noise) count as idle: no moving dots for 11 W.
        val idle = 30.0
        val solarOn = s != null && s.pvW > idle
        val homeOn = s != null && s.loadW > idle
        val charging = s != null && s.charging && abs(s.battW) > idle
        val discharging = s != null && s.discharging && abs(s.battW) > idle
        val importing = s != null && s.importing && abs(s.gridW) > idle
        val exporting = s != null && s.exporting && abs(s.gridW) > idle

        // Lines between each node's edge and the hub's edge; "out" = from node to hub.
        fun line(n: Pair<Float, Float>, color: Int, active: Boolean, out: Boolean) {
            val dx = cx - n.first; val dy = cy - n.second
            val len = kotlin.math.hypot(dx, dy)
            val ux = dx / len; val uy = dy / len
            val sx = n.first + ux * r; val sy = n.second + uy * r
            val ex = cx - ux * hubR; val ey = cy - uy * hubR
            if (!active) { canvas.drawLine(sx, sy, ex, ey, idlePaint); return }
            linePaint.color = color; linePaint.alpha = 210
            canvas.drawLine(sx, sy, ex, ey, linePaint)
            dotStroke.color = color
            for (k in 0..1) {
                val t = (phase + k * 0.5f) % 1f
                val f = if (out) t else 1f - t
                val alpha = ((minOf(t, 1f - t) * 6f).coerceIn(0f, 1f) * 255).toInt()
                dotFill.alpha = alpha; dotStroke.alpha = alpha
                val px = sx + (ex - sx) * f; val py = sy + (ey - sy) * f
                canvas.drawCircle(px, py, 4.5f * dp, dotFill)
                canvas.drawCircle(px, py, 4.5f * dp, dotStroke)
            }
        }
        line(solar, cSolar, solarOn, true)
        line(batt, if (discharging) battOutFg else cBatt, charging || discharging, discharging)
        line(grid, cGrid, importing || exporting, importing)
        line(home, cHome, homeOn, false)

        canvas.drawCircle(cx, cy, hubR, hubFill)
        canvas.drawCircle(cx, cy, hubR, hubPaint)

        // A soft ring around the parts that are working.
        fun glow(n: Pair<Float, Float>, color: Int) {
            ringPaint.color = color; ringPaint.alpha = 60
            canvas.drawCircle(n.first, n.second, r + 3 * dp, ringPaint)
        }
        if (solarOn) glow(solar, cSolar)
        if (charging || discharging) glow(batt, if (discharging) battOutFg else cBatt)
        if (importing || exporting) glow(grid, cGrid)
        if (homeOn) glow(home, cHome)
        fun node(n: Pair<Float, Float>, bg: Int, fg: Int, d: Drawable, dim: Boolean = false) {
            nodePaint.color = bg
            if (dim) nodePaint.alpha = 90
            canvas.drawCircle(n.first, n.second, r, nodePaint)
            nodePaint.alpha = 255
            val i = (11 * dp).toInt()
            d.setBounds((n.first - i).toInt(), (n.second - i).toInt(), (n.first + i).toInt(), (n.second + i).toInt())
            d.setTint(fg)
            d.alpha = if (dim) 110 else 255
            d.draw(canvas)
            d.alpha = 255
        }
        // At night (or under heavy cloud) the solar circle fades back.
        node(solar, solarBg, solarFg, icSun, dim = s != null && !solarOn)
        if (s == null || s.soc.isNaN()) node(batt, battBg, battFg, icBatt) else {
            // The battery circle shows its level, with a small bolt while charging.
            nodePaint.color = if (discharging) battOutBg else battBg
            canvas.drawCircle(batt.first, batt.second, r, nodePaint)
            socPaint.color = if (discharging) battOutFg else battFg
            val textY = batt.second + socPaint.textSize / 3 - if (charging) 5 * dp else 0f
            canvas.drawText(s.socText, batt.first, textY, socPaint)
            if (charging) {
                val b = (6 * dp).toInt(); val by = (textY + 9 * dp).toInt()
                icBolt.setBounds((batt.first - b).toInt(), by - b, (batt.first + b).toInt(), by + b)
                icBolt.setTint(battFg)
                icBolt.draw(canvas)
            }
        }
        node(grid, gridBg, gridFg, icGrid)
        node(home, homeBg, homeFg, icHome)

        // Labels: solar and battery to the right of their nodes; grid and home underneath.
        fun label(x: Float, y: Float, value: String, caption: String, centred: Boolean) {
            fun clamp(left: Float, textW: Float) = left.coerceIn(2 * dp, w - textW - 2 * dp)
            val vw = valuePaint.measureText(value); val cw = captionPaint.measureText(caption)
            val vx = if (centred) clamp(x - vw / 2, vw) else x
            val cx2 = if (centred) clamp(x - cw / 2, cw) else x
            canvas.drawText(value, vx, y, valuePaint)
            canvas.drawText(caption, cx2, y + 16 * dp, captionPaint)
        }
        val lx = cx + r + 10 * dp
        label(lx, solar.second - 2 * dp, s?.let { Snapshot.power(it.pvW) } ?: "--", "Solar", false)
        label(lx, batt.second - 2 * dp,
            s?.let { if (abs(it.battW) > idle) Snapshot.power(it.battW) else it.socText } ?: "--",   // "Discharging" already says which way
            when { charging -> "Charging"; discharging -> "Discharging"; else -> "Battery" }, false)
        val ly = cy + r + 20 * dp
        label(grid.first, ly, s?.let { Snapshot.power(it.gridW) } ?: "--",
            when { gridUp == false -> "Grid off"; importing -> "Importing"; exporting -> "Exporting"; else -> "Grid" }, true)
        label(home.first, ly, s?.let { Snapshot.power(it.loadW) } ?: "--", "Home", true)
    }
}
