package com.solarwidget.sunsynk

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.LocalDate
import java.time.YearMonth

/**
 * Growatt's ShineServer cloud, through the same (unofficial) endpoints the ShinePhone app uses,
 * signed in with the normal Growatt username and password. The Home Assistant integration and
 * the growattServer Python library use these too.
 *
 * Growatt keeps a sign-in as cookies, so the app's "session token" here is the cookie header.
 * Each system type answers on its own endpoint:
 *  - storage: off-grid and hybrid storage inverters such as the SPF series
 *  - mix:     SPH hybrid inverters
 *  - tlx:     MIN / MOD / MID inverters, with or without a battery
 * The plant's main device is found once and remembered as "type:serial" (passed back in as [device]).
 */
class GrowattApi(private val device: String = "") : SolarCloud {
    private val base = "https://openapi.growatt.com/"

    override fun login(username: String, password: String): Token {
        val conn = open("newTwoLoginAPI.do", null)
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val body = "userName=${enc(username.trim())}&password=${enc(hash(password))}"
            conn.outputStream.use { it.write(body.toByteArray()) }
            val status = conn.responseCode
            if (status == 429) throw IOException("Growatt is limiting sign-ins; try again in a few minutes")
            if (status == 403) throw IOException("Growatt refused the connection (HTTP 403). Try again later, or on another network")
            val text = read(conn, status)
            val back = runCatching { JSONObject(text).optJSONObject("back") }.getOrNull()
                ?: throw IOException("Unexpected reply from Growatt")
            if (!back.optBoolean("success", false)) {
                when (back.optString("msg")) {
                    // 507: Growatt's rate limit (it answers HTTP 200 with this code).
                    "507" -> throw IOException("Growatt is limiting sign-ins; try again in a few minutes")
                    "501", "502" -> throw AuthException("Wrong username or password")
                    else -> throw AuthException(back.optString("error", back.optString("msg", "")).ifBlank { "Growatt sign-in failed" })
                }
            }
            val cookies = conn.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }
                .flatMap { it.value }.map { it.substringBefore(';') }.filter { it.isNotBlank() }
            if (cookies.isEmpty()) throw IOException("Growatt didn't start a session")
            val userId = back.optJSONObject("user")?.optString("id", "") ?: ""
            // Session cookies, plus the user id (needed for the plant list), kept together.
            return Token("$userId|${cookies.joinToString("; ")}", System.currentTimeMillis() + 6 * 3_600_000L)
        } finally {
            conn.disconnect()
        }
    }

    override fun plants(token: String): List<Plant> {
        val userId = token.substringBefore('|')
        val j = getJson("PlantListAPI.do?userId=${enc(userId)}", token)
        val back = j.optJSONObject("back") ?: j
        val list = back.optJSONArray("data") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val p = list.optJSONObject(i) ?: return@mapNotNull null
            val id = p.optString("plantId").toLongOrNull() ?: return@mapNotNull null
            val now = p.optString("currentPower", "").takeIf { it.isNotBlank() && it != "null" }
            Plant(id, p.optString("plantName", "My system").ifBlank { "My system" }, now?.let { "Solar now $it" }.orEmpty())
        }
    }

    /** The plant's main inverter, as "type:serial" (storage, mix or tlx are preferred). */
    override fun deviceId(token: String, plant: Plant): String? {
        val devices = runCatching {
            getJson("newTwoPlantAPI.do?op=getAllDeviceListTwo&plantId=${plant.id}&pageNum=1&pageSize=20", token).optJSONArray("deviceList")
        }.getOrNull()?.takeIf { it.length() > 0 }
            ?: runCatching { getJson("newTwoPlantAPI.do?op=getAllDeviceList&plantId=${plant.id}&language=1", token).optJSONArray("deviceList") }.getOrNull()
            ?: return null
        val found = (0 until devices.length()).mapNotNull { devices.optJSONObject(it) }
            .map { it.optString("deviceType").lowercase() to it.optString("deviceSn") }
            .filter { it.second.isNotBlank() }
        val best = listOf("storage", "mix", "tlx", "spa", "inverter", "max")
            .firstNotNullOfOrNull { t -> found.firstOrNull { it.first == t } } ?: found.firstOrNull() ?: return null
        return "${best.first}:${best.second}"
    }

    override fun snapshot(token: String, plant: Plant): Snapshot {
        val type = plant.sn.substringBefore(':', "")
        val sn = plant.sn.substringAfter(':', "")
        val r = when (type) {
            "storage" -> storage(token, plant.id, sn)
            "mix" -> mix(token, plant.id, sn)
            "tlx" -> tlx(token, sn)
            else -> inverter(token, sn)
        }
        return Snapshot(
            plantName = plant.name, soc = r.soc,
            pvW = r.pv.coerceAtLeast(0.0), loadW = r.load.coerceAtLeast(0.0),
            gridW = if (r.buy > 5) r.buy else r.sell, battW = if (r.charge > 5) r.charge else r.discharge,
            charging = r.charge > 5, discharging = r.discharge > 5 && r.charge <= 5,
            importing = r.buy > 5, exporting = r.sell > 5 && r.buy <= 5,
            pvTodayKwh = r.pvToday, fetchedAt = System.currentTimeMillis())
    }

    override fun details(token: String, plant: Plant, part: Part): Details {
        val type = plant.sn.substringBefore(':', ""); val sn = plant.sn.substringAfter(':', "")
        val r = runCatching {
            when (type) { "storage" -> storage(token, plant.id, sn); "mix" -> mix(token, plant.id, sn); "tlx" -> tlx(token, sn); else -> inverter(token, sn) }
        }.getOrNull() ?: return Details()
        val rows = ArrayList<DetailRow>()
        fun add(label: String, v: Double?, fmt: String) { if (v != null && !v.isNaN()) rows.add(DetailRow(label, fmt.format(v))) }
        when (part) {
            Part.SOLAR -> add("Made today", r.pvToday, "%.1f kWh")
            Part.BATTERY -> { add("Voltage", r.battV, "%.1f V"); add("Charged today", r.chargeToday, "%.1f kWh"); add("Discharged today", r.dischargeToday, "%.1f kWh") }
            Part.GRID -> { add("Bought today", r.buyToday, "%.1f kWh"); add("Sold today", r.sellToday, "%.1f kWh") }
            Part.HOME -> add("Used today", r.loadToday, "%.1f kWh")
        }
        return Details(rows)
    }

    override fun history(token: String, plantId: Long, period: Period, date: String?): List<HistSeries> = when (period) {
        Period.DAY -> dayCurves(token, plantId, LocalDate.parse(date ?: LocalDate.now().toString()))
        Period.MONTH -> {
            val ym = YearMonth.parse(date ?: YearMonth.now().toString())
            solarBars(token, plantId, 1, ym.atDay(1).toString()) { k -> dayKey(ym, k) }
        }
        Period.YEAR -> {
            val y = (date ?: LocalDate.now().year.toString()).toInt()
            solarBars(token, plantId, 2, "%d-01".format(y)) { k -> monthKey(y, k) }
        }
        Period.TOTAL -> emptyList()   // Growatt's app doesn't offer a per-year view through these endpoints
    }

    // ---------- Readings by system type ----------

    private class Reading(
        val soc: Double = Double.NaN, val pv: Double = 0.0, val load: Double = 0.0,
        val buy: Double = 0.0, val sell: Double = 0.0, val charge: Double = 0.0, val discharge: Double = 0.0,
        val pvToday: Double? = null, val battV: Double? = null,
        val chargeToday: Double? = null, val dischargeToday: Double? = null,
        val buyToday: Double? = null, val sellToday: Double? = null, val loadToday: Double? = null)

    /** SPF and other storage inverters: watts. */
    private fun storage(token: String, plantId: Long, sn: String): Reading {
        val p = getJson("newStorageAPI.do?op=getStorageParams_sacolar&storageId=${enc(sn)}", token)
        val d = p.optJSONObject("storageDetailBean") ?: p.optJSONObject("obj")?.optJSONObject("storageDetailBean") ?: p
        val e = runCatching { postJson("newStorageAPI.do?op=getEnergyOverviewData_sacolar&plantId=$plantId&storageSn=${enc(sn)}", token).optJSONObject("obj") }.getOrNull()
        fun n(k: String, o: JSONObject? = d) = num(o, k)
        val pCharge = n("pCharge") ?: 0.0
        val pDischarge = n("pDisCharge") ?: n("pdisCharge") ?: 0.0
        // Some firmware gives one signed figure in pCharge (− for discharging).
        val charge = if (pCharge > 0) pCharge else 0.0
        val discharge = if (pDischarge > 0) pDischarge else if (pCharge < 0) -pCharge else 0.0
        return Reading(
            soc = n("capacity") ?: Double.NaN,
            pv = (n("ppv") ?: 0.0) + (n("ppv2") ?: 0.0),
            load = n("outPutPower") ?: 0.0,
            buy = n("pAcInPut") ?: 0.0, sell = 0.0,
            charge = charge, discharge = discharge,
            pvToday = n("epvToday", e) ?: n("epvToday"),
            battV = n("vBat"),
            chargeToday = n("eChargeToday", e) ?: n("eChargeToday"),
            dischargeToday = n("eBatDisChargeToday", e) ?: n("eBatDisChargeToday"),
            buyToday = n("eToUserToday", e) ?: n("eToUserToday"),
            loadToday = n("eopDischrToday", e) ?: n("eopDischrToday"))
    }

    /** SPH hybrids: most live figures in kW. */
    private fun mix(token: String, plantId: Long, sn: String): Reading {
        val s = postJson("newMixApi.do?op=getSystemStatus_KW&mixId=${enc(sn)}&plantId=$plantId", token).optJSONObject("obj") ?: JSONObject()
        val info = runCatching { getJson("newMixApi.do?op=getMixInfo&mixId=${enc(sn)}&plantId=$plantId", token).optJSONObject("obj") }.getOrNull()
        val totals = runCatching { postJson("newMixApi.do?op=getEnergyOverview&mixId=${enc(sn)}&plantId=$plantId", token).optJSONObject("obj") }.getOrNull()
        val kw = 1000.0
        fun n(o: JSONObject?, k: String) = num(o, k)
        return Reading(
            soc = n(s, "SOC") ?: n(info, "capacity") ?: Double.NaN,
            pv = (n(s, "ppv") ?: 0.0) * kw,
            load = (n(s, "pLocalLoad") ?: 0.0) * kw,
            buy = (n(s, "pactouser") ?: 0.0) * kw, sell = (n(s, "pactogrid") ?: 0.0) * kw,
            charge = (n(s, "chargePower") ?: 0.0) * kw, discharge = (n(s, "pdisCharge1") ?: 0.0) * kw,
            pvToday = n(totals, "epvToday") ?: n(info, "epvToday"),
            battV = n(s, "vBat"),
            chargeToday = n(totals, "eBatChargeToday"), dischargeToday = n(totals, "eBatDisChargeToday"),
            sellToday = n(totals, "etoGridToday"), loadToday = n(totals, "elocalLoadToday"))
    }

    /** MIN / MOD / MID inverters: watts. */
    private fun tlx(token: String, sn: String): Reading {
        val j = getJson("newTlxApi.do?op=getTlxDetailData&id=${enc(sn)}", token)
        val d = j.optJSONObject("data") ?: j.optJSONObject("obj") ?: j
        fun n(k: String) = num(d, k)
        val pv = (1..4).sumOf { n("ppv$it") ?: 0.0 }.takeIf { it > 0 } ?: n("ppv") ?: 0.0
        return Reading(
            soc = n("bmsSoc") ?: n("soc") ?: Double.NaN,
            pv = pv,
            load = n("pacToLocalLoad") ?: 0.0,
            buy = n("pacToUserTotal") ?: 0.0, sell = n("pacToGridTotal") ?: 0.0,
            charge = (n("bdc1ChargePower") ?: 0.0) + (n("bdc2ChargePower") ?: 0.0),
            discharge = (n("bdc1DischargePower") ?: 0.0) + (n("bdc2DischargePower") ?: 0.0),
            pvToday = n("epvToday"),
            chargeToday = n("echargeToday"), dischargeToday = n("edischargeToday"),
            buyToday = n("etoUserToday"), sellToday = n("etoGridToday"), loadToday = n("elocalLoadToday"))
    }

    /** Grid-tie inverters without a battery. */
    private fun inverter(token: String, sn: String): Reading {
        val j = getJson("newInverterAPI.do?op=getInverterDetailData_two&inverterId=${enc(sn)}", token)
        val d = j.optJSONObject("data") ?: j.optJSONObject("obj") ?: j
        return Reading(pv = num(d, "pac") ?: num(d, "ppv") ?: 0.0, pvToday = num(d, "eacToday") ?: num(d, "e_today"))
    }

    // ---------- History ----------

    /** 5-minute curves for the day, where Growatt has them for the system type. */
    private fun dayCurves(token: String, plantId: Long, day: LocalDate): List<HistSeries> {
        val dev = device
        val type = dev.substringBefore(':', ""); val sn = dev.substringAfter(':', "")
        val chart = runCatching {
            when (type) {
                "mix" -> postJson("newMixApi.do?op=getEnergyProdAndCons_KW&plantId=$plantId&mixId=${enc(sn)}&type=0&date=$day", token).optJSONObject("obj")
                "tlx" -> postForm("newTlxApi.do?op=getEnergyProdAndCons_KW", token,
                    "date=$day&plantId=$plantId&language=1&id=${enc(sn)}&type=0").optJSONObject("obj")
                else -> postJson("newPlantAPI.do?action=getEnergyStorageData&date=$day&type=0&plantId=$plantId", token)
            }
        }.getOrNull()?.optJSONObject("chartData")
        if (chart != null && chart.length() > 0) {
            val keys = chart.keys().asSequence().toList().sorted()
            fun col(k: String) = FloatArray(keys.size) { i -> ((num(chart.optJSONObject(keys[i]), k) ?: 0.0) * 1000).toFloat() }
            val out = mutableListOf(HistSeries("PV", "W", Role.SOLAR, keys, col("ppv")))
            val load = col("sysOut"); if (load.any { it != 0f }) out.add(HistSeries("Load", "W", Role.HOME, keys, load))
            if (type == "mix" || type == "tlx") {
                val buy = col("pacToUser"); val sell = col("pacToGrid")
                val grid = FloatArray(keys.size) { buy[it] - sell[it] }
                if (grid.any { it != 0f }) out.add(HistSeries("Grid", "W", Role.GRID, keys, grid))
                val dis = col("pdischarge"); if (dis.any { it != 0f }) out.add(HistSeries("Battery", "W", Role.BATTERY, keys, dis))
            }
            return out.filter { s -> s.values.any { it != 0f } }
        }
        // Otherwise the plant's solar power through the day.
        val back = getJson("PlantDetailAPI.do?plantId=$plantId&type=0&date=$day", token).optJSONObject("back") ?: return emptyList()
        val data = back.optJSONObject("data") ?: return emptyList()
        val keys = data.keys().asSequence().toList().sorted()
        if (keys.isEmpty()) return emptyList()
        val unitKw = back.optJSONObject("plantData")?.optString("currentPowerUnit")?.contains("k", true) ?: true
        return listOf(HistSeries("PV", "W", Role.SOLAR, keys,
            FloatArray(keys.size) { ((data.optString(keys[it]).toDoubleOrNull() ?: 0.0) * if (unitKw) 1000 else 1).toFloat() }))
    }

    /** Solar energy per day (in a month) or per month (in a year). */
    private fun solarBars(token: String, plantId: Long, type: Int, date: String, key: (String) -> String): List<HistSeries> {
        val back = getJson("PlantDetailAPI.do?plantId=$plantId&type=$type&date=$date", token).optJSONObject("back") ?: return emptyList()
        val data = back.optJSONObject("data") ?: return emptyList()
        val raw = data.keys().asSequence().toList().sortedBy { it.filter(Char::isDigit).toLongOrNull() ?: 0L }
        if (raw.isEmpty()) return emptyList()
        return listOf(HistSeries("Solar", "kWh", Role.SOLAR, raw.map(key),
            FloatArray(raw.size) { (data.optString(raw[it]).toDoubleOrNull() ?: 0.0).toFloat() }))
    }

    private fun dayKey(ym: YearMonth, k: String): String {
        val d = k.toIntOrNull() ?: return k
        return "%d-%02d-%02d".format(ym.year, ym.monthValue, d)
    }
    private fun monthKey(y: Int, k: String): String {
        val m = k.toIntOrNull() ?: return k
        return "%d-%02d".format(y, m)
    }

    // ---------- HTTP ----------

    private fun num(o: JSONObject?, k: String): Double? {
        if (o == null || !o.has(k)) return null
        return when (val v = o.opt(k)) {
            is Number -> v.toDouble()
            is String -> v.replace(Regex("[^0-9.\\-]"), "").toDoubleOrNull()
            else -> null
        }
    }

    private fun open(path: String, token: String?): HttpURLConnection {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000; conn.readTimeout = 25_000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", agent)
        conn.setRequestProperty("Accept", "application/json")
        if (token != null) conn.setRequestProperty("Cookie", token.substringAfter('|'))
        return conn
    }

    private fun read(conn: HttpURLConnection, status: Int): String =
        (if (status in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()

    private fun json(conn: HttpURLConnection): JSONObject {
        val status = conn.responseCode
        // An expired session sends the app back to the login page.
        if (status in 300..399 || status == 401 || status == 403) throw AuthException("Growatt session ended")
        val text = read(conn, status)
        if (status !in 200..299) throw IOException("Growatt error $status")
        if (text.trimStart().startsWith("<")) throw AuthException("Growatt session ended")
        return try { JSONObject(text) } catch (e: Exception) { throw IOException("Unexpected reply from Growatt") }
    }

    private fun getJson(path: String, token: String): JSONObject {
        val c = open(path, token)
        try { return json(c) } finally { c.disconnect() }
    }

    private fun postJson(path: String, token: String): JSONObject = postForm(path, token, "")

    private fun postForm(path: String, token: String, form: String): JSONObject {
        val c = open(path, token)
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(form.toByteArray()) }
            return json(c)
        } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        /** Like the ShinePhone app's, with a random suffix per install session so users don't share a rate limit. */
        private val agent = "Dalvik/2.1.0 (Linux; U; Android 14; Solar Glance) - " + (10000..99999).random()

        /** Growatt's password hash: MD5 in hex, with a '0' at each even position changed to 'c'. */
        fun hash(password: String): String {
            val hex = MessageDigest.getInstance("MD5").digest(password.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }.toCharArray()
            for (i in hex.indices step 2) if (hex[i] == '0') hex[i] = 'c'
            return String(hex)
        }
    }
}
