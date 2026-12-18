package com.solarwidget.sunsynk

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher

/** The two Sunsynk cloud regions the Sunsynk Connect app can use. */
enum class Server(val host: String, val source: String, val label: String) {
    SUNSYNK("api.sunsynk.net", "sunsynk", "Sunsynk (sunsynk.net)"),
    INTELESS("pv.inteless.com", "elinter", "E-Linter / Inteless (pv.inteless.com)"),
    DEYE("eu1-developer.deyecloud.com", "deye", "Deye Cloud"),
    VICTRON("vrmapi.victronenergy.com", "victron", "Victron VRM"),
    GROWATT("openapi.growatt.com", "growatt", "Growatt");

    /** The short name used in messages ("Couldn't reach Growatt"). */
    val brand: String get() = when (this) {
        SUNSYNK -> "Sunsynk"; INTELESS -> "E-Linter"; DEYE -> "Deye Cloud"; VICTRON -> "Victron VRM"; GROWATT -> "Growatt"
    }

    companion object {
        fun fromName(name: String?): Server = entries.firstOrNull { it.name == name } ?: SUNSYNK
    }
}

/* Update-time parsing */
/** Sunsynk's update times may or may not carry a time zone; without one, take the more recent reading. */
fun parseSunsynkTime(raw: String): Long? {
    if (raw.isBlank() || raw == "null") return null
    try { return java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli() } catch (e: Exception) { }
    try { return java.time.Instant.parse(raw).toEpochMilli() } catch (e: Exception) { }
    return try {
        val local = java.time.LocalDateTime.parse(raw.trim().replace(' ', 'T'))
        maxOf(
            local.atZone(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
            local.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        )
    } catch (e: Exception) { null }
}


class AuthException(message: String) : IOException(message)

data class Token(val accessToken: String, val expiresAtMillis: Long)

data class Plant(val id: Long, val name: String, val info: String = "", val sn: String = "")

/**
 * Small client for the (unofficial) Sunsynk Connect cloud API — the same one the
 * Sunsynk Connect app and website use. Login flow as of Nov 2025:
 *   1. GET  /anonymous/publicKey  (signed with an MD5 of a nonce)
 *   2. RSA-encrypt the password with that key
 *   3. POST /oauth/token/new      (signed again) -> bearer token
 */
class SunsynkApi(private val server: Server) : SolarCloud {

    private val base = "https://${server.host}"

    // ---------- Login ----------

    override fun login(username: String, password: String): Token {
        val source = server.source

        // Step 1: public key
        val keyNonce = System.currentTimeMillis()
        val keySign = md5("nonce=$keyNonce&source=${source}POWER_VIEW")
        val keyJson = request(
            "GET",
            "$base/anonymous/publicKey?source=$source&nonce=$keyNonce&sign=$keySign"
        )
        val publicKey = keyJson.optString("data", "")
        if (publicKey.isBlank()) {
            throw AuthException("Sunsynk didn't return a login key: ${keyJson.optString("msg", "unknown error")}")
        }

        // Step 2: encrypt the password
        val encrypted = rsaEncrypt(publicKey, password)

        // Step 3: get the token
        val tokenNonce = System.currentTimeMillis()
        val tokenSign = md5("nonce=$tokenNonce&source=sunsynk${publicKey.take(10)}")
        val body = JSONObject().apply {
            put("client_id", "csp-web")
            put("grant_type", "password")
            put("username", username)
            put("password", encrypted)
            put("source", source)
            put("nonce", tokenNonce)
            put("sign", tokenSign)
        }
        val json = request("POST", "$base/oauth/token/new", body = body)
        val data = json.optJSONObject("data")
        val access = data?.optString("access_token", "").orEmpty()
        if (!isSuccess(json) || access.isBlank()) {
            throw AuthException(json.optString("msg", "Login failed").ifBlank { "Login failed" })
        }
        // Tokens usually last days; refresh a bit early to be safe.
        val expiresIn = data!!.optLong("expires_in", 3600L).coerceAtLeast(300L)
        return Token(access, System.currentTimeMillis() + (expiresIn - 120) * 1000)
    }

    // ---------- Data ----------

    override fun plants(token: String): List<Plant> {
        val json = request("GET", "$base/api/v1/plants?page=1&limit=20&name=&status=", token)
        checkOk(json)
        val infos = json.optJSONObject("data")?.optJSONArray("infos") ?: return emptyList()
        return (0 until infos.length()).mapNotNull { i ->
            val p = infos.optJSONObject(i) ?: return@mapNotNull null
            val pac = p.optDouble("pac", Double.NaN)
            val place = listOf("city", "address").map { p.optString(it, "") }.firstOrNull { it.isNotBlank() && it != "null" }.orEmpty()
            val info = listOfNotNull(
                place.ifBlank { null },
                if (!pac.isNaN()) "Solar now ${Snapshot.power(pac)}" else null
            ).joinToString(" · ")
            Plant(p.optLong("id"), p.optString("name", "My system"), info)
        }
    }

    /** Live power flow — the same numbers as the flow diagram in the app. */
    override fun snapshot(token: String, plant: Plant): Snapshot {
        val flowJson = request("GET", "$base/api/v1/plant/energy/${plant.id}/flow", token)
        checkOk(flowJson)
        val f = flowJson.optJSONObject("data") ?: throw IOException("No flow data returned")

        // Daily solar total is a nice-to-have; ignore it if this call fails.
        var pvToday: Double? = null
        try {
            val rt = request("GET", "$base/api/v1/plant/${plant.id}/realtime?id=${plant.id}", token)
            if (isSuccess(rt)) {
                rt.optJSONObject("data")?.let { d ->
                    if (d.has("etoday")) pvToday = d.optDouble("etoday")
                }
            }
        } catch (e: IOException) {
            // ignore
        }

        return Snapshot(
            plantName = plant.name,
            soc = f.optDouble("soc", Double.NaN),
            pvW = f.optDouble("pvPower", 0.0),
            loadW = f.optDouble("loadOrEpsPower", 0.0),
            gridW = f.optDouble("gridOrMeterPower", 0.0),
            battW = f.optDouble("battPower", 0.0),
            charging = f.optBoolean("toBat", false),
            discharging = f.optBoolean("batTo", false),
            importing = f.optBoolean("gridTo", false),
            exporting = f.optBoolean("toGrid", false),
            pvTodayKwh = pvToday?.takeIf { !it.isNaN() },
            fetchedAt = System.currentTimeMillis()
        )
    }

    /** Day (5-minute power), month (daily kWh), year (monthly kWh) or total (yearly kWh) series. */
    override fun history(token: String, plantId: Long, period: Period, date: String?): List<HistSeries> {
        val q = StringBuilder("lan=en&id=$plantId")
        if (date != null) q.append("&date=").append(date)
        val json = request("GET", "$base/api/v1/plant/energy/$plantId/${period.path}?$q", token)
        checkOk(json)
        val infos = json.optJSONObject("data")?.optJSONArray("infos") ?: return emptyList()
        val out = ArrayList<HistSeries>()
        for (i in 0 until infos.length()) {
            val info = infos.optJSONObject(i) ?: continue
            val label = info.optString("label", "Series ${i + 1}")
            val records = info.optJSONArray("records") ?: continue
            val keys = ArrayList<String>(records.length())
            val values = FloatArray(records.length())
            var n = 0
            for (r in 0 until records.length()) {
                val rec = records.optJSONObject(r) ?: continue
                val v = rec.optDouble("value", Double.NaN)
                if (v.isNaN()) continue
                keys.add(rec.optString("time", (r + 1).toString()))
                values[n++] = v.toFloat()
            }
            if (n == 0) continue
            out.add(HistSeries(label, info.optString("unit", ""), Role.of(label), keys, values.copyOf(n)))
        }
        return out
    }

    override val supportsGridStatus get() = true
    override val supportsBatterySize get() = true

    override fun deviceId(token: String, plant: Plant): String? = inverterSn(token, plant.id)

    override fun extras(token: String, plant: Plant, wantGrid: Boolean, wantUpdate: Boolean, wantBattery: Boolean): Extras {
        val sn = plant.sn.ifBlank { return Extras() }
        return Extras(
            gridUp = if (wantGrid) runCatching { gridUp(token, sn) }.getOrNull() else null,
            lastUpdate = if (wantUpdate) runCatching { lastUpdate(token, sn) }.getOrNull() else null,
            batteryKwh = if (wantBattery) runCatching { batteryKwh(token, sn) }.getOrNull() else null
        )
    }

    /** Per-part details from the inverter's realtime endpoints. */
    override fun details(token: String, plant: Plant, part: Part): Details {
        val sn = plant.sn.ifBlank { return Details() }
        fun data(path: String): org.json.JSONObject? {
            val j = request("GET", "$base$path", token)
            return if (isSuccess(j)) j.optJSONObject("data") else null
        }
        fun num(o: org.json.JSONObject?, vararg keys: String): Double? {
            if (o == null) return null
            for (k in keys) { val v = o.optDouble(k, Double.NaN); if (!v.isNaN()) return v }
            return null
        }
        fun kwh(v: Double?) = v?.let { "%.1f kWh".format(it) }
        val rows = ArrayList<DetailRow>()
        fun add(label: String, value: String?, sub: String = "") { if (value != null) rows.add(DetailRow(label, value, sub)) }
        when (part) {
            Part.SOLAR -> {
                val d = data("/api/v1/inverter/$sn/realtime/input")
                val strings = ArrayList<PvString>()
                d?.optJSONArray("pvIV")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val w = o.optDouble("ppv", 0.0).toFloat()
                        val v = o.optDouble("vpv", 0.0).toFloat()
                        if (w <= 0f && v <= 0f) continue
                        strings.add(PvString("Panels ${o.optInt("pvNo", i + 1)} (PV${o.optInt("pvNo", i + 1)})", v, o.optDouble("ipv", 0.0).toFloat(), w))
                    }
                }
                add("Made today", kwh(num(d, "etoday")))
                add("Made in total", num(d, "etotal")?.let { if (it >= 1000) "%.1f MWh".format(it / 1000) else "%.0f kWh".format(it) })
                return Details(rows, strings)
            }
            Part.BATTERY -> {
                val d = data("/api/v1/inverter/battery/$sn/realtime?sn=$sn&lan=en")
                add("Voltage", num(d, "voltage")?.let { "%.1f V".format(it) })
                add("Current", num(d, "current")?.let { "%.1f A".format(kotlin.math.abs(it)) })
                add("Temperature", num(d, "temp", "bmsTemp")?.let { "%.0f °C".format(it) })
                add("Charged today", kwh(num(d, "etodayChg")))
                add("Discharged today", kwh(num(d, "etodayDischg")))
            }
            Part.GRID -> {
                val d = data("/api/v1/inverter/grid/$sn/realtime?sn=$sn")
                val volt = d?.optJSONArray("vip")?.optJSONObject(0)?.optDouble("volt", Double.NaN)?.takeIf { !it.isNaN() }
                add("Voltage", volt?.let { "%.0f V".format(it) })
                add("Frequency", num(d, "fac")?.let { "%.1f Hz".format(if (it > 100) it / 100 else it) })
                add("Bought today", kwh(num(d, "etodayFrom")))
                add("Sold today", kwh(num(d, "etodayTo")))
            }
            Part.HOME -> {
                val d = data("/api/v1/inverter/load/$sn/realtime?sn=$sn")
                add("Used today", kwh(num(d, "dailyUsed")))
                val total = num(d, "totalPower")
                val backup = num(d, "upsPowerTotal")
                add("Backup circuit", backup?.let { Snapshot.power(it) }, "essential loads")
                if (total != null && backup != null && total >= backup) add("Other circuits", Snapshot.power(total - backup), "off during outages")
            }
        }
        return Details(rows)
    }

    /** Serial number of the plant's first inverter (needed for grid and battery details). */
    fun inverterSn(token: String, plantId: Long): String? {
        val json = request("GET", "$base/api/v1/plant/$plantId/inverters?page=1&limit=10&status=-1&type=-2", token)
        checkOk(json)
        val infos = json.optJSONObject("data")?.optJSONArray("infos") ?: return null
        for (i in 0 until infos.length()) {
            val sn = infos.optJSONObject(i)?.optString("sn", "").orEmpty()
            if (sn.isNotBlank()) return sn
        }
        return null
    }

    /** true if the inverter sees grid voltage, false if not, null if unknown. */
    fun gridUp(token: String, sn: String): Boolean? {
        val json = request("GET", "$base/api/v1/inverter/grid/$sn/realtime?sn=$sn", token)
        if (!isSuccess(json)) return null
        val vip = json.optJSONObject("data")?.optJSONArray("vip") ?: return null
        if (vip.length() == 0) return null
        for (i in 0 until vip.length()) {
            if ((vip.optJSONObject(i)?.optDouble("volt", 0.0) ?: 0.0) > 100.0) return true
        }
        return false
    }

    /** When the inverter last sent readings, in epoch ms, or null if unknown. */
    fun lastUpdate(token: String, sn: String): Long? {
        val json = request("GET", "$base/api/v1/inverter/$sn", token)
        if (!isSuccess(json)) return null
        return parseSunsynkTime(json.optJSONObject("data")?.optString("updateAt", "").orEmpty())
    }

    /** Usable battery size in kWh from the battery's capacity (Ah) and voltage, or null. */
    fun batteryKwh(token: String, sn: String): Float? {
        val json = request("GET", "$base/api/v1/inverter/battery/$sn/realtime?sn=$sn&lan=en", token)
        if (!isSuccess(json)) return null
        val d = json.optJSONObject("data") ?: return null
        val ah = d.optDouble("capacity", Double.NaN).takeIf { !it.isNaN() && it > 0 }
            ?: d.optDouble("correctCap", Double.NaN).takeIf { !it.isNaN() && it > 0 } ?: return null
        var volts = d.optDouble("voltage", Double.NaN)
        if (volts.isNaN() || volts < 10) volts = d.optDouble("bmsVolt", Double.NaN)
        if (volts.isNaN() || volts < 10) volts = 51.2
        val kwh = (ah * volts / 1000.0).toFloat()
        return kwh.takeIf { it in 1f..300f }
    }

    // ---------- Helpers ----------

    private fun isSuccess(json: JSONObject): Boolean =
        json.optString("msg") == "Success" || json.optInt("code", -1) == 0

    private fun checkOk(json: JSONObject) {
        if (isSuccess(json)) return
        val code = json.optInt("code", -1)
        val msg = json.optString("msg", "Request failed")
        if (code == 401 || msg.contains("token", ignoreCase = true)) throw AuthException(msg)
        throw IOException(msg)
    }

    private fun request(method: String, url: String, token: String? = null, body: JSONObject? = null): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) SolarWidget/1.0")
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            if (status == 401 || status == 403) throw AuthException("Not signed in (HTTP $status)")
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val msg = runCatching { JSONObject(text).optString("msg") }.getOrNull()
                throw IOException("Sunsynk server error ${status}${if (!msg.isNullOrBlank()) ": $msg" else ""}")
            }
            return try {
                JSONObject(text)
            } catch (e: Exception) {
                throw IOException("Unexpected reply from Sunsynk")
            }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        fun rsaEncrypt(publicKeyBase64: String, plain: String): String {
            val clean = publicKeyBase64
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace("\\s".toRegex(), "")
            val key = KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(clean)))
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
        }
    }
}
