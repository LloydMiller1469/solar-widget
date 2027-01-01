package com.solarwidget.sunsynk

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

/** Plain-language summaries built from one reading. */
object Insights {

    /**
     * "Full by about 15:35" while charging, "About 7 h left at current use" while discharging.
     * With a solar forecast [plan], charging uses the forecast and may say the battery won't be full today.
     */
    fun estimate(s: Snapshot, batteryKwh: Float, plan: ChargePlan? = null, reserve: Int = 0): String? {
        if (s.soc.isNaN() || abs(s.battW) < 50) return null
        if (batteryKwh <= 0f) return "Add your battery size in Settings for a time estimate"
        when (plan) {
            is ChargePlan.FullAt -> return "Full by about ${ChargeForecast.hhmm(plan.at)}"
            is ChargePlan.Peaks -> return "Not full today: about ${plan.soc.roundToInt()}% by ${ChargeForecast.hhmm(plan.at)}"
            null -> {}
        }
        val kw = abs(s.battW) / 1000.0
        return when {
            s.charging -> {
                if (s.soc >= 99) return "Battery is full"
                val hours = batteryKwh * (100 - s.soc) / 100.0 / kw
                if (hours > 24) "Charging slowly"
                else {
                    val at = LocalTime.now().plusMinutes((hours * 60).toLong())
                    val rounded = at.withMinute(at.minute / 5 * 5)
                    "Full by about " + rounded.format(DateTimeFormatter.ofPattern("HH:mm"))
                }
            }
            s.discharging -> {
                val usable = batteryKwh * (s.soc - reserve) / 100.0
                if (usable <= 0) "At the battery's lowest level (${reserve}%)"
                else "About ${duration(usable / kw)} left at current use" + if (reserve > 0) ", down to ${reserve}%" else ""
            }
            else -> null
        }
    }

    /** Short form for widgets: "Full by 15:35" or "7 h left"; null when there's nothing useful to say. */
    fun shortEstimate(s: Snapshot, batteryKwh: Float, plan: ChargePlan? = null, reserve: Int = 0, now: Long = System.currentTimeMillis()): String? {
        if (s.soc.isNaN() || abs(s.battW) < 50 || batteryKwh <= 0f) return null
        when (plan) {
            is ChargePlan.FullAt -> return "Full by ${ChargeForecast.hhmm(plan.at)}"
            is ChargePlan.Peaks -> return "Up to ${plan.soc.roundToInt()}% today"
            null -> {}
        }
        val kw = abs(s.battW) / 1000.0
        return when {
            s.charging -> {
                if (s.soc >= 99) return "Full"
                val hours = batteryKwh * (100 - s.soc) / 100.0 / kw
                if (hours > 24) return null
                val at = java.time.Instant.ofEpochMilli(s.fetchedAt + (hours * 3_600_000).toLong())
                    .atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                "Full by " + at.withMinute(at.minute / 5 * 5).format(DateTimeFormatter.ofPattern("HH:mm"))
            }
            s.discharging -> {
                val left = batteryKwh * (s.soc - reserve) / 100.0 / kw - (now - s.fetchedAt) / 3_600_000.0
                if (left <= 0) null else "${duration(left)} left"
            }
            else -> null
        }
    }

    /** The small line under the battery card's estimate: "until about 00:00 · stops at 25%", "with forecast". */
    fun cardDetail(s: Snapshot, batteryKwh: Float, plan: ChargePlan? = null, reserve: Int = 0, now: Long = System.currentTimeMillis()): String? {
        if (s.soc.isNaN() || abs(s.battW) < 50 || batteryKwh <= 0f) return null
        if (plan != null) return "with the solar forecast"
        if (!s.discharging) return null
        val left = batteryKwh * (s.soc - reserve) / 100.0 / (abs(s.battW) / 1000.0) - (now - s.fetchedAt) / 3_600_000.0
        if (left <= 0 || left > 24) return if (reserve > 0) "stops at $reserve%" else null
        val at = java.time.Instant.ofEpochMilli(now + (left * 3_600_000).toLong()).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        val until = "until about " + at.withMinute(at.minute / 5 * 5).format(DateTimeFormatter.ofPattern("HH:mm"))
        return if (reserve > 0) "$until · stops at $reserve%" else until
    }

    /**
     * The short detail beside the Home battery card's estimate, without the cut-off (the bar shows it):
     * "until about 23:40", "lasts through the night", "with the solar forecast", "about 2 h 20 min to go".
     */
    /** When the battery reaches [reserve] at the current rate (epoch ms), or null if it isn't draining or won't within two days. */
    fun emptyAt(s: Snapshot, batteryKwh: Float, reserve: Int, now: Long = System.currentTimeMillis()): Long? {
        if (s.soc.isNaN() || !s.discharging || abs(s.battW) < 50 || batteryKwh <= 0f) return null
        val left = batteryKwh * (s.soc - reserve) / 100.0 / (abs(s.battW) / 1000.0) - (now - s.fetchedAt) / 3_600_000.0
        if (left <= 0 || left > 48) return null
        return now + (left * 3_600_000).toLong()
    }

    fun homeDetail(s: Snapshot, batteryKwh: Float, plan: ChargePlan? = null, reserve: Int = 0, now: Long = System.currentTimeMillis()): String? {
        if (s.soc.isNaN() || abs(s.battW) < 50 || batteryKwh <= 0f) return null
        if (plan != null) return "with the solar forecast"
        val kw = abs(s.battW) / 1000.0
        if (s.charging) {
            if (s.soc >= 99) return null
            val hours = batteryKwh * (100 - s.soc) / 100.0 / kw
            return if (hours in 0.05..24.0) "about ${duration(hours)} to go" else null
        }
        if (!s.discharging) return null
        val left = batteryKwh * (s.soc - reserve) / 100.0 / kw - (now - s.fetchedAt) / 3_600_000.0
        if (left <= 0) return null
        val end = java.time.Instant.ofEpochMilli(now + (left * 3_600_000).toLong()).atZone(java.time.ZoneId.systemDefault())
        val today = java.time.LocalDate.now()
        val nowTime = java.time.LocalTime.now()
        // In the evening or at night: does it last until the sun's back (about 07:00)?
        if (nowTime.hour >= 17 || nowTime.hour < 6) {
            val morning = (if (nowTime.hour >= 17) today.plusDays(1) else today).atTime(7, 0).atZone(java.time.ZoneId.systemDefault())
            if (!end.isBefore(morning)) return "lasts through the night"
        }
        if (left > 24) return "more than a day at this rate"
        val t = end.toLocalTime()
        return "until about " + t.withMinute(t.minute / 5 * 5).format(DateTimeFormatter.ofPattern("HH:mm"))
    }

    /** Home battery card: short, with the reason after a dot. "Full by 15:35 · with forecast", "8 h left · down to 25%". */
    fun cardEstimate(s: Snapshot, batteryKwh: Float, plan: ChargePlan? = null, reserve: Int = 0): String? {
        if (s.soc.isNaN() || abs(s.battW) < 50) return null
        if (batteryKwh <= 0f) return "Add battery size in Settings"
        if (s.discharging && s.soc - reserve <= 0) return "At its lowest level ($reserve%)"
        val short = shortEstimate(s, batteryKwh, plan, reserve) ?: return null
        return when {
            plan != null -> "$short · with forecast"
            s.discharging && reserve > 0 -> "$short · down to $reserve%"
            s.discharging -> "$short at this rate"
            else -> short
        }
    }

    fun duration(hours: Double): String {
        val mins = (hours * 60).roundToInt().coerceAtLeast(1)
        return when {
            mins >= 99 * 60 -> "99+ h"
            mins >= 120 -> "${mins / 60} h"
            mins >= 60 -> "${mins / 60} h ${mins % 60} min"
            else -> "$mins min"
        }
    }

    /** "Running on solar and charging the battery." with the source words coloured. */
    fun sentence(s: Snapshot, gridUp: Boolean?, solar: Int, battery: Int, grid: Int): CharSequence {
        val out = SpannableStringBuilder()
        fun add(text: String, color: Int? = null) {
            val start = out.length
            out.append(text)
            if (color != null) {
                out.setSpan(ForegroundColorSpan(color), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(StyleSpan(android.graphics.Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (gridUp == false) { add("Grid is off", grid); add(". ") }

        val sources = ArrayList<Pair<String, Int>>()
        if (s.pvW > 50) sources.add("solar" to solar)
        if (s.discharging && abs(s.battW) > 50) sources.add("the battery" to battery)
        if (s.importing && abs(s.gridW) > 50) sources.add("the grid" to grid)
        val extras = ArrayList<Pair<String, Int>>()
        if (s.charging && abs(s.battW) > 50) extras.add("charging the battery" to battery)
        if (s.exporting && abs(s.gridW) > 50) extras.add("sending power to the grid" to grid)

        if (sources.isEmpty() && extras.isEmpty()) { add("Everything is quiet right now."); return out }
        val parts = ArrayList<Pair<String, Int?>>()
        if (sources.isNotEmpty()) {
            parts.add("Running on " to null)
            sources.forEachIndexed { i, (w, c) ->
                if (i > 0) parts.add((if (i == sources.lastIndex) " and " else ", ") to null)
                parts.add(w to c)
            }
        }
        extras.forEachIndexed { i, (w, c) ->
            val first = sources.isEmpty() && i == 0
            if (!first) parts.add((if (i == extras.lastIndex) " and " else ", ") to null)
            parts.add((if (first) w.replaceFirstChar { it.uppercase() } else w) to c)
        }
        parts.forEach { (t, c) -> add(t, c) }
        add(".")
        return out
    }
}
