package com.solarwidget.sunsynk

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** What the sky behind Home shows. */
enum class SkyTime { DAWN, DAY, SUNSET, NIGHT }
enum class SkyWeather(val words: String) { CLEAR("clear"), PARTLY("partly cloudy"), CLOUDY("cloudy"), RAIN("rain"), STORM("thunderstorms") }

/**
 * [arc] is how far along today's path the sun is (0 at sunrise, 1 at sunset), or by night how far from
 * sunset to the next sunrise. [left] and [right] are the times at each end of the path.
 */
data class SkyState(val time: SkyTime, val weather: SkyWeather, val arc: Float,
                    val left: String, val leftWord: String, val right: String, val rightWord: String,
                    val startMs: Long = 0L, val endMs: Long = 0L) {
    val night get() = time == SkyTime.NIGHT
    /** Where a moment falls along the path (0 to 1), or null if it's off either end. */
    fun at(ms: Long): Float? = if (endMs <= startMs) null else ((ms - startMs).toFloat() / (endMs - startMs)).takeIf { it in 0f..1f }
    fun describe() = "Sky: ${weather.words}" + if (night) ", night. Sunrise at $right." else ". Sunrise $left, sunset $right."
}

object Sky {
    private val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")

    /** Sunrise and sunset (NOAA's simple equations, good to a minute or two). Null in polar day or night. */
    fun sunTimes(lat: Double, lon: Double, date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Pair<ZonedDateTime, ZonedDateTime>? {
        val g = 2 * Math.PI / 365 * (date.dayOfYear - 1)
        val eq = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
        val decl = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) + 0.000907 * sin(2 * g) -
            0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
        val la = Math.toRadians(lat)
        val x = cos(Math.toRadians(90.833)) / (cos(la) * cos(decl)) - tan(la) * tan(decl)
        if (x < -1 || x > 1) return null
        val ha = Math.toDegrees(acos(x))
        val midnight = date.atStartOfDay(ZoneOffset.UTC)
        fun at(min: Double) = midnight.plusSeconds((min * 60).toLong()).withZoneSameInstant(zone)
        return at(720 - 4 * (lon + ha) - eq) to at(720 - 4 * (lon - ha) - eq)
    }

    /** The sky for [now]. Without a location, the sun rises at 06:00 and sets at 18:00 and the weather is clear. */
    fun state(p: Prefs, now: ZonedDateTime = ZonedDateTime.now(), weatherOverride: SkyWeather? = null): SkyState {
        val zone = now.zone
        val hasPlace = !p.fcLat.isNaN() && !p.fcLon.isNaN()
        fun times(d: LocalDate): Pair<ZonedDateTime, ZonedDateTime> =
            (if (hasPlace) sunTimes(p.fcLat, p.fcLon, d, zone) else null)
                ?: (d.atTime(6, 0).atZone(zone) to d.atTime(18, 0).atZone(zone))
        val (rise, set) = times(now.toLocalDate())
        val weather = weatherOverride ?: weatherAt(p, now.toInstant()) ?: SkyWeather.CLEAR
        val mins = { a: ZonedDateTime, b: ZonedDateTime -> (b.toEpochSecond() - a.toEpochSecond()) / 60f }
        return when {
            now.isBefore(rise.minusMinutes(30)) || now.isAfter(set.plusMinutes(30)) -> {
                // Night: from the last sunset to the next sunrise.
                val lastSet = if (now.isBefore(rise)) times(now.toLocalDate().minusDays(1)).second else set
                val nextRise = if (now.isBefore(rise)) rise else times(now.toLocalDate().plusDays(1)).first
                val f = (mins(lastSet, now) / mins(lastSet, nextRise)).coerceIn(0f, 1f)
                SkyState(SkyTime.NIGHT, weather, f, lastSet.format(hm), "Sunset", nextRise.format(hm), "Sunrise",
                    lastSet.toInstant().toEpochMilli(), nextRise.toInstant().toEpochMilli())
            }
            else -> {
                val f = (mins(rise, now) / mins(rise, set)).coerceIn(0f, 1f)
                val t = when {
                    kotlin.math.abs(mins(rise, now)) <= 45 -> SkyTime.DAWN
                    kotlin.math.abs(mins(set, now)) <= 45 -> SkyTime.SUNSET
                    else -> SkyTime.DAY
                }
                SkyState(t, weather, f, rise.format(hm), "Sunrise", set.format(hm), "Sunset",
                    rise.toInstant().toEpochMilli(), set.toInstant().toEpochMilli())
            }
        }
    }

    // ---------------- Weather from Open-Meteo (free, no key) ----------------

    private fun weatherAt(p: Prefs, at: Instant): SkyWeather? {
        val j = runCatching { JSONObject(p.skyWeather ?: return null) }.getOrNull() ?: return null
        val t = j.getJSONArray("t"); val c = j.getJSONArray("c"); val w = j.getJSONArray("w")
        val s = at.epochSecond
        var best = -1; var gap = Long.MAX_VALUE
        for (i in 0 until t.length()) {
            val d = kotlin.math.abs(t.getLong(i) + 1800 - s)    // each hour covers the hour after its time
            if (d < gap) { gap = d; best = i }
        }
        if (best < 0 || gap > 2 * 3600) return null
        return classify(w.optInt(best, 0), c.optInt(best, 0))
    }

    /** The next thunderstorm still to come today (or happening now), as start and end, from the hourly weather. */
    fun stormToday(p: Prefs, now: ZonedDateTime = ZonedDateTime.now()): Pair<ZonedDateTime, ZonedDateTime>? {
        val j = runCatching { JSONObject(p.skyWeather ?: return null) }.getOrNull() ?: return null
        val t = j.getJSONArray("t"); val w = j.getJSONArray("w")
        val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toEpochSecond()
        var start = -1L; var end = -1L
        for (i in 0 until t.length()) {
            val at = t.getLong(i)
            if (at + 3600 <= now.toEpochSecond() || at >= midnight) { if (start >= 0) break else continue }
            val storm = w.optInt(i, 0) >= 95
            if (storm && start < 0) start = at
            if (storm) end = at + 3600
            if (!storm && start >= 0) break
        }
        if (start < 0) return null
        fun z(sec: Long) = Instant.ofEpochSecond(sec).atZone(now.zone)
        return z(start) to z(end)
    }

    /** WMO weather codes: 95+ thunderstorms, 51 to 67 and 80 to 82 rain, 3 and fog overcast. */
    fun classify(code: Int, cloud: Int): SkyWeather = when {
        code >= 95 -> SkyWeather.STORM
        code in 51..67 || code in 80..82 -> SkyWeather.RAIN
        code == 3 || code == 45 || code == 48 || cloud >= 75 -> SkyWeather.CLOUDY
        code == 2 || cloud >= 30 -> SkyWeather.PARTLY
        else -> SkyWeather.CLEAR
    }

    fun weatherStale(p: Prefs): Boolean {
        if (p.fcLat.isNaN()) return false
        val j = runCatching { JSONObject(p.skyWeather ?: return true) }.getOrNull() ?: return true
        val moved = kotlin.math.abs(j.optDouble("lat") - p.fcLat) > 0.05 || kotlin.math.abs(j.optDouble("lon") - p.fcLon) > 0.05
        return moved || System.currentTimeMillis() - j.optLong("at") > 60 * 60_000L
    }

    /** Fetches today's and tomorrow's hourly cloud cover and weather. Quietly keeps the old one on failure. */
    suspend fun refreshWeather(context: Context) = withContext(Dispatchers.IO) {
        val p = Prefs(context)
        if (!p.homeSky || !weatherStale(p)) return@withContext
        try {
            val url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&hourly=cloud_cover,weather_code&timeformat=unixtime&forecast_days=2&past_days=0",
                p.fcLat, p.fcLon)
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000; conn.readTimeout = 15_000
            val body = try {
                if (conn.responseCode !in 200..299) return@withContext
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally { conn.disconnect() }
            val h = JSONObject(body).getJSONObject("hourly")
            fun ints(k: String) = h.getJSONArray(k).let { a -> JSONArray().apply { for (i in 0 until a.length()) put(a.optInt(i, 0)) } }
            p.skyWeather = JSONObject().apply {
                put("at", System.currentTimeMillis()); put("lat", p.fcLat); put("lon", p.fcLon)
                put("t", h.getJSONArray("time")); put("c", ints("cloud_cover")); put("w", ints("weather_code"))
            }.toString()
        } catch (e: Exception) {
            // No weather this time: the sky still follows the sun.
        }
    }
}
