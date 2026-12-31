package com.solarwidget.sunsynk

import java.time.LocalDate
import java.time.Year
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Period(val path: String) { DAY("day"), MONTH("month"), YEAR("year"), TOTAL("total") }

/** What a series means, worked out from Sunsynk's label. */
enum class Role(val title: String, val colorRes: Int) {
    SOLAR("Solar", R.color.chart_solar),
    HOME("Home", R.color.chart_home),
    BATTERY("Battery", R.color.chart_battery),
    CHARGE("Charged", R.color.chart_battery),
    DISCHARGE("Discharged", R.color.chart_discharge),
    GRID("Grid", R.color.chart_grid),
    IMPORT("Grid in", R.color.chart_grid),
    EXPORT("Grid out", R.color.chart_export),
    SOC("Battery level", R.color.chart_battery),
    OTHER("Other", R.color.chart_other);

    companion object {
        fun of(label: String): Role {
            val l = label.lowercase(Locale.ROOT)
            return when {
                "soc" in l -> SOC
                "pv" in l || "solar" in l || "production" in l -> SOLAR
                "load" in l || "consum" in l -> HOME
                "export" in l || "sell" in l -> EXPORT
                "import" in l || "buy" in l -> IMPORT
                "discharg" in l -> DISCHARGE
                "charg" in l -> CHARGE
                "batt" in l -> BATTERY
                "grid" in l -> GRID
                else -> OTHER
            }
        }
    }
}

/** One series from the history endpoints: x keys as Sunsynk sent them, plus values. */
data class HistSeries(val label: String, val unit: String, val role: Role, val keys: List<String>, val values: FloatArray)

/** The date being viewed for each period. */
data class HistoryDate(val period: Period, val day: LocalDate) {
    fun apiDate(): String? = when (period) {
        Period.DAY -> day.toString()
        Period.MONTH -> YearMonth.from(day).toString()
        Period.YEAR -> Year.from(day).toString()
        Period.TOTAL -> null
    }

    fun title(): String {
        val today = LocalDate.now()
        return when (period) {
            Period.DAY -> when (day) {
                today -> "Today, " + day.format(DateTimeFormatter.ofPattern("d MMM"))
                today.minusDays(1) -> "Yesterday"
                else -> day.format(DateTimeFormatter.ofPattern("EEE d MMM"))
            }
            Period.MONTH -> day.format(DateTimeFormatter.ofPattern("MMMM yyyy"))
            Period.YEAR -> day.year.toString()
            Period.TOTAL -> "All time"
        }
    }

    fun previous() = copy(day = when (period) {
        Period.DAY -> day.minusDays(1)
        Period.MONTH -> day.minusMonths(1)
        Period.YEAR -> day.minusYears(1)
        Period.TOTAL -> day
    })

    fun next() = copy(day = when (period) {
        Period.DAY -> day.plusDays(1)
        Period.MONTH -> day.plusMonths(1)
        Period.YEAR -> day.plusYears(1)
        Period.TOTAL -> day
    })

    fun hasNext(): Boolean {
        val today = LocalDate.now()
        return when (period) {
            Period.DAY -> day.isBefore(today)
            Period.MONTH -> YearMonth.from(day).isBefore(YearMonth.from(today))
            Period.YEAR -> day.year < today.year
            Period.TOTAL -> false
        }
    }
}

object Keys {
    private val hhmm = Regex("(\\d{1,2}):(\\d{2})")
    private val ymd = Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})")
    private val ym = Regex("(\\d{4})-(\\d{1,2})")
    private val y = Regex("(\\d{4})")

    /** Hours since midnight for a day-chart key such as "13:45" or "2026-12-15 13:45:00". */
    fun hours(key: String): Float? {
        val m = hhmm.findAll(key).lastOrNull() ?: return null
        return m.groupValues[1].toInt() + m.groupValues[2].toInt() / 60f
    }

    /** Short label for a bar: day of month, month name, or year. */
    fun barLabel(period: Period, key: String): String {
        ymd.find(key)?.let { m ->
            return if (period == Period.MONTH) m.groupValues[3].toInt().toString()
            else monthName(m.groupValues[2].toInt())
        }
        ym.find(key)?.let { m -> if (period != Period.TOTAL) return monthName(m.groupValues[2].toInt()) }
        y.find(key)?.let { m -> return m.groupValues[1] }
        return key
    }

    /** A fuller label for one bar, for "Best day": "Sat 12 Dec", "March 2026", "2025". */
    fun longLabel(period: Period, key: String): String {
        ymd.find(key)?.let { m ->
            val d = runCatching { java.time.LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
            if (d != null) return if (period == Period.MONTH) d.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))
                else d.format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()))
        }
        ym.find(key)?.let { m -> if (period != Period.TOTAL) return java.time.Month.of(m.groupValues[2].toInt().coerceIn(1, 12))
            .getDisplayName(java.time.format.TextStyle.FULL, Locale.getDefault()) + " " + m.groupValues[1] }
        y.find(key)?.let { m -> return m.groupValues[1] }
        return barLabel(period, key)
    }

    private fun monthName(m: Int) =
        java.time.Month.of(m.coerceIn(1, 12)).getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault())
}
