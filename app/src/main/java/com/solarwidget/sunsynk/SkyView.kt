package com.solarwidget.sunsynk

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.sin

/**
 * The sky behind Home: colours for the time of day and the weather, the sun's path from sunrise to sunset
 * (the part already gone filled in gold), the sun or moon on it, and clouds, rain or a storm from the forecast.
 * [topInset] lets it reach up behind the status bar; everything else is measured from below that.
 */
class SkyView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    var state: SkyState? = null
        set(v) { field = v; contentDescription = v?.describe(); rebuild() }
    var darkTheme = false
        set(v) { field = v; rebuild() }
    var surface = Color.WHITE
        set(v) { field = v; rebuild() }
    var topInset = 0
        set(v) { field = v; rebuild() }
    /** Where the sky starts fading into the page, measured from below the status bar. */
    var fadeFrom = 300 * d
        set(v) { field = v; rebuild() }

    /** 0 at the top of the page, 1 once you've scrolled a little: the times fade so they don't sit under the name. */
    var scrollFade = 0f
        set(v) { if (v != field) { field = v; invalidate() } }

    /** A shorter sky for large text and short screens. */
    var compact = false
        set(v) { field = v; invalidate() }
    /** For the widget: no times, no fade, the horizon near the bottom edge. */
    var bare = false
        set(v) { field = v; rebuild() }

    // Extras on the path
    /** When the panels really start and stop, as places on the day's path. */
    var solarTicks: Pair<Float, Float>? = null
        set(v) { field = v; invalidate() }
    /** A label on the horizon, such as today's expected kWh. */
    var pill: String? = null
        set(v) { field = v; invalidate() }
    /** By night: where the battery reaches its cut-off, and the label for it. */
    var battMark: Pair<Float, String>? = null
        set(v) { field = v; invalidate() }
    /** By night: the battery lasts past sunrise. */
    var lastsPast = false
        set(v) { field = v; invalidate() }

    /** The horizon, and how high the sun's path climbs above it (below the status bar). */
    val horizonDp get() = if (compact) 104f else 138f
    private val horizon get() = if (bare) height - 8 * d else topInset + horizonDp * d
    private val peak get() = if (bare) 12 * d else topInset + (if (compact) 22 else 32) * d

    private val bg = Paint()
    private val fade = Paint()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f * d; pathEffect = DashPathEffect(floatArrayOf(4 * d, 6 * d), 0f) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * sp; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * sp }
    private val path = Path()

    // ---------- Colours ----------
    private fun pal(vararg p: Pair<Float, Int>) = p.toList()
    private fun skyStops(s: SkyState): List<Pair<Float, Int>> {
        val clear = pal(0f to 0xFF4E97E6.toInt(), .55f to 0xFF9CCAF3.toInt(), 1f to 0xFFDDEEFB.toInt())
        val grey = pal(0f to 0xFF8FA6C2.toInt(), .55f to 0xFFC3D0DE.toInt(), 1f to 0xFFE6EBF0.toInt())
        val storm = pal(0f to 0xFF2B3550.toInt(), .55f to 0xFF46526C.toInt(), 1f to 0xFF6E7A92.toInt())
        val dawn = pal(0f to 0xFF6F8FD0.toInt(), .45f to 0xFFE9A9B6.toInt(), .8f to 0xFFFFD2A8.toInt(), 1f to 0xFFFFE8CF.toInt())
        val dusk = pal(0f to 0xFF4D4A8F.toInt(), .4f to 0xFFC76A8A.toInt(), .75f to 0xFFF59A6E.toInt(), 1f to 0xFFFFD1A3.toInt())
        val night = pal(0f to 0xFF0A1430.toInt(), .6f to 0xFF1C2E58.toInt(), 1f to 0xFF33476F.toInt())
        val w = s.weather
        fun greyed(p: List<Pair<Float, Int>>, by: Float) = p.map { (o, c) -> o to ColorUtils.blendARGB(c, colourAt(grey, o), by) }
        val base = when (s.time) {
            SkyTime.NIGHT -> night
            SkyTime.DAWN -> if (w == SkyWeather.STORM) storm else if (w == SkyWeather.RAIN || w == SkyWeather.CLOUDY) greyed(dawn, .55f) else dawn
            SkyTime.SUNSET -> if (w == SkyWeather.STORM) storm else if (w == SkyWeather.RAIN || w == SkyWeather.CLOUDY) greyed(dusk, .55f) else dusk
            SkyTime.DAY -> when (w) { SkyWeather.STORM -> storm; SkyWeather.RAIN, SkyWeather.CLOUDY -> grey; else -> clear }
        }
        // Dark theme: deeper versions of the same skies.
        return if (darkTheme && s.time != SkyTime.NIGHT) base.map { (o, c) -> o to ColorUtils.blendARGB(c, 0xFF0B0F14.toInt(), .5f) } else base
    }
    private fun colourAt(p: List<Pair<Float, Int>>, o: Float): Int {
        val i = p.indexOfFirst { it.first >= o }
        if (i < 0) return p.last().second
        if (i == 0) return p.first().second
        val (o0, c0) = p[i - 1]; val (o1, c1) = p[i]
        return ColorUtils.blendARGB(c0, c1, (o - o0) / (o1 - o0))
    }
    private var skyCols: List<Pair<Float, Int>> = emptyList()
    private fun skyAt(y: Float) = if (skyCols.isEmpty()) surface else colourAt(skyCols, (y / (if (bare) height.toFloat().coerceAtLeast(1f) else topInset + fadeFrom)).coerceIn(0f, 1f))

    /** True when the name and sentence sit on a dark sky (in the light theme they then turn white). */
    val headerOnDark: Boolean get() = state?.let { !darkTheme && (it.night || it.weather == SkyWeather.STORM) } ?: false
    /** True when the top of the sky, behind the status bar, is dark enough for light status icons. */
    val topIsDark: Boolean get() = darkTheme || (skyCols.isNotEmpty() && ColorUtils.calculateLuminance(skyCols.first().second) < 0.5)
    private val onDark get() = darkTheme || headerOnDark

    private fun rebuild() {
        val s = state ?: return invalidate()
        skyCols = skyStops(s)
        val bottom = if (bare) height.toFloat().coerceAtLeast(1f) else topInset + fadeFrom
        bg.shader = LinearGradient(0f, 0f, 0f, bottom, skyCols.map { it.second }.toIntArray(), skyCols.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP)
        fade.shader = LinearGradient(0f, bottom, 0f, bottom + 110 * d, ColorUtils.setAlphaComponent(surface, 0), surface, Shader.TileMode.CLAMP)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = rebuild()

    // ---------- Drawing ----------
    private val x0 get() = (if (bare) 16 else 26) * d
    /** The path stays phone-width on wide screens, over the left side. */
    private val x1 get() = minOf(width - x0, x0 + 440 * d)
    private fun arcX(t: Float) = x0 + (x1 - x0) * t
    private fun arcY(t: Float) = horizon - (horizon - peak) * sin(PI * t).toFloat()

    private val rnd = java.util.Random(5)
    private val stars = List(60) { floatArrayOf(rnd.nextFloat(), rnd.nextFloat(), 0.8f + rnd.nextFloat() * 0.9f, 0.35f + rnd.nextFloat() * 0.65f) }
    private val drops = java.util.Random(3).let { r -> List(80) { floatArrayOf(r.nextFloat(), r.nextFloat()) } }

    override fun onDraw(c: Canvas) {
        val s = state ?: return
        val w = width.toFloat(); val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, bg)
        val now = SystemClock.uptimeMillis()
        val moving = ValueAnimator.areAnimatorsEnabled()
        val phase = if (moving) now else 0L

        if (s.night) {
            dot.color = Color.WHITE
            stars.forEach { (fx, fy, r, a) ->
                dot.alpha = (a * 255).toInt()
                c.drawCircle(fx * w, topInset + 6 * d + fy * (horizon - topInset - 14 * d), r * d, dot)
            }
        }

        val pathCol = if (onDark) Color.WHITE else 0xFFB8902F.toInt()
        // Horizon and the dashed path
        stroke.color = pathCol; stroke.alpha = 110; stroke.strokeWidth = 1.5f * d
        c.drawLine(0f, horizon, w, horizon, stroke)
        path.reset(); for (i in 0..60) { val t = i / 60f; if (i == 0) path.moveTo(arcX(t), arcY(t)) else path.lineTo(arcX(t), arcY(t)) }
        dash.color = pathCol; dash.alpha = 150
        c.drawPath(path, dash)

        // The part of the day (or night) already gone
        val t = s.arc
        if (t > 0f) {
            val gold = if (s.night) 0xFFC9D3F0.toInt() else when (s.weather) {
                SkyWeather.STORM -> 0xFFA89A7A.toInt(); SkyWeather.CLOUDY, SkyWeather.RAIN -> 0xFFF2D79A.toInt()
                else -> if (s.time == SkyTime.SUNSET) 0xFFFFB070.toInt() else 0xFFFFC955.toInt()
            }
            path.reset(); path.moveTo(x0, horizon)
            val n = (60 * t).toInt().coerceAtLeast(1)
            for (i in 0..n) { val u = t * i / n; path.lineTo(arcX(u), arcY(u)) }
            path.lineTo(arcX(t), horizon); path.close()
            fill.shader = LinearGradient(0f, peak, 0f, horizon, ColorUtils.setAlphaComponent(gold, if (s.night) 70 else 190), ColorUtils.setAlphaComponent(gold, 0), Shader.TileMode.CLAMP)
            c.drawPath(path, fill); fill.shader = null
            path.reset(); for (i in 0..n) { val u = t * i / n; if (i == 0) path.moveTo(arcX(u), arcY(u)) else path.lineTo(arcX(u), arcY(u)) }
            stroke.color = if (s.night) 0xFFE9EEFF.toInt() else 0xFFF0A63A.toInt(); stroke.alpha = 255; stroke.strokeWidth = 3 * d
            c.drawPath(path, stroke)
        }

        // Sun or moon
        val sx = arcX(t); val sy = arcY(t)
        if (s.night) {
            glow.shader = RadialGradient(sx, sy, 44 * d, 0x8CDDE6FF.toInt(), 0x00DDE6FF, Shader.TileMode.CLAMP)
            c.drawCircle(sx, sy, 44 * d, glow)
            dot.color = 0xFFF1F3FF.toInt(); c.drawCircle(sx, sy, 14 * d, dot)
            dot.color = skyAt(sy); c.drawCircle(sx + 6.5f * d, sy - 4.5f * d, 12 * d, dot)
        } else {
            val g = when (s.weather) { SkyWeather.STORM -> 0f; SkyWeather.RAIN -> .4f; SkyWeather.CLOUDY -> .55f; SkyWeather.PARTLY -> .9f; else -> 1f }
            if (g > 0f) {
                glow.shader = RadialGradient(sx, sy, 56 * d, intArrayOf(ColorUtils.setAlphaComponent(0xFFFFF2B8.toInt(), (255 * g).toInt()),
                    ColorUtils.setAlphaComponent(0xFFFFD66B.toInt(), (200 * g).toInt()), 0x00FFD66B), floatArrayOf(0f, .4f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(sx, sy, 56 * d, glow)
            }
            if (s.weather == SkyWeather.STORM) {
                stroke.color = 0xFFFFE39A.toInt(); stroke.strokeWidth = 2.5f * d; c.drawCircle(sx, sy, 8 * d, stroke)
            } else {
                dot.color = 0xFFFFD95E.toInt(); c.drawCircle(sx, sy, 15 * d, dot)
                stroke.color = 0xFFFFF7D6.toInt(); stroke.strokeWidth = 3 * d; c.drawCircle(sx, sy, 15 * d, stroke)
            }
        }

        // Weather
        val drift = { speed: Float, base: Float -> val span = w + 220 * d; ((base * span + phase * speed * d / 1000f) % span) - 110 * d }
        val night = s.night
        when (s.weather) {
            SkyWeather.PARTLY -> {
                cloud(c, drift(4f, .62f), topInset + 112 * d, .55f, Color.WHITE, if (night) 70 else 190)
                cloud(c, drift(3f, .08f), topInset + 64 * d, .7f, Color.WHITE, if (night) 60 else 170)
            }
            SkyWeather.CLOUDY, SkyWeather.RAIN -> {
                val rain = s.weather == SkyWeather.RAIN
                val c1 = if (night) 0xFF3A4A70.toInt() else if (rain) 0xFFB7C1CF.toInt() else 0xFFF3F5F8.toInt()
                val c2 = if (night) 0xFF2F3E62.toInt() else if (rain) 0xFFA7B2C2.toInt() else 0xFFE5EAF0.toInt()
                if (rain) rain(c, w, phase)
                cloud(c, drift(3f, .05f), topInset + 70 * d, 1.15f, c2, 235)
                cloud(c, drift(4f, .55f), topInset + 98 * d, .9f, c2, 225)
                cloud(c, sx - 40 * d, sy + 8 * d, 1f, c1, 230)         // one over the sun
                cloud(c, drift(2.5f, .8f), topInset + 46 * d, .8f, c1, 215)
            }
            SkyWeather.STORM -> {
                rain(c, w, phase)
                val c1 = if (night) 0xFF262F45.toInt() else 0xFF4A556C.toInt()
                val c2 = if (night) 0xFF303A52.toInt() else 0xFF56627A.toInt()
                cloud(c, drift(3f, .0f), topInset + 54 * d, 1.6f, c2, 242)
                cloud(c, drift(3.5f, .45f), topInset + 36 * d, 1.7f, c1, 245)
                cloud(c, drift(2.5f, .2f), topInset + 104 * d, 1.1f, c2, 230)
                cloud(c, drift(4f, .7f), topInset + 98 * d, 1f, c1, 230)
                bolt(c, w * .66f, topInset + 70 * d)
            }
            SkyWeather.CLEAR -> if (!night) cloud(c, drift(3f, .7f), topInset + 118 * d, .5f, Color.WHITE, 180)
        }

        extras(c, s, w)

        // Times at each end of the path
        if (bare) { if (moving && isShown && s.weather != SkyWeather.CLEAR) postInvalidateDelayed(40); return }
        val ink = if (onDark) Color.WHITE else 0xFF3F3415.toInt()
        val keep = 1f - scrollFade
        big.color = ColorUtils.setAlphaComponent(ink, (255 * keep).toInt())
        small.color = ColorUtils.setAlphaComponent(ink, ((if (onDark) 195 else 200) * keep).toInt())
        big.textAlign = Paint.Align.LEFT; small.textAlign = Paint.Align.LEFT
        c.drawText(s.left, 18 * d, horizon + 17 * d, big); c.drawText(s.leftWord, 18 * d, horizon + 31 * d, small)
        big.textAlign = Paint.Align.RIGHT; small.textAlign = Paint.Align.RIGHT
        val rx = x1 + 8 * d
        c.drawText(s.right, rx, horizon + 17 * d, big); c.drawText(s.rightWord, rx, horizon + 31 * d, small)

        // Into the page
        if (!bare) c.drawRect(0f, topInset + fadeFrom, w, h, fade)

        if (moving && isShown && s.weather != SkyWeather.CLEAR) postInvalidateDelayed(40)
    }

    private val pillBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * sp; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textAlign = Paint.Align.CENTER }

    private fun pillAt(c: Canvas, cx: Float, cy: Float, text: String, bgCol: Int, fg: Int) {
        val w = pillText.measureText(text) + 22 * d
        val x = cx.coerceIn(w / 2 + 6 * d, width - w / 2 - 6 * d)
        pillBg.color = bgCol
        c.drawRoundRect(x - w / 2, cy - 12 * d, x + w / 2, cy + 12 * d, 12 * d, 12 * d, pillBg)
        pillText.color = fg
        c.drawText(text, x, cy + 4.3f * d, pillText)
    }

    /** Solar hours and expected kWh by day; the battery's cut-off by night. */
    private fun extras(c: Canvas, s: SkyState, w: Float) {
        if (!s.night) {
            solarTicks?.let { (a, b) ->
                for (u in floatArrayOf(a, b)) {
                    val x = arcX(u); val y = arcY(u)
                    dash.color = 0xFFC9962F.toInt(); dash.alpha = 200
                    c.drawLine(x, y, x, horizon, dash)
                    dot.color = Color.WHITE; c.drawCircle(x, y, 5 * d, dot)
                    stroke.color = 0xFFE7A23A.toInt(); stroke.alpha = 255; stroke.strokeWidth = 2.5f * d; c.drawCircle(x, y, 5 * d, stroke)
                }
            }
            // The pill fades with the times as you scroll, so it never sits under the name.
            val k = 1f - scrollFade
            if (!bare && k > 0f) pill?.let {
                pillAt(c, (x0 + x1) / 2, horizon - 16 * d, it,
                    ColorUtils.setAlphaComponent(if (onDark) Color.WHITE else Color.WHITE, ((if (onDark) 0x33 else 0xE0) * k).toInt()),
                    ColorUtils.setAlphaComponent(if (onDark) Color.WHITE else 0xFF5A4100.toInt(), (255 * k).toInt()))
            }
            return
        }
        val amber = 0xFFFFC46B.toInt()
        battMark?.let { (tm, label) ->
            // The stretch the battery still covers, dotted in amber, and a battery where it reaches the cut-off.
            path.reset()
            val n = 40
            for (i in 0..n) { val u = s.arc + (tm - s.arc) * i / n; if (i == 0) path.moveTo(arcX(u), arcY(u)) else path.lineTo(arcX(u), arcY(u)) }
            stroke.color = amber; stroke.alpha = 255; stroke.strokeWidth = 3 * d
            val pe = stroke.pathEffect; stroke.pathEffect = DashPathEffect(floatArrayOf(1 * d, 6 * d), 0f)
            c.drawPath(path, stroke); stroke.pathEffect = pe
            val mx = arcX(tm); val my = arcY(tm)
            dash.color = amber; dash.alpha = 180
            c.drawLine(mx, my + 10 * d, mx, horizon, dash)
            // battery icon
            dot.color = skyAt(my); c.drawRoundRect(mx - 11 * d, my - 7 * d, mx + 9 * d, my + 7 * d, 3.5f * d, 3.5f * d, dot)
            stroke.strokeWidth = 2 * d; c.drawRoundRect(mx - 11 * d, my - 7 * d, mx + 9 * d, my + 7 * d, 3.5f * d, 3.5f * d, stroke)
            dot.color = amber
            c.drawRoundRect(mx + 9.5f * d, my - 2.5f * d, mx + 12 * d, my + 2.5f * d, 1 * d, 1 * d, dot)
            c.drawRoundRect(mx - 8 * d, my - 4 * d, mx - 3.5f * d, my + 4 * d, 1.2f * d, 1.2f * d, dot)
            if (!bare && scrollFade < 1f) pillAt(c, mx, my - 24 * d, label,
                ColorUtils.setAlphaComponent(0xFFFFC46B.toInt(), (242 * (1f - scrollFade)).toInt()), ColorUtils.setAlphaComponent(0xFF3D2600.toInt(), (255 * (1f - scrollFade)).toInt()))
        }
        if (lastsPast && battMark == null && !bare) pillAt(c, x1 - 50 * d, horizon - 16 * d, "Lasts past sunrise", 0xE69BE3AE.toInt(), 0xFF0E3B1E.toInt())
    }

    private fun cloud(c: Canvas, x: Float, y: Float, scale: Float, col: Int, alpha: Int) {
        val k = scale * d
        dot.color = col; dot.alpha = alpha
        c.save(); c.translate(x, y)
        // One shape, so overlapping puffs don't show darker seams.
        path.reset()
        path.addCircle(0f, 0f, 22 * k, Path.Direction.CW); path.addCircle(26 * k, -12 * k, 30 * k, Path.Direction.CW)
        path.addCircle(58 * k, -2 * k, 24 * k, Path.Direction.CW); path.addCircle(84 * k, 6 * k, 18 * k, Path.Direction.CW)
        path.addRoundRect(-4 * k, 0f, 88 * k, 22 * k, 11 * k, 11 * k, Path.Direction.CW)
        path.fillType = Path.FillType.WINDING
        c.drawPath(path, dot)
        c.restore(); dot.alpha = 255
    }

    private fun rain(c: Canvas, w: Float, phase: Long) {
        // Rain stays above the horizon, clear of the name and sentence.
        val top = topInset + 40 * d; val band = horizon - 4 * d - top
        stroke.color = 0xFFC8D3E6.toInt(); stroke.alpha = 140; stroke.strokeWidth = 1.3f * d
        drops.forEach { (fx, fy) ->
            val y = top + ((fy * band + phase * 0.11f * d) % band)
            val x = fx * (w + 20 * d)
            c.drawLine(x, y, x - 6 * d, y + 15 * d, stroke)
        }
    }

    private fun bolt(c: Canvas, x: Float, y: Float) {
        val k = .95f * d
        path.reset(); path.moveTo(x, y)
        path.rLineTo(-14 * k, 34 * k); path.rLineTo(12 * k, 0f); path.rLineTo(-10 * k, 32 * k)
        path.rLineTo(30 * k, -44 * k); path.rLineTo(-13 * k, 0f); path.rLineTo(10 * k, -22 * k); path.close()
        dot.color = 0xFFFFE27A.toInt(); c.drawPath(path, dot)
    }
}
