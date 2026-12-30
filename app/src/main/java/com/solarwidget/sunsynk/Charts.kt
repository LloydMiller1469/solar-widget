package com.solarwidget.sunsynk

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Shared drawing for the line and bar charts: axes, grid lines and the touch tooltip. */
abstract class ChartView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    protected val dp = resources.displayMetrics.density
    protected val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp
        pathEffect = DashPathEffect(floatArrayOf(2 * dp, 4 * dp), 0f)
    }
    protected val zeroPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * dp }
    protected val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * resources.displayMetrics.scaledDensity }
    private val tipBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tipText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * resources.displayMetrics.scaledDensity }
    private val tipBold = Paint(tipText).apply { isFakeBoldText = true }
    protected val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = dp }

    var emptyText = "No data"
    var percent = false
    var unit = ""

    protected var pl = 0f; protected var pt = 0f; protected var pr = 0f; protected var pb = 0f
    protected var yMin = 0f; protected var yMax = 1f
    protected var ticks = floatArrayOf()
    protected var selected = -1

    init {
        val outline = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant)
        val onVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
        gridPaint.color = outline
        zeroPaint.color = onVar
        textPaint.color = onVar
        markerPaint.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
        tipBg.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceInverse)
        tipText.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceInverse)
        tipBold.color = tipText.color
    }

    protected fun color(res: Int) = context.getColor(res)

    /** Picks round grid steps (1, 2, 2.5, 5 × 10ⁿ) and pads the range to them. */
    protected fun scale(lo: Float, hi: Float, fixed: Pair<Float, Float>?) {
        if (fixed != null) {
            yMin = fixed.first; yMax = fixed.second
            ticks = floatArrayOf(yMin, (yMin + yMax) / 2, yMax)
            return
        }
        var a = min(0f, lo); var b = max(0f, hi)
        if (b - a < 1e-3f) b = a + 1f
        val raw = (b - a) / 4
        val mag = 10.0.pow(floor(log10(raw.toDouble()))).toFloat()
        val step = listOf(1f, 2f, 2.5f, 5f, 10f).map { it * mag }.first { it >= raw }
        a = floor(a / step) * step; b = ceil(b / step) * step
        yMin = a; yMax = b
        val n = ((b - a) / step).toInt()
        ticks = FloatArray(n + 1) { a + it * step }
    }

    protected fun y(v: Float) = pb - (v - yMin) / (yMax - yMin) * (pb - pt)

    protected fun layoutPlot() {
        val labelW = ticks.maxOfOrNull { textPaint.measureText(fmtTick(it)) } ?: 0f
        pl = paddingLeft + labelW + 6 * dp
        pr = width - paddingRight - 4 * dp
        pt = paddingTop + 6 * dp
        pb = height - paddingBottom - textPaint.textSize - 6 * dp
    }

    protected open fun fmtTick(v: Float): String {
        val s = if (abs(v - v.toInt()) < 1e-3f) v.toInt().toString() else "%.1f".format(v)
        return if (percent) "$s%" else s
    }

    protected fun drawGrid(canvas: Canvas) {
        for (t in ticks) {
            val yy = y(t)
            canvas.drawLine(pl, yy, pr, yy, if (t == 0f && !percent) zeroPaint else gridPaint)
            val label = fmtTick(t)
            canvas.drawText(label, pl - 6 * dp - textPaint.measureText(label), yy + textPaint.textSize / 3, textPaint)
        }
    }

    protected fun drawEmpty(canvas: Canvas) {
        val w = textPaint.measureText(emptyText)
        canvas.drawText(emptyText, (width - w) / 2, height / 2f, textPaint)
    }

    /** Dark bubble with a bold first line, kept inside the chart. */
    protected fun drawTip(canvas: Canvas, atX: Float, lines: List<String>) {
        if (lines.isEmpty()) return
        val pad = 8 * dp
        val lh = tipText.textSize * 1.35f
        val w = lines.maxOf { tipBold.measureText(it) } + pad * 2
        val h = lh * lines.size + pad * 1.4f
        var x = atX + 10 * dp
        if (x + w > pr) x = atX - 10 * dp - w
        x = max(pl, x)
        val r = RectF(x, pt, x + w, pt + h)
        canvas.drawRoundRect(r, 10 * dp, 10 * dp, tipBg)
        lines.forEachIndexed { i, s ->
            canvas.drawText(s, x + pad, pt + pad * 0.7f + lh * (i + 0.8f), if (i == 0) tipBold else tipText)
        }
    }

    protected fun fmtValue(v: Float): String =
        if (percent) "${v.toInt()}%" else if (abs(v) >= 100) "%.0f %s".format(v, unit) else "%.1f %s".format(v, unit)

    abstract fun indexAt(x: Float): Int

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val i = indexAt(event.x)
                if (i != selected) { selected = i; invalidate() }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

/** Day chart: lines over 24 hours, optional fill, a "now" marker and touch inspection. */
class LineChartView(context: Context, attrs: AttributeSet? = null) : ChartView(context, attrs) {
    /** [dashed] draws a forecast; [lo] and [hi] shade a likely range around it. */
    class Line(val title: String, val color: Int, val xs: FloatArray, val ys: FloatArray, val fill: Boolean,
               val dashed: Boolean = false, val lo: FloatArray? = null, val hi: FloatArray? = null)

    private var lines: List<Line> = emptyList()
    private var fixed: Pair<Float, Float>? = null
    var showNow = false

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * dp; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dash = DashPathEffect(floatArrayOf(5 * dp, 4 * dp), 0f)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    fun setLines(l: List<Line>, fixedRange: Pair<Float, Float>? = null) {
        lines = l; fixed = fixedRange; selected = -1; invalidate()
        contentDescription = describe()
    }

    /** What a screen reader says for the chart: the high point, latest value and total for each line. */
    private fun describe(): String {
        if (lines.isEmpty() || lines.all { it.xs.isEmpty() }) return emptyText
        fun t(h: Float): String { val m = (h * 60).toInt().coerceIn(0, 24 * 60 - 1); return "%d:%02d".format(m / 60, m % 60) }
        fun v(x: Float) = if (percent) "${x.toInt()}%" else "%.1f $unit".format(x).trim()
        return "Chart. " + lines.filter { it.xs.isNotEmpty() }.joinToString(" ") { line ->
            val i = line.ys.indices.maxByOrNull { line.ys[it] } ?: 0
            val kind = if (line.dashed) "${line.title} (estimate)" else line.title
            val last = line.ys.last()
            "$kind: highest ${v(line.ys[i])} at ${t(line.xs[i])}, " +
                (if (line.dashed) "ending at ${v(last)} at ${t(line.xs.last())}." else "latest ${v(last)} at ${t(line.xs.last())}.")
        }
    }

    private fun x(h: Float) = pl + h / 24f * (pr - pl)

    /** The touched time, in minutes after midnight (lines are matched to it when drawing). */
    override fun indexAt(x: Float): Int {
        if (lines.none { it.xs.isNotEmpty() }) return -1
        return ((x - pl) / (pr - pl) * 1440f).toInt().coerceIn(0, 1440)
    }

    override fun onDraw(canvas: Canvas) {
        val data = lines.filter { it.xs.isNotEmpty() }
        if (data.isEmpty()) { drawEmpty(canvas); return }
        scale(data.minOf { it.ys.min() }, data.maxOf { l -> maxOf(l.ys.max(), l.hi?.filter { !it.isNaN() }?.maxOrNull() ?: 0f) }, fixed)
        layoutPlot()
        drawGrid(canvas)
        for (h in intArrayOf(0, 6, 12, 18, 24)) {
            val s = "%02d:00".format(h)
            val w = textPaint.measureText(s)
            val xx = when (h) { 0 -> pl; 24 -> pr - w; else -> x(h.toFloat()) - w / 2 }
            canvas.drawText(s, xx, height - paddingBottom - 2 * dp, textPaint)
        }
        val base = y(max(yMin, 0f))
        for (l in data) {
            if (l.lo != null && l.hi != null && l.lo.size == l.xs.size && l.hi.size == l.xs.size) {
                val band = Path()
                l.xs.indices.forEach { i -> val px = x(l.xs[i]); val py = y(if (l.hi[i].isNaN()) l.ys[i] else l.hi[i]); if (i == 0) band.moveTo(px, py) else band.lineTo(px, py) }
                l.xs.indices.reversed().forEach { i -> band.lineTo(x(l.xs[i]), y(if (l.lo[i].isNaN()) l.ys[i] else l.lo[i])) }
                band.close()
                fillPaint.color = l.color; fillPaint.alpha = 40
                canvas.drawPath(band, fillPaint)
            }
            path.reset()
            l.xs.indices.forEach { i ->
                val px = x(l.xs[i]); val py = y(l.ys[i])
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            if (l.fill) {
                val f = Path(path)
                f.lineTo(x(l.xs.last()), base); f.lineTo(x(l.xs.first()), base); f.close()
                // A soft gradient: stronger near the line, fading to nothing at the bottom.
                val c0 = (l.color and 0x00FFFFFF) or (100 shl 24); val c1 = (l.color and 0x00FFFFFF) or (6 shl 24)
                fillPaint.shader = android.graphics.LinearGradient(0f, pt, 0f, base, c0, c1, android.graphics.Shader.TileMode.CLAMP)
                canvas.drawPath(f, fillPaint)
                fillPaint.shader = null
            }
            linePaint.color = l.color
            linePaint.pathEffect = if (l.dashed) dash else null
            canvas.drawPath(path, linePaint)
            linePaint.pathEffect = null
        }
        if (showNow && selected < 0) {
            data.filter { !it.dashed }.maxOfOrNull { it.xs.last() }?.let { last ->
                canvas.drawLine(x(last), pt, x(last), pb, gridPaint)
            }
        }
        // Snap the touched time to the nearest reading of whichever line covers it.
        val touched = selected / 60f
        val ref = data.firstOrNull { l -> l.xs.any { abs(it - touched) <= 0.6f } }
        val refIndex = ref?.xs?.indices?.minByOrNull { abs(ref.xs[it] - touched) }
        if (selected >= 0 && ref != null && refIndex != null) {
            val hx = ref.xs[refIndex]; val px = x(hx)
            canvas.drawLine(px, pt, px, pb, markerPaint)
            val tip = ArrayList<String>()
            tip.add("%02d:%02d".format(hx.toInt(), ((hx - hx.toInt()) * 60).toInt()))
            for (l in data) {
                val i = l.xs.indices.minByOrNull { abs(l.xs[it] - hx) } ?: continue
                if (abs(l.xs[i] - hx) > 0.6f) continue   // this line doesn't cover that time
                dotPaint.color = l.color
                canvas.drawCircle(px, y(l.ys[i]), 4 * dp, dotPaint)
                tip.add("${l.title}  ${fmtValue(l.ys[i])}")
            }
            drawTip(canvas, px, tip)
        }
    }
}

/** Month / year / total chart: grouped bars per day, month or year. */
class BarChartView(context: Context, attrs: AttributeSet? = null) : ChartView(context, attrs) {
    class Bars(val title: String, val color: Int, val values: FloatArray)

    private var labels: List<String> = emptyList()
    private var bars: List<Bars> = emptyList()
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setBars(categoryLabels: List<String>, b: List<Bars>) {
        labels = categoryLabels; bars = b; selected = -1; invalidate()
        contentDescription = if (bars.isEmpty() || labels.isEmpty()) emptyText else "Bar chart. " + bars.joinToString(" ") { bar ->
            val i = bar.values.indices.maxByOrNull { bar.values[it] } ?: 0
            "${bar.title}: total %.0f $unit, most %.1f $unit on ${labels.getOrElse(i) { "" }}.".format(bar.values.sum(), bar.values.getOrElse(i) { 0f })
        }
    }

    override fun indexAt(x: Float): Int {
        if (labels.isEmpty()) return -1
        val i = ((x - pl) / ((pr - pl) / labels.size)).toInt()
        return i.coerceIn(0, labels.size - 1)
    }

    override fun onDraw(canvas: Canvas) {
        if (labels.isEmpty() || bars.isEmpty()) { drawEmpty(canvas); return }
        scale(bars.minOf { it.values.minOrNull() ?: 0f }, bars.maxOf { it.values.maxOrNull() ?: 0f }, null)
        layoutPlot()
        drawGrid(canvas)
        val n = labels.size
        val group = (pr - pl) / n
        val bw = max(1.5f * dp, group * 0.78f / bars.size)
        val every = max(1, ceil(n / 8.0).toInt())
        val zero = y(max(yMin, 0f))
        for (i in 0 until n) {
            val gx = pl + group * i + (group - bw * bars.size) / 2
            bars.forEachIndexed { s, b ->
                val v = b.values.getOrElse(i) { 0f }
                barPaint.color = b.color
                barPaint.alpha = if (selected >= 0 && selected != i) 110 else 255
                rect.set(gx + s * bw, min(y(v), zero), gx + (s + 1) * bw - 0.5f * dp, max(y(v), zero))
                canvas.drawRoundRect(rect, 2 * dp, 2 * dp, barPaint)
            }
            if (i % every == 0) {
                val w = textPaint.measureText(labels[i])
                canvas.drawText(labels[i], pl + group * i + (group - w) / 2, height - paddingBottom - 2 * dp, textPaint)
            }
        }
        if (selected in labels.indices) {
            val tip = ArrayList<String>()
            tip.add(labels[selected])
            bars.forEach { tip.add("${it.title}  ${fmtValue(it.values.getOrElse(selected) { 0f })}") }
            drawTip(canvas, pl + group * (selected + 0.5f), tip)
        }
    }
}
