package com.solarwidget.sunsynk

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * Victron Energy's VRM portal, through its official API (vrmapi.victronenergy.com/v2).
 *
 * Sign-in is a personal access token the owner makes in VRM (Preferences → Integrations →
 * Access tokens), so their VRM password never comes near this app. The token is kept encrypted
 * on the phone like a password, and passed in here; the "session token" this class hands back
 * to the app is only the VRM user id, which isn't secret.
 *
 * Live readings come from the installation's latest logged values ("diagnostics"), picked out by
 * their Venus OS paths. VRM receives these from the GX device every few minutes (or every 15,
 * depending on the logging interval set on the GX), which suits widgets.
 */
class VictronApi(private val accessToken: String) : SolarCloud {
    private val base = "https://vrmapi.victronenergy.com/v2"
    private val zone: ZoneId get() = ZoneId.systemDefault()

    override val supportsGridStatus: Boolean get() = true

    override fun login(username: String, password: String): Token {
        if (accessToken.isBlank()) throw AuthException("Add your VRM access token")
        val me = get("/users/me")
        val id = me.optJSONObject("user")?.optLong("id", 0L) ?: 0L
        if (id == 0L) throw AuthException("VRM didn't accept that access token")
        // The token itself doesn't expire unless it's revoked; check it again once a day.
        return Token(id.toString(), System.currentTimeMillis() + 24 * 3_600_000L)
    }

    override fun plants(token: String): List<Plant> {
        val j = get("/users/$token/installations")
        val list = j.optJSONArray("records") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val s = list.optJSONObject(i) ?: return@mapNotNull null
            val id = s.optLong("idSite", 0L).takeIf { it != 0L } ?: return@mapNotNull null
            val pvMax = s.optDouble("pvMax", Double.NaN)
            val info = listOfNotNull(
                s.optString("identifier", "").takeIf { it.isNotBlank() && it != "null" }?.let { "GX $it" },
                if (!pvMax.isNaN() && pvMax > 0) "${Snapshot.power(pvMax)} of solar" else null
            ).joinToString(" · ")
            Plant(id, s.optString("name", "My system").ifBlank { "My system" }, info)
        }
    }

    override fun snapshot(token: String, plant: Plant): Snapshot {
        val v = Values(diagnostics(plant.id))
        // PV: DC-coupled (solar chargers) plus any AC-coupled PV inverters, on any phase.
        val pv = (v.num("/Dc/Pv/Power") ?: v.code("Pdc") ?: 0.0) +
            v.phases("/Ac/PvOnGrid") + v.phases("/Ac/PvOnOutput") + v.phases("/Ac/PvOnGenset")
        val load = v.phases("/Ac/Consumption").takeIf { it > 0 }
            ?: (v.phases("/Ac/ConsumptionOnOutput") + v.phases("/Ac/ConsumptionOnInput"))
        val dcLoad = v.num("/Dc/System/Power") ?: 0.0
        val grid = v.phases("/Ac/Grid")                     // + buying, − selling
        val batt = v.num("/Dc/Battery/Power") ?: v.code("bp") ?: 0.0   // + charging, − discharging
        val soc = v.num("/Dc/Battery/Soc") ?: v.code("bs") ?: v.code("SOC") ?: Double.NaN
        val today = runCatching { todayYield(plant.id) }.getOrNull()
        return Snapshot(
            plantName = plant.name,
            soc = soc,
            pvW = pv.coerceAtLeast(0.0),
            loadW = (load + dcLoad.coerceAtLeast(0.0)).coerceAtLeast(0.0),
            gridW = kotlin.math.abs(grid), battW = kotlin.math.abs(batt),
            charging = batt > 5, discharging = batt < -5,
            importing = grid > 5, exporting = grid < -5,
            pvTodayKwh = today,
            fetchedAt = System.currentTimeMillis()
        )
    }

    override fun extras(token: String, plant: Plant, wantGrid: Boolean, wantUpdate: Boolean, wantBattery: Boolean): Extras {
        val v = Values(diagnostics(plant.id))
        // Active AC input: 1 grid, 2 generator, 3 shore, 240 nothing connected.
        val source = v.num("/Ac/ActiveIn/Source")?.toInt()
        val gridUp = when (source) { null -> null; 240 -> false; else -> true }
        return Extras(gridUp = gridUp, lastUpdate = v.latest)
    }

    override fun details(token: String, plant: Plant, part: Part): Details {
        val v = Values(diagnostics(plant.id))
        val rows = ArrayList<DetailRow>()
        fun add(label: String, value: Double?, fmt: String) { if (value != null) rows.add(DetailRow(label, fmt.format(value))) }
        when (part) {
            Part.BATTERY -> {
                add("Voltage", v.num("/Dc/Battery/Voltage") ?: v.code("bv"), "%.1f V")
                add("Current", v.num("/Dc/Battery/Current"), "%.1f A")
                add("Time to go", v.num("/Dc/Battery/TimeToGo")?.div(3600.0), "%.1f h")
            }
            Part.SOLAR -> {
                add("DC-coupled", v.num("/Dc/Pv/Power"), "%.0f W")
                v.phases("/Ac/PvOnGrid").takeIf { it > 0 }?.let { add("AC-coupled (grid side)", it, "%.0f W") }
                v.phases("/Ac/PvOnOutput").takeIf { it > 0 }?.let { add("AC-coupled (output)", it, "%.0f W") }
                runCatching { todayYield(plant.id) }.getOrNull()?.let { add("Made today", it, "%.1f kWh") }
            }
            Part.GRID -> for (l in 1..3) add("L$l", v.num("/Ac/Grid/L$l/Power"), "%.0f W")
            Part.HOME -> {
                for (l in 1..3) add("L$l", v.num("/Ac/Consumption/L$l/Power"), "%.0f W")
                add("DC loads", v.num("/Dc/System/Power"), "%.0f W")
            }
        }
        return Details(rows)
    }

    override fun history(token: String, plantId: Long, period: Period, date: String?): List<HistSeries> = when (period) {
        Period.DAY -> dayCurves(plantId, LocalDate.parse(date ?: LocalDate.now().toString()))
        Period.MONTH -> {
            val ym = YearMonth.parse(date ?: YearMonth.now().toString())
            energyBars(plantId, ym.atDay(1), minOf(ym.atEndOfMonth(), LocalDate.now()), "days") { it.toLocalDate().toString() }
        }
        Period.YEAR -> {
            val y = (date ?: LocalDate.now().year.toString()).toInt()
            energyBars(plantId, LocalDate.of(y, 1, 1), minOf(LocalDate.of(y, 12, 31), LocalDate.now()), "months") {
                "%d-%02d".format(it.year, it.monthValue)
            }
        }
        Period.TOTAL -> energyBars(plantId, LocalDate.now().minusYears(9).withDayOfYear(1), LocalDate.now(), "years") {
            it.year.toString()
        }
    }

    // ---------- Helpers ----------

    /** The installation's latest logged value for every attribute. */
    private fun diagnostics(site: Long): JSONArray =
        get("/installations/$site/diagnostics?count=1000").optJSONArray("records") ?: JSONArray()

    /** Picks values out of the diagnostics records, preferring the GX's own "system" summary. */
    private class Values(records: JSONArray) {
        private val byPath = HashMap<String, Double>()
        private val byCode = HashMap<String, Double>()
        var latest: Long? = null
        init {
            for (i in 0 until records.length()) {
                val r = records.optJSONObject(i) ?: continue
                val raw = r.opt("rawValue")
                val value = when (raw) { is Number -> raw.toDouble(); is String -> raw.toDoubleOrNull(); else -> null } ?: continue
                val path = r.optString("dbusPath", "")
                val system = r.optString("dbusServiceType", "") == "system"
                if (path.isNotEmpty() && (system || path !in byPath)) byPath[path] = value
                val code = r.optString("code", "")
                if (code.isNotEmpty() && code !in byCode) byCode[code] = value
                val ts = r.optLong("timestamp", 0L)
                if (ts > 0) latest = maxOf(latest ?: 0L, if (ts < 10_000_000_000L) ts * 1000 else ts)
            }
        }
        fun num(path: String) = byPath[path]
        fun code(code: String) = byCode[code]
        fun phases(prefix: String) = (1..3).sumOf { byPath["$prefix/L$it/Power"] ?: 0.0 }
    }

    /** Today's solar yield in kWh, from the day's energy flows. */
    private fun todayYield(site: Long): Double? {
        val start = LocalDate.now().atStartOfDay(zone)
        val t = stats(site, "kwh", "days", start.toEpochSecond(), start.plusDays(1).toEpochSecond()).optJSONObject("totals")
            ?: return null
        val k = listOf("Pb", "Pc", "Pg").sumOf { t.optDouble(it, 0.0).let { v -> if (v.isNaN()) 0.0 else v } }
        return k.takeIf { t.has("Pc") || t.has("Pb") || t.has("Pg") }
    }

    /**
     * A day as power curves. VRM keeps energy flows in 15-minute steps:
     * Pb/Pc/Pg = solar to battery/home/grid, Gc/Gb = grid to home/battery, Bc/Bg = battery to home/grid.
     */
    private fun dayCurves(site: Long, day: LocalDate): List<HistSeries> {
        val start = day.atStartOfDay(zone).toEpochSecond()
        val end = minOf(day.plusDays(1).atStartOfDay(zone).toEpochSecond(), Instant.now().epochSecond)
        val rec = stats(site, "kwh", "15mins", start, end).optJSONObject("records") ?: return emptyList()
        val flows = listOf("Pb", "Pc", "Pg", "Gc", "Gb", "Bc", "Bg").associateWith { series(rec.optJSONArray(it)) }
        val times = flows.values.flatMap { it.keys }.toSortedSet()
        if (times.isEmpty()) return emptyList()
        fun kw(code: String, t: Long) = (flows[code]?.get(t) ?: 0.0) * 4000.0   // kWh per 15 min → W
        val keys = times.map { hhmm(it) }
        val solar = times.map { t -> kw("Pb", t) + kw("Pc", t) + kw("Pg", t) }
        val home = times.map { t -> kw("Pc", t) + kw("Gc", t) + kw("Bc", t) }
        val grid = times.map { t -> kw("Gc", t) + kw("Gb", t) - kw("Pg", t) - kw("Bg", t) }        // + buying
        val battery = times.map { t -> kw("Bc", t) + kw("Bg", t) - kw("Pb", t) - kw("Gb", t) }     // + discharging, as Sunsynk
        val out = mutableListOf(
            HistSeries("PV", "W", Role.SOLAR, keys, solar.f()),
            HistSeries("Load", "W", Role.HOME, keys, home.f()),
            HistSeries("Grid", "W", Role.GRID, keys, grid.f()),
            HistSeries("Battery", "W", Role.BATTERY, keys, battery.f()))
        // Battery level through the day.
        runCatching {
            val s = stats(site, "custom", "15mins", start, end, "bs").optJSONObject("records")?.optJSONArray("bs")
            val soc = series(s)
            if (soc.isNotEmpty()) out.add(HistSeries("SOC", "%", Role.SOC, soc.keys.map { hhmm(it) }, soc.values.map { it }.f()))
        }
        return out.filter { s -> s.values.any { it != 0f } }
    }

    private fun energyBars(site: Long, from: LocalDate, to: LocalDate, interval: String,
                           key: (java.time.ZonedDateTime) -> String): List<HistSeries> {
        val start = from.atStartOfDay(zone).toEpochSecond()
        val end = to.plusDays(1).atStartOfDay(zone).toEpochSecond()
        val rec = stats(site, "kwh", interval, start, end).optJSONObject("records") ?: return emptyList()
        val flows = listOf("Pb", "Pc", "Pg", "Gc", "Gb", "Bc", "Bg").associateWith { series(rec.optJSONArray(it)) }
        val times = flows.values.flatMap { it.keys }.toSortedSet()
        if (times.isEmpty()) return emptyList()
        fun e(code: String, t: Long) = flows[code]?.get(t) ?: 0.0
        val keys = times.map { key(Instant.ofEpochMilli(it).atZone(zone)) }
        fun bars(label: String, f: (Long) -> Double) = HistSeries(label, "kWh", Role.of(label), keys, times.map(f).f())
        return listOf(
            bars("Solar") { e("Pb", it) + e("Pc", it) + e("Pg", it) },
            bars("Home load") { e("Pc", it) + e("Gc", it) + e("Bc", it) },
            bars("Import") { e("Gc", it) + e("Gb", it) },
            bars("Export") { e("Pg", it) + e("Bg", it) },
            bars("Charge") { e("Pb", it) + e("Gb", it) },
            bars("Discharge") { e("Bc", it) + e("Bg", it) }
        ).filter { s -> s.values.any { it != 0f } }
    }

    /** VRM series are [[timeMs, value, ...], ...]; keeps the first value at each time. */
    private fun series(a: JSONArray?): Map<Long, Double> {
        if (a == null) return emptyMap()
        val m = java.util.TreeMap<Long, Double>()
        for (i in 0 until a.length()) {
            val p = a.optJSONArray(i) ?: continue
            val t = p.optLong(0, 0L); val v = p.optDouble(1, Double.NaN)
            if (t > 0 && !v.isNaN()) m[t] = v
        }
        return m
    }

    private fun stats(site: Long, type: String, interval: String, start: Long, end: Long, code: String? = null): JSONObject {
        val q = StringBuilder("/installations/$site/stats?type=$type&interval=$interval&start=$start&end=$end")
        if (code != null) q.append("&attributeCodes[]=").append(URLEncoder.encode(code, "UTF-8"))
        return get(q.toString())
    }

    private fun hhmm(ms: Long): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        return "%02d:%02d".format(t.hour, t.minute)
    }

    private fun List<Double>.f() = FloatArray(size) { this[it].toFloat() }

    private fun get(path: String): JSONObject {
        val conn = URL("$base$path").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000; conn.readTimeout = 25_000
            conn.setRequestProperty("Accept", "application/json")
            // Personal access tokens use "Token …"; a login JWT would use "Bearer …".
            val t = accessToken.trim().removePrefix("Token ").removePrefix("Bearer ").trim()
            val scheme = if (t.count { it == '.' } == 2 && t.startsWith("ey")) "Bearer" else "Token"
            conn.setRequestProperty("X-Authorization", "$scheme $t")
            val status = conn.responseCode
            val text = (if (status in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val j = runCatching { JSONObject(text) }.getOrNull()
            val msg = j?.optString("errors", "")?.takeIf { it.isNotBlank() && it != "null" }
            if (status == 401 || status == 403) throw AuthException(msg ?: "VRM didn't accept the access token (HTTP $status)")
            if (status == 429) throw IOException("VRM is busy; try again in a minute")
            if (status !in 200..299) throw IOException(msg ?: "VRM error $status")
            if (j == null) throw IOException("Unexpected reply from VRM")
            if (!j.optBoolean("success", true)) throw IOException(msg ?: "VRM request failed")
            return j
        } finally {
            conn.disconnect()
        }
    }
}
