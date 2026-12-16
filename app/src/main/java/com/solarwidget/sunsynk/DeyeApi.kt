package com.solarwidget.sunsynk

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Deye Cloud's data centres. */
enum class DeyeRegion(val host: String, val label: String) {
    EU("eu1-developer.deyecloud.com", "Europe / Africa"),
    US("us1-developer.deyecloud.com", "Americas"),
    APAC("apc1-developer.deyecloud.com", "Asia-Pacific");

    companion object {
        fun fromName(n: String?) = entries.firstOrNull { it.name == n } ?: EU
    }
}

/**
 * Deye Cloud through its official developer API. Each person needs their own App ID and
 * App Secret from developer.deyecloud.com, plus their normal Deye Cloud email and password.
 */
class DeyeApi(region: DeyeRegion, private val appId: String, private val appSecret: String) : SolarCloud {
    private val base = "https://${region.host}/v1.0"

    override fun login(username: String, password: String): Token {
        if (appId.isBlank() || appSecret.isBlank()) throw AuthException("Add your Deye App ID and App Secret")
        val body = JSONObject().apply {
            put("appSecret", appSecret)
            if ("@" in username) put("email", username.trim()) else put("username", username.trim())
            put("password", sha256(password))
        }
        val j = post("/account/token?appId=${appId.trim()}", body, null)
        val token = j.optString("accessToken", "")
        if (!j.optBoolean("success", false) || token.isBlank()) {
            throw AuthException(j.optString("msg", "Deye Cloud sign-in failed").ifBlank { "Deye Cloud sign-in failed" })
        }
        val expires = j.optString("expiresIn", "").toLongOrNull()?.coerceAtLeast(600L) ?: 86_400L
        return Token(token, System.currentTimeMillis() + (expires - 300) * 1000)
    }

    override fun plants(token: String): List<Plant> {
        val j = post("/station/list", JSONObject().put("page", 1).put("size", 50), token)
        ok(j)
        val list = j.optJSONArray("stationList") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val s = list.optJSONObject(i) ?: return@mapNotNull null
            val pv = s.optDouble("generationPower", Double.NaN)
            val place = s.optString("locationAddress", "").takeIf { it.isNotBlank() && it != "null" }
            val info = listOfNotNull(place, if (!pv.isNaN()) "Solar now ${Snapshot.power(pv)}" else null).joinToString(" · ")
            Plant(s.optLong("id", s.optLong("stationId")), s.optString("name", s.optString("stationName", "My system")), info)
        }
    }

    override fun snapshot(token: String, plant: Plant): Snapshot {
        val j = latest(token, plant.id)
        val pv = j.optDouble("generationPower", 0.0)
        val load = j.optDouble("consumptionPower", 0.0)
        val charge = j.optDouble("chargePower", Double.NaN)
        val discharge = j.optDouble("dischargePower", Double.NaN)
        val batt = j.optDouble("batteryPower", 0.0)
        val buy = j.optDouble("purchasePower", Double.NaN)
        val sell = j.optDouble("gridPower", Double.NaN)
        val net = j.optDouble("wirePower", 0.0)

        // Prefer the separate charge/discharge and buy/sell values; fall back to signed totals.
        val charging = if (!charge.isNaN()) charge > 5 else batt < -5
        val discharging = if (!discharge.isNaN()) discharge > 5 else batt > 5
        val battW = when {
            charging && !charge.isNaN() -> charge
            discharging && !discharge.isNaN() -> discharge
            else -> kotlin.math.abs(batt)
        }
        val importing = if (!buy.isNaN()) buy > 5 else net > 5
        val exporting = if (!sell.isNaN()) sell > 5 else net < -5
        val gridW = when {
            importing && !buy.isNaN() -> buy
            exporting && !sell.isNaN() -> sell
            else -> kotlin.math.abs(net)
        }
        val today = runCatching { dayTotals(token, plant.id, LocalDate.now()) }.getOrNull()
        return Snapshot(
            plantName = plant.name,
            soc = j.optDouble("batterySOC", Double.NaN),
            pvW = pv, loadW = load, gridW = gridW, battW = battW,
            charging = charging, discharging = discharging,
            importing = importing, exporting = exporting,
            pvTodayKwh = today?.optDouble("generationValue", Double.NaN)?.takeIf { !it.isNaN() },
            fetchedAt = System.currentTimeMillis()
        )
    }

    override fun extras(token: String, plant: Plant, wantGrid: Boolean, wantUpdate: Boolean, wantBattery: Boolean): Extras {
        if (!wantUpdate) return Extras()
        val t = runCatching { latest(token, plant.id).opt("lastUpdateTime") }.getOrNull()
        return Extras(lastUpdate = epoch(t))
    }

    /** Deye Cloud gives station totals for today rather than per-device readings. */
    override fun details(token: String, plant: Plant, part: Part): Details {
        val d = dayTotals(token, plant.id, LocalDate.now()) ?: return Details()
        fun kwh(k: String) = d.optDouble(k, Double.NaN).takeIf { !it.isNaN() }?.let { "%.1f kWh".format(it) }
        val rows = ArrayList<DetailRow>()
        fun add(label: String, value: String?) { if (value != null) rows.add(DetailRow(label, value)) }
        when (part) {
            Part.SOLAR -> add("Made today", kwh("generationValue"))
            Part.BATTERY -> { add("Charged today", kwh("chargeValue")); add("Discharged today", kwh("dischargeValue")) }
            Part.GRID -> { add("Bought today", kwh("purchaseValue")); add("Sold today", kwh("gridValue")) }
            Part.HOME -> add("Used today", kwh("consumptionValue"))
        }
        return Details(rows)
    }

    override fun history(token: String, plantId: Long, period: Period, date: String?): List<HistSeries> = when (period) {
        Period.DAY -> dayCurves(token, plantId, LocalDate.parse(date ?: LocalDate.now().toString()))
        Period.MONTH -> {
            val ym = YearMonth.parse(date ?: YearMonth.now().toString())
            val end = minOf(ym.atEndOfMonth(), LocalDate.now())
            energySeries(items(token, plantId, 2, ym.atDay(1).toString(), end.toString())) { it.optString("date").ifBlank { dateOf(it) } }
        }
        Period.YEAR -> {
            val y = (date ?: LocalDate.now().year.toString()).toInt()
            energySeries(items(token, plantId, 3, "$y-01", "$y-12")) { "%d-%02d".format(it.optInt("year", y), it.optInt("month", 1)) }
        }
        Period.TOTAL -> {
            // Monthly records a year at a time, added up per year (the API allows 12 months per request).
            val byYear = LinkedHashMap<Int, JSONObject>()
            val now = LocalDate.now().year
            for (y in now - 9..now) {
                val months = runCatching { items(token, plantId, 3, "$y-01", "$y-12") }.getOrDefault(emptyList())
                for (m in months) {
                    val acc = byYear.getOrPut(y) { JSONObject().put("year", y) }
                    for (k in ENERGY_KEYS.keys) acc.put(k, acc.optDouble(k, 0.0) + m.optDouble(k, 0.0))
                }
            }
            energySeries(byYear.values.filter { o -> ENERGY_KEYS.keys.any { o.optDouble(it, 0.0) > 0 } }) { it.optInt("year").toString() }
        }
    }

    // ---------- Helpers ----------

    private fun latest(token: String, stationId: Long): JSONObject {
        val j = post("/station/latest", JSONObject().put("stationId", stationId), token)
        ok(j)
        return j
    }

    /** Today's (or any day's) energy totals for the station. */
    private fun dayTotals(token: String, stationId: Long, day: LocalDate): JSONObject? =
        items(token, stationId, 2, day.toString(), day.toString()).firstOrNull()

    private fun items(token: String, stationId: Long, granularity: Int, start: String, end: String): List<JSONObject> {
        val body = JSONObject().put("stationId", stationId).put("granularity", granularity).put("startAt", start).put("endAt", end)
        val j = post("/station/history", body, token)
        ok(j)
        val arr = j.optJSONArray("stationDataItems") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    /** Intraday power curves, if Deye Cloud provides them for this station. */
    private fun dayCurves(token: String, stationId: Long, day: LocalDate): List<HistSeries> {
        val list = items(token, stationId, 1, day.toString(), day.toString())
        if (list.isEmpty()) return emptyList()
        val keys = ArrayList<String>()
        val cols = linkedMapOf("PV" to ArrayList<Float>(), "Load" to ArrayList(), "Grid" to ArrayList(),
            "Battery" to ArrayList(), "SOC" to ArrayList())
        for (o in list) {
            val t = epoch(o.opt("timeStamp") ?: o.opt("time") ?: o.opt("collectionTime")) ?: continue
            val local = java.time.Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())
            keys.add("%02d:%02d".format(local.hour, local.minute))
            cols.getValue("PV").add(o.optDouble("generationPower", 0.0).toFloat())
            cols.getValue("Load").add(o.optDouble("consumptionPower", 0.0).toFloat())
            val buy = o.optDouble("purchasePower", Double.NaN); val sell = o.optDouble("gridPower", Double.NaN)
            cols.getValue("Grid").add((if (!buy.isNaN() || !sell.isNaN()) (if (buy.isNaN()) 0.0 else buy) - (if (sell.isNaN()) 0.0 else sell) else o.optDouble("wirePower", 0.0)).toFloat())
            cols.getValue("Battery").add(o.optDouble("batteryPower", 0.0).toFloat())
            cols.getValue("SOC").add(o.optDouble("batterySOC", Double.NaN).toFloat())
        }
        if (keys.isEmpty()) return emptyList()
        return cols.mapNotNull { (label, vals) ->
            if (vals.all { it.isNaN() || it == 0f }) null
            else HistSeries(label, if (label == "SOC") "%" else "W", Role.of(label), keys, vals.map { if (it.isNaN()) 0f else it }.toFloatArray())
        }
    }

    private fun energySeries(items: List<JSONObject>, key: (JSONObject) -> String): List<HistSeries> {
        if (items.isEmpty()) return emptyList()
        val keys = items.map(key)
        return ENERGY_KEYS.mapNotNull { (field, label) ->
            if (items.none { it.has(field) }) null
            else HistSeries(label, "kWh", Role.of(label), keys, items.map { it.optDouble(field, 0.0).toFloat() }.toFloatArray())
        }
    }

    private fun dateOf(o: JSONObject) = "%d-%02d-%02d".format(o.optInt("year"), o.optInt("month"), o.optInt("day"))

    private fun ok(j: JSONObject) {
        if (j.optBoolean("success", true)) return
        val msg = j.optString("msg", "Deye Cloud request failed")
        if ("token" in msg.lowercase() || j.optString("code") == "2101019") throw AuthException(msg)
        throw IOException(msg)
    }

    private fun post(path: String, body: JSONObject, token: String?): JSONObject {
        val conn = URL("$base$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000; conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            if (status == 401 || status == 403) throw AuthException("Not signed in to Deye Cloud (HTTP $status)")
            val text = (if (status in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw IOException("Deye Cloud error $status")
            return try { JSONObject(text) } catch (e: Exception) { throw IOException("Unexpected reply from Deye Cloud") }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** Deye's energy fields and the names the charts show. */
        private val ENERGY_KEYS = linkedMapOf(
            "generationValue" to "Solar", "consumptionValue" to "Home load", "purchaseValue" to "Import",
            "gridValue" to "Export", "chargeValue" to "Charge", "dischargeValue" to "Discharge"
        )

        fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /** Epoch seconds or milliseconds (number or text) to milliseconds. */
        fun epoch(v: Any?): Long? {
            val n = when (v) {
                is Number -> v.toLong()
                is String -> v.toLongOrNull() ?: return parseSunsynkTime(v)
                else -> return null
            }
            return if (n < 10_000_000_000L) n * 1000 else n
        }
    }
}
