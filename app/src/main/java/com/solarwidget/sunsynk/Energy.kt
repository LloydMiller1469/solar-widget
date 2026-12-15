package com.solarwidget.sunsynk

/** Helpers for turning Sunsynk series into chart data and totals. */
object Energy {
    /** Day series come in watts; charts show kW. */
    fun toKw(s: HistSeries): Float = if (s.unit.trim().equals("W", ignoreCase = true)) 1000f else 1f

    /** (hours, kW) points for a day series. */
    fun dayPoints(s: HistSeries): Pair<FloatArray, FloatArray> {
        val div = toKw(s)
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        s.keys.forEachIndexed { i, k ->
            val h = Keys.hours(k) ?: return@forEachIndexed
            xs.add(h); ys.add(s.values[i] / div)
        }
        return xs.toFloatArray() to ys.toFloatArray()
    }

    /** kWh from a power curve: area under the positive part. */
    fun kwh(xs: FloatArray, ys: FloatArray): Float {
        var total = 0f
        for (i in 1 until xs.size) {
            val dt = (xs[i] - xs[i - 1]).coerceIn(0f, 0.5f)
            total += maxOf(0f, ys[i]) * dt
        }
        return total
    }

    val order = listOf(Role.SOLAR, Role.HOME, Role.BATTERY, Role.CHARGE, Role.DISCHARGE, Role.GRID, Role.IMPORT, Role.EXPORT, Role.OTHER)
    fun sorted(list: List<HistSeries>) = list.sortedBy { order.indexOf(it.role).let { i -> if (i < 0) 99 else i } }

    /** A friendly name: our role name, or Sunsynk's label for anything unrecognised. */
    fun title(s: HistSeries) = if (s.role == Role.OTHER) s.label else s.role.title
}
