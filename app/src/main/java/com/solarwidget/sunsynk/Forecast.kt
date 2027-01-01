package com.solarwidget.sunsynk

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One forecast period, ending at [t]: average power and energy, with an optional likely range (Solcast). */
data class FcPoint(val t: Long, val kw: Float, val kwh: Float, val lo: Float = Float.NaN, val hi: Float = Float.NaN)

enum class FcSource(val label: String) { FORECAST_SOLAR("Forecast.Solar"), SOLCAST("Solcast") }

/** Which way the panels face, as Forecast.Solar azimuths (0 south, -90 east, 90 west, 180 north). */
enum class Facing(val label: String, val az: Int) {
    N("North", 180), NE("North-east", -135), E("East", -90), SE("South-east", -45),
    S("South", 0), SW("South-west", 45), W("West", 90), NW("North-west", 135)
}

/** A solar forecast for today and the next few days. */
class SolarForecast(val points: List<FcPoint>, val fetchedAt: Long, val source: FcSource) {
    private val zone = ZoneId.systemDefault()

    // A period ending exactly at midnight belongs to the day before.
    private fun dateOf(p: FcPoint): LocalDate = Instant.ofEpochMilli(p.t - 1).atZone(zone).toLocalDate()

    fun days(): List<LocalDate> = points.map { dateOf(it) }.distinct().filter { it >= LocalDate.now() }.sorted()
    fun dayPoints(d: LocalDate): List<FcPoint> = points.filter { dateOf(it) == d }
    fun kwh(d: LocalDate): Float = dayPoints(d).sumOf { it.kwh.toDouble() }.toFloat()
    fun has(d: LocalDate) = dayPoints(d).any { it.kw > 0f }

    /** Energy still expected today after [now]. */
    fun remainingToday(now: Long = System.currentTimeMillis()): Float =
        dayPoints(LocalDate.now()).filter { it.t > now }.sumOf { it.kwh.toDouble() }.toFloat()

    /** Hour of the day (0–24) at the end of a period. */
    fun hour(p: FcPoint): Float {
        val t = Instant.ofEpochMilli(p.t).atZone(zone)
        val h = t.hour + t.minute / 60f
        return if (h == 0f && dateOf(p) != t.toLocalDate()) 24f else h
    }

    /** When the panels really start and stop producing on [d] (epoch ms): the first and last periods above 5% of the peak. */
    fun solarHours(d: LocalDate): Pair<Long, Long>? {
        val pts = dayPoints(d); val peak = peak(d) ?: return null
        val on = pts.indices.filter { pts[it].kw >= maxOf(0.05f, 0.05f * peak.kw) }
        if (on.isEmpty()) return null
        val first = on.first()
        val start = if (first > 0) pts[first - 1].t else pts[first].t - 30 * 60_000L
        return start to pts[on.last()].t
    }

    fun peak(d: LocalDate): FcPoint? = dayPoints(d).maxByOrNull { it.kw }?.takeIf { it.kw > 0f }

    /** The stretch of the day with at least 70% of the peak: the best time for heavy appliances. */
    fun bestWindow(d: LocalDate): Pair<LocalTime, LocalTime>? {
        val pts = dayPoints(d); val peak = peak(d) ?: return null
        val good = pts.indices.filter { pts[it].kw >= 0.7f * peak.kw }
        if (good.isEmpty()) return null
        val first = good.first(); val last = good.last()
        val start = if (first > 0) pts[first - 1].t else pts[first].t - 30 * 60_000L
        return local(start) to local(pts[last].t)
    }

    /** Last time today (after now) that still gets at least half of today's peak. */
    fun lastStrong(now: Long = System.currentTimeMillis()): LocalTime? {
        val peak = peak(LocalDate.now()) ?: return null
        return dayPoints(LocalDate.now()).lastOrNull { it.kw >= 0.5f * peak.kw && it.t > now }?.let { local(it.t) }
    }

    private fun local(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime()

    fun toJson(): String = JSONObject().apply {
        put("source", source.name); put("fetchedAt", fetchedAt)
        put("points", JSONArray().apply {
            points.forEach { p -> put(JSONArray().apply {
                put(p.t); put(p.kw.toDouble()); put(p.kwh.toDouble())
                put(if (p.lo.isNaN()) JSONObject.NULL else p.lo.toDouble())
                put(if (p.hi.isNaN()) JSONObject.NULL else p.hi.toDouble())
            }) }
        })
    }.toString()

    companion object {
        fun fromJson(s: String?): SolarForecast? = try {
            if (s.isNullOrBlank()) null else JSONObject(s).let { j ->
                val arr = j.getJSONArray("points")
                val pts = (0 until arr.length()).map { i ->
                    val a = arr.getJSONArray(i)
                    fun f(k: Int) = if (a.isNull(k)) Float.NaN else a.getDouble(k).toFloat()
                    FcPoint(a.getLong(0), f(1), f(2), f(3), f(4))
                }
                SolarForecast(pts, j.getLong("fetchedAt"), FcSource.valueOf(j.getString("source")))
            }
        } catch (e: Exception) { null }
    }
}

/** Fetches and caches the forecast. Only the rough location and panel details leave the phone. */
object Forecasts {

    fun isSetUp(p: Prefs): Boolean = p.fcEnabled && when (p.fcSource) {
        FcSource.FORECAST_SOLAR -> !p.fcLat.isNaN() && p.fcKwp > 0f
        FcSource.SOLCAST -> p.solcastKey.isNotBlank() && p.solcastSite.isNotBlank()
    }

    /** The cached forecast, if it was made for the current settings. */
    fun cached(p: Prefs): SolarForecast? =
        if (!isSetUp(p) || p.fcConfig != config(p)) null else SolarForecast.fromJson(p.fcCache)

    fun config(p: Prefs) = when (p.fcSource) {
        FcSource.FORECAST_SOLAR -> "fs|%.2f|%.2f|%d|%d|%.2f".format(Locale.US, p.fcLat, p.fcLon, p.fcTilt, p.fcFacing.az, p.fcKwp)
        FcSource.SOLCAST -> "sc|" + p.solcastSite
    }

    /**
     * Returns a fresh forecast, fetching a new one when the cached one is old: hourly for
     * Forecast.Solar, every 3 hours for Solcast (its free plan allows 10 requests a day).
     */
    suspend fun refresh(context: Context, force: Boolean = false): SolarForecast? = withContext(Dispatchers.IO) {
        val p = Prefs(context)
        if (!isSetUp(p)) return@withContext null
        val c = cached(p)
        val maxAge = if (p.fcSource == FcSource.SOLCAST) 3 * 3_600_000L else 3_600_000L
        if (!force && c != null && System.currentTimeMillis() - c.fetchedAt < maxAge) return@withContext c
        try {
            val f = when (p.fcSource) {
                FcSource.FORECAST_SOLAR -> forecastSolar(p.fcLat, p.fcLon, p.fcTilt, p.fcFacing.az, p.fcKwp)
                FcSource.SOLCAST -> solcast(p.solcastKey, p.solcastSite)
            }
            p.fcCache = f.toJson(); p.fcConfig = config(p); p.fcError = null
            f
        } catch (e: Exception) {
            p.fcError = e.message ?: "Couldn't get the forecast"
            c
        }
    }

    private fun get(url: String, auth: String? = null): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000; conn.readTimeout = 20_000
            conn.setRequestProperty("Accept", "application/json")
            if (auth != null) conn.setRequestProperty("Authorization", "Bearer $auth")
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to body
        } finally { conn.disconnect() }
    }

    /** Forecast.Solar public API: no account; one panel plane; today and tomorrow. */
    private fun forecastSolar(lat: Double, lon: Double, tilt: Int, az: Int, kwp: Float): SolarForecast {
        val url = String.format(Locale.US, "https://api.forecast.solar/estimate/%.4f/%.4f/%d/%d/%.2f", lat, lon, tilt, az, kwp)
        val (code, body) = get(url)
        if (code == 429) throw java.io.IOException("Forecast.Solar is busy. It will try again later.")
        val j = runCatching { JSONObject(body) }.getOrNull() ?: throw java.io.IOException("Forecast.Solar didn't answer ($code)")
        if (code !in 200..299) throw java.io.IOException(j.optJSONObject("message")?.optString("text")?.ifBlank { null } ?: "Forecast.Solar error $code")
        val result = j.getJSONObject("result")
        val watts = result.getJSONObject("watts")
        val whp = result.optJSONObject("watt_hours_period")
        val tz = j.optJSONObject("message")?.optJSONObject("info")?.optString("timezone")
            ?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        val keys = watts.keys().asSequence().toList().sorted()
        val pts = ArrayList<FcPoint>()
        var prevT = 0L
        for (k in keys) {
            val t = LocalDateTime.parse(k, fmt).atZone(tz).toInstant().toEpochMilli()
            val kw = (watts.optDouble(k, 0.0) / 1000).toFloat()
            val kwh = whp?.optDouble(k)?.takeIf { !it.isNaN() }?.let { (it / 1000).toFloat() }
                ?: if (prevT > 0 && t - prevT < 2 * 3_600_000L) kw * (t - prevT) / 3_600_000f else 0f
            pts.add(FcPoint(t, kw, kwh)); prevT = t
        }
        return SolarForecast(withNightZeros(pts), System.currentTimeMillis(), FcSource.FORECAST_SOLAR)
    }

    /** Solcast hobbyist API: your own free key and rooftop site; several days, with a likely range. */
    private fun solcast(key: String, site: String): SolarForecast {
        val url = "https://api.solcast.com.au/rooftop_sites/${site.trim()}/forecasts?format=json&hours=168"
        val (code, body) = get(url, key.trim())
        when (code) {
            401, 403 -> throw java.io.IOException("Solcast didn't accept the API key")
            404 -> throw java.io.IOException("Solcast couldn't find that rooftop site ID")
            429 -> throw java.io.IOException("Solcast's free daily limit is used up. It will try again later.")
        }
        if (code !in 200..299) throw java.io.IOException("Solcast error $code")
        val arr = JSONObject(body).getJSONArray("forecasts")
        val pts = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val t = Instant.parse(o.getString("period_end")).toEpochMilli()
            val hours = runCatching { Duration.parse(o.optString("period", "PT30M")).toMinutes() / 60f }.getOrDefault(0.5f)
            val kw = o.optDouble("pv_estimate", 0.0).toFloat()
            FcPoint(t, kw, kw * hours, o.optDouble("pv_estimate10", Double.NaN).toFloat(), o.optDouble("pv_estimate90", Double.NaN).toFloat())
        }.sortedBy { it.t }
        return SolarForecast(pts, System.currentTimeMillis(), FcSource.SOLCAST)
    }

    /** Forecast.Solar only lists sunlit hours; add zeros at midnight so charts start and end at 0. */
    private fun withNightZeros(pts: List<FcPoint>): List<FcPoint> {
        if (pts.isEmpty()) return pts
        val zone = ZoneId.systemDefault()
        val out = ArrayList<FcPoint>()
        pts.groupBy { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }.toSortedMap().forEach { (d, list) ->
            out.add(FcPoint(d.atStartOfDay(zone).toInstant().toEpochMilli() + 60_000L, 0f, 0f))
            out.addAll(list)
            out.add(FcPoint(d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), 0f, 0f))
        }
        return out
    }
}
