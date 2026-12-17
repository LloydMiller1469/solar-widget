package com.solarwidget.sunsynk

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp

/** What the battery should do for the rest of the day, using the solar forecast. */
sealed class ChargePlan {
    /** Expected to be full at [at]. */
    data class FullAt(val at: Long) : ChargePlan()
    /** Won't be full today: should reach about [soc]% around [at]. */
    data class Peaks(val soc: Double, val at: Long) : ChargePlan()
}

/**
 * Looks ahead in 5-minute steps: forecast solar, minus typical home use, limited to what the battery
 * has been seen to take. The forecast is nudged towards what the panels are actually making now,
 * and that nudge fades over about two hours (clouds now don't mean clouds all afternoon).
 */
object ChargeForecast {

    private const val STEP_MS = 5 * 60_000L

    /** Called after every refresh: a smoothed home use and the highest charge rate seen recently. */
    fun learn(p: Prefs, s: Snapshot) {
        if (!s.loadW.isNaN() && s.loadW >= 0) {
            val kw = (s.loadW / 1000.0).toFloat()
            p.avgHomeKw = if (p.avgHomeKw <= 0f) kw else p.avgHomeKw + (kw - p.avgHomeKw) * 0.25f
        }
        val charge = if (s.charging) (abs(s.battW) / 1000.0).toFloat() else 0f
        // Slowly forget old peaks (about 5% a day at a 15-minute refresh) so a changed setting is picked up.
        p.maxChargeKw = maxOf(charge, p.maxChargeKw * 0.9995f)
    }

    fun plan(p: Prefs, s: Snapshot, now: Long = System.currentTimeMillis()): ChargePlan? =
        plan(s, p.batteryKwh, Forecasts.cached(p), p.avgHomeKw.toDouble(), p.maxChargeKw.toDouble(), now)

    /** [path], if given, receives the expected level (time, %) every 5 minutes. */
    fun plan(s: Snapshot, batteryKwh: Float, f: SolarForecast?, avgHomeKw: Double, maxChargeKw: Double, now: Long,
             path: MutableList<Pair<Long, Double>>? = null): ChargePlan? {
        if (f == null || batteryKwh <= 0f || s.soc.isNaN() || s.soc >= 99 || !s.charging) return null
        val battKw = abs(s.battW) / 1000.0
        val pvKw = s.pvW / 1000.0
        // Charging mostly from the grid (a timer, for example): the sun doesn't decide this.
        if (pvKw < battKw * 0.5) return null

        val today = f.dayPoints(LocalDate.now())
        val sunset = today.lastOrNull { it.kw > 0.05f }?.t ?: return null
        if (now >= sunset) return null

        // How far the forecast is off right now, faded out over about two hours.
        val fcNow = powerAt(today, now)
        val ratio = if (fcNow > 0.3) (pvKw / fcNow).coerceIn(0.3, 1.6) else 1.0

        // Home use: the smoothed figure, or the current one if there's nothing learned yet.
        val home = if (avgHomeKw > 0) avgHomeKw else s.loadW / 1000.0
        // Charge limit: if solar is spilling to the grid while charging, the battery is already at its limit.
        val exporting = s.exporting && abs(s.gridW) > 200
        val cap = if (exporting) battKw else maxOf(battKw, maxChargeKw, 0.5)

        var soc = s.soc
        var best = soc; var bestAt = now
        var t = now
        val end = minOf(sunset, now + 18 * 3_600_000L)
        while (t < end) {
            val k = 1 + (ratio - 1) * exp(-(t - now) / 7_200_000.0)
            var charge = (powerAt(today, t) * k - home).coerceIn(0.0, cap)
            if (soc >= 95) charge *= 0.5            // batteries slow down near full
            soc += charge * (STEP_MS / 3_600_000.0) / batteryKwh * 100
            t += STEP_MS
            path?.add(t to soc.coerceAtMost(100.0))
            if (soc >= 99.5) return ChargePlan.FullAt(t)
            if (soc > best + 0.05) { best = soc; bestAt = t }
        }
        return ChargePlan.Peaks(best.coerceAtMost(99.0), bestAt)
    }

    /** The expected battery level for the rest of today, drawn dashed on the battery chart. */
    class Projection(val xs: FloatArray, val ys: FloatArray, val label: String?)

    /**
     * From the last reading ([startHour], [startSoc]) to midnight. Discharging uses the current rate down to
     * the "Battery stops at" level, the same as the "time left" estimate. Charging uses the forecast plan when
     * there is one, otherwise the current rate up to full.
     */
    fun project(p: Prefs, s: Snapshot, startHour: Float, startSoc: Float, now: Long = System.currentTimeMillis()): Projection? {
        val kwh = p.batteryKwh
        if (s.soc.isNaN() || kwh <= 0f || abs(s.battW) < 50) return null
        val zone = ZoneId.systemDefault()
        val dayStart = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
        fun hour(t: Long) = ((t - dayStart) / 3_600_000.0).toFloat()
        fun clock(t: Long): String {
            val tomorrow = Instant.ofEpochMilli(t).atZone(zone).toLocalDate() != LocalDate.now()
            return hhmm(t) + if (tomorrow) " tomorrow" else ""
        }
        val kw = abs(s.battW) / 1000.0
        val xs = arrayListOf(startHour); val ys = arrayListOf(startSoc)
        val label: String?
        if (s.discharging) {
            val reserve = p.batteryReserve.toFloat()
            if (startSoc <= reserve) return Projection(xs.toFloatArray(), ys.toFloatArray(), "At the lowest level (${p.batteryReserve}%)")
            val hoursLeft = (startSoc - reserve) / 100.0 * kwh / kw
            val endHour = minOf(24f, startHour + hoursLeft.toFloat())
            xs.add(endHour); ys.add((startSoc - (endHour - startHour) * kw / kwh * 100).toFloat().coerceAtLeast(reserve))
            val reachAt = now + (hoursLeft * 3_600_000).toLong()
            label = if (hoursLeft > 48) null else "${p.batteryReserve}% around ${clock(reachAt)} at current use"
        } else if (s.charging) {
            val path = ArrayList<Pair<Long, Double>>()
            val plan = plan(s, kwh, Forecasts.cached(p), p.avgHomeKw.toDouble(), p.maxChargeKw.toDouble(), now, path)
            if (plan != null) {
                val offset = startSoc - s.soc.toFloat()     // join the line onto the chart
                path.filter { hour(it.first) in startHour..24f }.forEach { xs.add(hour(it.first)); ys.add((it.second + offset).toFloat().coerceIn(0f, 100f)) }
                label = when (plan) {
                    is ChargePlan.FullAt -> "Full around ${hhmm(plan.at)}"
                    is ChargePlan.Peaks -> "Up to ${plan.soc.toInt()}% around ${hhmm(plan.at)}"
                }
            } else {
                val hoursToFull = (100 - startSoc) / 100.0 * kwh / kw
                val endHour = minOf(24f, startHour + hoursToFull.toFloat())
                xs.add(endHour); ys.add((startSoc + (endHour - startHour) * kw / kwh * 100).toFloat().coerceAtMost(100f))
                label = if (hoursToFull > 24) null else "Full around ${clock(now + (hoursToFull * 3_600_000).toLong())} at the current rate"
            }
        } else return null
        return Projection(xs.toFloatArray(), ys.toFloatArray(), label)
    }

    /**
     * Today's battery-level chart lines: the readings, a dashed estimate for the rest of the day and a faint
     * line at the cut-off level. Also returns the estimate in words. Used by History and the battery panel.
     */
    fun batteryLines(p: Prefs, xs: FloatArray, ys: FloatArray, color: Int, outline: Int): Pair<List<LineChartView.Line>, String?> {
        val lines = arrayListOf(LineChartView.Line("Battery", color, xs, ys, true))
        var est: String? = null
        if (xs.isNotEmpty()) {
            p.snapshot?.let { project(p, it, xs.last(), ys.last()) }?.let { pr ->
                if (pr.xs.size > 1) lines.add(LineChartView.Line("Estimate", color, pr.xs, pr.ys, false, dashed = true))
                est = pr.label
            }
        }
        val r = p.batteryReserve.toFloat()
        if (r > 0f) lines.add(LineChartView.Line("Stops at ${p.batteryReserve}%", outline,
            floatArrayOf(0f, 24f), floatArrayOf(r, r), false, dashed = true))
        return lines to est
    }

    /** Forecast power (kW) at a moment, between the forecast's points. */
    private fun powerAt(pts: List<FcPoint>, t: Long): Double {
        if (pts.isEmpty()) return 0.0
        val i = pts.indexOfFirst { it.t >= t }
        if (i <= 0) return (if (i == 0) pts[0].kw else 0f).toDouble()
        val a = pts[i - 1]; val b = pts[i]
        val f = (t - a.t).toDouble() / (b.t - a.t).coerceAtLeast(1)
        return a.kw + (b.kw - a.kw) * f
    }

    fun hhmm(ms: Long): String {
        val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime()
        return "%02d:%02d".format(t.hour, t.minute / 5 * 5)
    }
}
