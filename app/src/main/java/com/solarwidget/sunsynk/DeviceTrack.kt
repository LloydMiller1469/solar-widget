package com.solarwidget.sunsynk

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What a Google Home device did today, worked out at each reading.
 *
 * Switching on is known exactly. For a geyser, the thermostat cutting out (and back in) is worked out from the
 * house's use: it drops (or jumps) by about the element's power between two readings. The same jump when it
 * switches on measures the element. If the device reports its own power to Google Home, that is used instead.
 */
data class DeviceTrack(
    val day: String = "",
    val wasOn: Boolean = false,
    val heating: Boolean = false,        // a geyser's element is drawing power (other devices: running)
    val hotAt: Long = 0,                 // when the thermostat last cut out, today
    val lastLoadW: Double = -1.0,        // the house's use at the last reading
    val lastAt: Long = 0,
    val lastPowerW: Double = 0.0,        // the device's power used for the last stretch
    val measuredW: Int = 0,              // element power measured from the house's use (or the device), 0 = not yet
    val samples: Int = 0,
    val reported: Boolean = false,       // the device reports its own power
    val onMin: Double = 0.0,
    val heatMin: Double = 0.0,
    val wh: Double = 0.0,
    val solarWh: Double = 0.0,
    val onStart: Int = -1,               // minute of the day the current run started (-1: off)
    val heatStart: Int = -1,
    val onSegs: String = "",             // today's finished runs, "580-625,670-700" in minutes of the day
    val heatSegs: String = ""
) {
    fun toJson() = JSONObject().put("day", day).put("wasOn", wasOn).put("heating", heating).put("hotAt", hotAt)
        .put("lastLoadW", lastLoadW).put("lastAt", lastAt).put("lastPowerW", lastPowerW).put("measuredW", measuredW)
        .put("samples", samples).put("reported", reported).put("onMin", onMin).put("heatMin", heatMin).put("wh", wh)
        .put("solarWh", solarWh).put("onStart", onStart).put("heatStart", heatStart).put("onSegs", onSegs).put("heatSegs", heatSegs)
    companion object {
        fun from(o: JSONObject) = DeviceTrack(o.optString("day"), o.optBoolean("wasOn"), o.optBoolean("heating"), o.optLong("hotAt"),
            o.optDouble("lastLoadW", -1.0), o.optLong("lastAt"), o.optDouble("lastPowerW", 0.0), o.optInt("measuredW"),
            o.optInt("samples"), o.optBoolean("reported"), o.optDouble("onMin", 0.0), o.optDouble("heatMin", 0.0),
            o.optDouble("wh", 0.0), o.optDouble("solarWh", 0.0), o.optInt("onStart", -1), o.optInt("heatStart", -1),
            o.optString("onSegs"), o.optString("heatSegs"))
    }

    /** Today's runs and heating stretches, open ones up to [nowMin]: pairs of minutes of the day. */
    fun segments(heat: Boolean, nowMin: Int): List<Pair<Int, Int>> {
        val closed = (if (heat) heatSegs else onSegs).split(",").mapNotNull { s ->
            val p = s.split("-"); if (p.size == 2) (p[0].toIntOrNull() ?: return@mapNotNull null) to (p[1].toIntOrNull() ?: return@mapNotNull null) else null }
        val start = if (heat) heatStart else onStart
        return if (start >= 0) closed + (start to maxOf(start + 1, nowMin)) else closed
    }
}

/** One day's totals for a device. */
data class DayStat(val onMin: Int, val heatMin: Int, val wh: Int, val solarWh: Int, val reported: Boolean) {
    fun toJson() = JSONObject().put("on", onMin).put("heat", heatMin).put("wh", wh).put("solar", solarWh).put("rep", reported)
    companion object { fun from(o: JSONObject) = DayStat(o.optInt("on"), o.optInt("heat"), o.optInt("wh"), o.optInt("solar"), o.optBoolean("rep")) }
}

object DeviceTracks {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("google_home", Context.MODE_PRIVATE)

    fun all(ctx: Context): MutableMap<String, DeviceTrack> = runCatching {
        val o = JSONObject(sp(ctx).getString("tracks", "{}"))
        o.keys().asSequence().associateWith { DeviceTrack.from(o.getJSONObject(it)) }.toMutableMap()
    }.getOrDefault(mutableMapOf())
    fun saveAll(ctx: Context, m: Map<String, DeviceTrack>) =
        sp(ctx).edit().putString("tracks", JSONObject().apply { m.forEach { (k, v) -> put(k, v.toJson()) } }.toString()).apply()
    fun get(ctx: Context, id: String) = all(ctx)[id]

    /** The last 8 days of totals for each device: id → date → totals. */
    fun history(ctx: Context): MutableMap<String, MutableMap<String, DayStat>> = runCatching {
        val o = JSONObject(sp(ctx).getString("history", "{}"))
        o.keys().asSequence().associateWith { id ->
            val d = o.getJSONObject(id); d.keys().asSequence().associateWith { DayStat.from(d.getJSONObject(it)) }.toMutableMap()
        }.toMutableMap()
    }.getOrDefault(mutableMapOf())
    fun saveHistory(ctx: Context, h: Map<String, Map<String, DayStat>>) {
        val keep = LocalDate.now().minusDays(8).toString()
        sp(ctx).edit().putString("history", JSONObject().apply {
            h.forEach { (id, days) -> put(id, JSONObject().apply { days.filterKeys { it > keep }.forEach { (d, s) -> put(d, s.toJson()) } }) }
        }.toString()).apply()
    }

    fun statOf(t: DeviceTrack) = DayStat(t.onMin.roundToInt(), t.heatMin.roundToInt(), t.wh.roundToInt(), t.solarWh.roundToInt(), t.reported)

    /** The power to count for this device: what it reports, what was measured, or the user's setting. */
    fun powerW(t: DeviceTrack?, ratedW: Int) = if ((t?.measuredW ?: 0) > 0) t!!.measuredW else ratedW

    private fun minuteOf(t: Long) = java.time.Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalTime().let { it.hour * 60 + it.minute }
    private fun addSeg(list: String, a: Int, b: Int) = if (b <= a) list else if (list.isBlank()) "$a-$b" else "$list,$a-$b"

    /**
     * One reading. Pure apart from the clock values passed in, so it's easy to test.
     * [thermostat]: a geyser, whose element switches itself off when the water is hot.
     * Returns the new track, plus yesterday's totals when a new day started.
     */
    fun update(t0: DeviceTrack, isOn: Boolean, reportedW: Double?, s: Snapshot, now: Long, ratedW: Int, thermostat: Boolean,
               today: String = LocalDate.now().toString(), nowMin: Int = minuteOf(now)): Pair<DeviceTrack, DayStat?> {
        var t = t0
        var finished: DayStat? = null
        val dt = if (t.lastAt > 0) ((now - t.lastAt) / 60_000.0).coerceIn(0.0, 30.0) else 0.0
        // What happened since the last reading counts at the old state.
        if (t.day == today || t.day.isEmpty()) t = accumulate(t, dt, s)
        else {
            // A new day: close yesterday's totals (the stretch since the last reading counts there).
            finished = statOf(accumulate(t, dt, s))
            t = t.copy(day = today, onMin = 0.0, heatMin = 0.0, wh = 0.0, solarWh = 0.0, onSegs = "", heatSegs = "", hotAt = 0,
                onStart = if (t.wasOn) 0 else -1, heatStart = if (t.heating) 0 else -1)
        }
        if (t.day.isEmpty()) t = t.copy(day = today)

        val rated = powerW(t, ratedW).toDouble()
        val load = s.loadW
        var heating = t.heating
        var hotAt = t.hotAt
        var measured = t.measuredW
        var samples = t.samples
        fun learn(w: Double) {
            // Only plausible element powers: within half to one and a half times the setting.
            if (w < ratedW * 0.5 || w > ratedW * 1.6 || w < 300) return
            measured = if (samples == 0) w.roundToInt() else (measured * 0.7 + w * 0.3).roundToInt()
            samples++
        }
        val reported = reportedW != null
        when {
            !isOn -> heating = false
            reportedW != null -> {
                // The device says what it draws.
                heating = reportedW > maxOf(100.0, rated * 0.25)
                if (heating && reportedW > 300) { measured = if (samples == 0) reportedW.roundToInt() else (measured * 0.5 + reportedW * 0.5).roundToInt(); samples++ }
                if (thermostat && t.heating && !heating && t.wasOn) hotAt = now
            }
            !thermostat -> heating = true
            !t.wasOn -> {
                // Just switched on: did the house's use jump by about the element?
                val jump = if (t.lastLoadW >= 0) load - t.lastLoadW else Double.NaN
                if (jump.isNaN()) heating = true
                else if (jump >= rated * 0.5) { heating = true; learn(jump) }
                else { heating = false; hotAt = now }     // already hot: the element didn't come on
            }
            t.lastLoadW >= 0 -> {
                val delta = load - t.lastLoadW
                if (heating && -delta in rated * 0.65..rated * 1.4) { heating = false; hotAt = now - (dt * 30_000).toLong(); learn(-delta) }
                else if (!heating && delta in rated * 0.65..rated * 1.4) { heating = true; learn(delta) }
            }
        }
        // Segments for today's timeline.
        var onStart = t.onStart; var heatStart = t.heatStart; var onSegs = t.onSegs; var heatSegs = t.heatSegs
        if (isOn && onStart < 0) onStart = nowMin
        if (!isOn && onStart >= 0) { onSegs = addSeg(onSegs, onStart, nowMin); onStart = -1 }
        if (heating && heatStart < 0) heatStart = if (!t.wasOn) onStart.coerceAtLeast(0) else nowMin
        if (!heating && heatStart >= 0) { heatSegs = addSeg(heatSegs, heatStart, nowMin); heatStart = -1 }

        val power = when { reportedW != null -> reportedW; heating -> powerW(t.copy(measuredW = measured), ratedW).toDouble(); else -> 0.0 }
        return t.copy(wasOn = isOn, heating = heating, hotAt = hotAt, lastLoadW = load, lastAt = now, lastPowerW = power,
            measuredW = measured, samples = samples, reported = reported || (t.reported && t.day == today),
            onStart = onStart, heatStart = heatStart, onSegs = onSegs, heatSegs = heatSegs) to finished
    }

    /** Adds the stretch since the last reading: running time, heating time, energy and how much of it was solar. */
    private fun accumulate(t: DeviceTrack, dt: Double, s: Snapshot): DeviceTrack {
        if (dt <= 0) return t
        var r = t
        if (t.wasOn) r = r.copy(onMin = r.onMin + dt)
        if (t.heating && t.lastPowerW > 0) {
            val wh = t.lastPowerW * dt / 60.0
            // What the battery and grid were covering, as a share of the device's power, isn't solar.
            val other = (if (s.importing) abs(s.gridW) else 0.0) + (if (s.discharging) abs(s.battW) else 0.0)
            val solarShare = (1.0 - other / t.lastPowerW).coerceIn(0.0, 1.0)
            r = r.copy(heatMin = r.heatMin + dt, wh = r.wh + wh, solarWh = r.solarWh + wh * solarShare)
        } else if (t.heating) r = r.copy(heatMin = r.heatMin + dt)
        return r
    }

    /** Runs at each reading for every saved device. */
    fun record(ctx: Context, devices: Map<String, HomeDevice>, rules: List<DeviceRule>, s: Snapshot, now: Long) {
        val tracks = all(ctx)
        val hist = history(ctx)
        var histChanged = false
        for (r in rules) {
            val d = devices[r.id] ?: continue
            val on = d.isOn ?: continue
            val old = tracks[r.id] ?: DeviceTrack()
            val (t, finished) = update(old, on, d.reportedW, s, now, r.powerW, r.isGeyser)
            tracks[r.id] = t
            if (finished != null && old.day.isNotEmpty()) {
                hist.getOrPut(r.id) { mutableMapOf() }[old.day] = finished
                histChanged = true
            }
        }
        saveAll(ctx, tracks.filterKeys { k -> rules.any { it.id == k } })
        if (histChanged) saveHistory(ctx, hist)
    }

    /** The last 7 days for a device, oldest first, today last (from what's tracked so far). */
    fun week(ctx: Context, id: String): List<Pair<LocalDate, DayStat?>> {
        val h = history(ctx)[id].orEmpty()
        val t = get(ctx, id)
        val today = LocalDate.now()
        return (6 downTo 0).map { back ->
            val d = today.minusDays(back.toLong())
            d to if (back == 0) t?.takeIf { it.day == today.toString() }?.let { statOf(it) } else h[d.toString()]
        }
    }

    /** What the icon should show for a device. */
    enum class Look { OFF, WAITING, HEATING, HOT, ON }

    fun look(r: DeviceRule, st: DeviceState?, t: DeviceTrack?, paused: Boolean, now: Long = System.currentTimeMillis()): Look {
        val on = st?.isOn == true
        val today = LocalDate.now().toString()
        if (on) return when {
            !r.isGeyser -> Look.ON
            t != null && t.day == today && t.wasOn && !t.heating -> Look.HOT
            else -> Look.HEATING
        }
        if (!r.isGeyser) return Look.OFF
        val hour = LocalTime.now().hour
        val inWindow = if (r.fromHour <= r.toHour) hour in r.fromHour until r.toHour else hour >= r.fromHour || hour < r.toHour
        val done = r.maxMinutes > 0 && (st?.minutesToday ?: 0) >= r.maxMinutes && st?.day == today
        val waiting = r.enabled && !paused && now >= (st?.pausedUntil ?: 0) && inWindow && !done
        return if (waiting) Look.WAITING else Look.OFF
    }

    fun hm(t: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(t))
    fun dur(min: Double): String { val m = min.roundToInt(); return if (m < 60) "$m min" else if (m % 60 == 0) "${m / 60} h" else "${m / 60} h ${m % 60} m" }
    fun kwh(wh: Double) = if (wh < 1000) "${wh.roundToInt()} Wh" else "%.1f kWh".format(wh / 1000)
    fun kw(w: Int) = if (w >= 1000) "%.1f kW".format(w / 1000.0) else "$w W"
}
