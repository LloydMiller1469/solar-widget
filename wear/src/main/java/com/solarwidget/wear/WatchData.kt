package com.solarwidget.wear

import android.content.Context
import com.google.android.gms.wearable.DataMap
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** The readings the phone sent, as the watch shows them. */
data class WatchState(
    val plant: String,
    val soc: Double,
    val pvW: Double, val loadW: Double, val gridW: Double, val battW: Double,
    val charging: Boolean, val discharging: Boolean, val importing: Boolean, val exporting: Boolean,
    /** 1 on, 0 off, -1 unknown */
    val gridUp: Int,
    val gridOffSince: Long,
    val fetchedAt: Long,
    val readAt: Long,
    val lowLevel: Int,
    val refreshing: Boolean,
    /** "Full by 15:35" / "7 h left" */
    val est: String,
    /** "Full by about 15:35" / "About 7 h left at current use" */
    val estLong: String,
    val fcOn: Boolean,
    val fcDays: List<String>,
    val fcKwh: List<Float>,
    val fcAt: Long,
) {
    val socInt get() = if (soc.isNaN()) 0 else soc.roundToInt()
    val socText get() = if (soc.isNaN()) "--%" else "$socInt%"
    val stale get() = System.currentTimeMillis() - readAt > 30 * 60_000L
    val gridOff get() = gridUp == 0

    /** What the battery is doing, in a word or two. */
    val status: String get() = when {
        gridOff -> "Grid off" + if (gridOffSince > 0) " since ${hhmm(gridOffSince)}" else ""
        stale -> "No readings since ${hhmm(readAt)}"
        charging && abs(battW) > 50 -> "Charging"
        discharging && abs(battW) > 50 -> "On battery"
        else -> "Idle"
    }

    fun toJson(): String = JSONObject().apply {
        put("plant", plant); put("soc", if (soc.isNaN()) JSONObject.NULL else soc)
        put("pv", pvW); put("load", loadW); put("grid", gridW); put("batt", battW)
        put("charging", charging); put("discharging", discharging); put("importing", importing); put("exporting", exporting)
        put("gridUp", gridUp); put("gridOffSince", gridOffSince); put("fetchedAt", fetchedAt); put("readAt", readAt)
        put("lowLevel", lowLevel); put("refreshing", refreshing); put("est", est); put("estLong", estLong)
        put("fcOn", fcOn); put("fcDays", JSONArray(fcDays)); put("fcKwh", JSONArray(fcKwh.map { it.toDouble() })); put("fcAt", fcAt)
    }.toString()

    companion object {
        fun from(m: DataMap) = WatchState(
            plant = m.getString("plant", ""),
            soc = m.getDouble("soc", Double.NaN),
            pvW = m.getDouble("pv", 0.0), loadW = m.getDouble("load", 0.0),
            gridW = m.getDouble("grid", 0.0), battW = m.getDouble("batt", 0.0),
            charging = m.getBoolean("charging", false), discharging = m.getBoolean("discharging", false),
            importing = m.getBoolean("importing", false), exporting = m.getBoolean("exporting", false),
            gridUp = m.getInt("gridUp", -1), gridOffSince = m.getLong("gridOffSince", 0L),
            fetchedAt = m.getLong("fetchedAt", 0L), readAt = m.getLong("readAt", 0L),
            lowLevel = m.getInt("lowLevel", 20), refreshing = m.getBoolean("refreshing", false),
            est = m.getString("est", ""), estLong = m.getString("estLong", ""),
            fcOn = m.getBoolean("fcOn", false),
            fcDays = m.getStringArray("fcDays")?.toList() ?: emptyList(),
            fcKwh = m.getFloatArray("fcKwh")?.toList() ?: emptyList(),
            fcAt = m.getLong("fcAt", 0L),
        )

        fun fromJson(s: String): WatchState? = try {
            val j = JSONObject(s)
            val days = j.optJSONArray("fcDays") ?: JSONArray()
            val kwh = j.optJSONArray("fcKwh") ?: JSONArray()
            WatchState(
                j.optString("plant"), if (j.isNull("soc")) Double.NaN else j.optDouble("soc"),
                j.optDouble("pv"), j.optDouble("load"), j.optDouble("grid"), j.optDouble("batt"),
                j.optBoolean("charging"), j.optBoolean("discharging"), j.optBoolean("importing"), j.optBoolean("exporting"),
                j.optInt("gridUp", -1), j.optLong("gridOffSince"), j.optLong("fetchedAt"), j.optLong("readAt"),
                j.optInt("lowLevel", 20), j.optBoolean("refreshing"), j.optString("est"), j.optString("estLong"),
                j.optBoolean("fcOn"), (0 until days.length()).map { days.getString(it) },
                (0 until kwh.length()).map { kwh.getDouble(it).toFloat() }, j.optLong("fcAt"),
            )
        } catch (e: Exception) { null }
    }
}

/** Keeps the last readings on the watch so tiles and complications can show them instantly. */
object WatchStore {
    const val PREFS = "watch_state"
    private const val KEY = "state"

    fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun load(c: Context): WatchState? = prefs(c).getString(KEY, null)?.let { WatchState.fromJson(it) }
    fun save(c: Context, s: WatchState) { prefs(c).edit().putString(KEY, s.toJson()).apply() }
}

// ---- Formatting and colours shared by the tiles, complications and screen ----

fun hhmm(ms: Long): String {
    val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime()
    return "%02d:%02d".format(t.hour, t.minute)
}

fun power(w: Double): String = when {
    w.isNaN() -> "--"
    abs(w) < 1000 -> "${w.roundToInt()} W"
    else -> "%.1f kW".format(w / 1000)
}

/** Very short power for complications: "390W", "3.9k". */
fun powerShort(w: Double): String = when {
    w.isNaN() -> "--"
    abs(w) < 1000 -> "${w.roundToInt()}W"
    else -> "%.1fk".format(w / 1000)
}

object WatchColors {
    const val ON = 0xFFF1F4F1.toInt()
    const val MUTED = 0xFFBEC9C2.toInt()
    const val PRIMARY = 0xFF7DDBA3.toInt()
    const val ON_PRIMARY = 0xFF00391F.toInt()
    const val AMBER = 0xFFFFB547.toInt()
    const val RED = 0xFFFF8A80.toInt()
    const val TRACK = 0xFF2B312E.toInt()
    const val SOLAR = 0xFFFFC23D.toInt()
    const val HOME = 0xFF8AB4F8.toInt()
    const val GRID = 0xFFC7A6FF.toInt()
    const val CHIP = 0xFF2B312E.toInt()
    const val BAR = 0xFF4A4F4C.toInt()

    /** Battery colour: green, amber below 30%, red below the low-battery level; grey when old. */
    fun level(s: WatchState): Int = when {
        s.stale -> MUTED
        s.soc < s.lowLevel.coerceIn(5, 50) -> RED
        s.soc < 30 -> AMBER
        else -> PRIMARY
    }
}
