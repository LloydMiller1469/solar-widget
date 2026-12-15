package com.solarwidget.sunsynk

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** One reading of the system, cached so the widget can draw instantly. */
data class Snapshot(
    val plantName: String,
    val soc: Double,
    val pvW: Double,
    val loadW: Double,
    val gridW: Double,
    val battW: Double,
    val charging: Boolean,
    val discharging: Boolean,
    val importing: Boolean,
    val exporting: Boolean,
    val pvTodayKwh: Double?,
    val fetchedAt: Long
) {
    val socText: String get() = if (soc.isNaN()) "--%" else "${soc.roundToInt()}%"

    val batteryStatus: String
        get() = when {
            charging && abs(battW) > 5 -> "Charging ${power(battW)}"
            discharging && abs(battW) > 5 -> "Discharging ${power(battW)}"
            else -> "Idle"
        }

    /** "+2.2 kW" while charging, "−1.1 kW" while discharging. */
    val batteryShort: String
        get() = when {
            charging && abs(battW) > 5 -> "+${power(battW)}"
            discharging && abs(battW) > 5 -> "\u2212${power(battW)}"
            else -> "Idle"
        }

    val gridStatus: String
        get() = when {
            importing && abs(gridW) > 5 -> "Importing"
            exporting && abs(gridW) > 5 -> "Exporting"
            else -> "Grid"
        }

    fun toJson(): String = JSONObject().apply {
        put("plantName", plantName); put("soc", if (soc.isNaN()) -1.0 else soc)
        put("pvW", pvW); put("loadW", loadW); put("gridW", gridW); put("battW", battW)
        put("charging", charging); put("discharging", discharging)
        put("importing", importing); put("exporting", exporting)
        if (pvTodayKwh != null) put("pvTodayKwh", pvTodayKwh)
        put("fetchedAt", fetchedAt)
    }.toString()

    companion object {
        fun fromJson(s: String?): Snapshot? = try {
            if (s.isNullOrBlank()) null else JSONObject(s).let { j ->
                Snapshot(
                    plantName = j.optString("plantName"),
                    soc = j.optDouble("soc", -1.0).let { if (it < 0) Double.NaN else it },
                    pvW = j.optDouble("pvW"), loadW = j.optDouble("loadW"),
                    gridW = j.optDouble("gridW"), battW = j.optDouble("battW"),
                    charging = j.optBoolean("charging"), discharging = j.optBoolean("discharging"),
                    importing = j.optBoolean("importing"), exporting = j.optBoolean("exporting"),
                    pvTodayKwh = if (j.has("pvTodayKwh")) j.optDouble("pvTodayKwh") else null,
                    fetchedAt = j.optLong("fetchedAt")
                )
            }
        } catch (e: Exception) { null }

        /** 850 -> "850 W", 2430 -> "2.4 kW" */
        fun power(w: Double): String {
            val a = abs(w)
            return if (a >= 1000) "%.1f kW".format(a / 1000) else "${a.roundToInt()} W"
        }
    }
}
