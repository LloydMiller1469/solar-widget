package com.solarwidget.sunsynk

import android.content.Context
import androidx.core.content.edit

/** Everything the app remembers: login, chosen system, cached reading. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("solarwidget", Context.MODE_PRIVATE)

    var username: String
        get() = sp.getString("username", "").orEmpty()
        set(v) = sp.edit { putString("username", v) }

    var password: String?
        get() = sp.getString("password_enc", null)?.let { SecureStore.decrypt(it) }
        set(v) = sp.edit {
            if (v == null) remove("password_enc") else putString("password_enc", SecureStore.encrypt(v))
        }

    var server: Server
        get() = Server.fromName(sp.getString("server", null))
        set(v) = sp.edit { putString("server", v.name) }

    /** Minutes between background refreshes (Android's minimum is 15). */
    var intervalMinutes: Int
        get() = sp.getInt("interval", 15)
        set(v) = sp.edit { putInt("interval", v) }

    /** The app's own light or dark look: "phone" follows the phone, or "light" / "dark". */
    var appTheme: String
        get() = sp.getString("appTheme", "phone") ?: "phone"
        set(v) = sp.edit { putString("appTheme", v) }

    var widgetTheme: WidgetTheme
        get() = WidgetTheme.fromName(sp.getString("widgetTheme", null))
        set(v) = sp.edit { putString("widgetTheme", v.name) }

    var plantId: Long
        get() = sp.getLong("plantId", 0L)
        set(v) = sp.edit { putLong("plantId", v) }

    var plantName: String
        get() = sp.getString("plantName", "").orEmpty()
        set(v) = sp.edit { putString("plantName", v) }

    var token: Token?
        get() {
            val t = sp.getString("token", null) ?: return null
            val exp = sp.getLong("tokenExp", 0L)
            return if (System.currentTimeMillis() < exp) Token(t, exp) else null
        }
        set(v) = sp.edit {
            if (v == null) { remove("token"); remove("tokenExp") }
            else { putString("token", v.accessToken); putLong("tokenExp", v.expiresAtMillis) }
        }

    var snapshot: Snapshot?
        get() = Snapshot.fromJson(sp.getString("snapshot", null))
        set(v) = sp.edit { if (v == null) remove("snapshot") else putString("snapshot", v.toJson()) }

    var lastError: String?
        get() = sp.getString("lastError", null)
        set(v) = sp.edit { if (v == null) remove("lastError") else putString("lastError", v) }

    var refreshing: Boolean
        get() = sp.getBoolean("refreshing", false)
        set(v) = sp.edit { putBoolean("refreshing", v) }

    // ---- Deye Cloud developer app (each person creates their own) ----
    var deyeAppId: String
        get() = sp.getString("deyeAppId", "").orEmpty()
        set(v) = sp.edit { putString("deyeAppId", v) }
    var deyeAppSecret: String
        get() = sp.getString("deyeSecret_enc", null)?.let { SecureStore.decrypt(it) }.orEmpty()
        set(v) = sp.edit { if (v.isBlank()) remove("deyeSecret_enc") else putString("deyeSecret_enc", SecureStore.encrypt(v)) }
    var deyeRegion: DeyeRegion
        get() = DeyeRegion.fromName(sp.getString("deyeRegion", null))
        set(v) = sp.edit { putString("deyeRegion", v.name) }

    /** The cloud this account signs in to. */
    fun cloud(): SolarCloud = when (server) {
        Server.DEYE -> DeyeApi(deyeRegion, deyeAppId, deyeAppSecret)
        Server.VICTRON -> VictronApi(password.orEmpty())   // the VRM access token, kept encrypted
        Server.GROWATT -> GrowattApi(inverterSn)
        else -> SunsynkApi(server)
    }

    /** Today's totals shown under the Live diagram, cached as JSON. */
    var todayStats: String?
        get() = sp.getString("todayStats", null)
        set(v) = sp.edit { if (v == null) remove("todayStats") else putString("todayStats", v) }

    // ---- Last grid outage (tracked whether or not alerts are on) ----
    var lastOutageStart: Long
        get() = sp.getLong("outStart", 0L)
        set(v) = sp.edit { putLong("outStart", v) }
    var lastOutageEnd: Long
        get() = sp.getLong("outEnd", 0L)
        set(v) = sp.edit { putLong("outEnd", v) }

    // ---- Battery size (kWh): typed in by the user, or read from Sunsynk ----
    var batteryKwhManual: Float
        get() = sp.getFloat("battManual", 0f)
        set(v) = sp.edit { putFloat("battManual", v) }
    var batteryKwhAuto: Float
        get() = sp.getFloat("battAuto", 0f)
        set(v) = sp.edit { putFloat("battAuto", v) }
    var batteryAutoAt: Long
        get() = sp.getLong("battAutoAt", 0L)
        set(v) = sp.edit { putLong("battAutoAt", v) }
    /** The level the inverter stops discharging at (%); "time left" counts down to it. */
    var batteryReserve: Int
        get() = sp.getInt("battReserve", 0)
        set(v) = sp.edit { putInt("battReserve", v) }
    val batteryKwh: Float get() = if (batteryKwhManual > 0f) batteryKwhManual else batteryKwhAuto

    // ---- Solar forecast ----
    var fcEnabled: Boolean
        get() = sp.getBoolean("fcEnabled", false)
        set(v) = sp.edit { putBoolean("fcEnabled", v) }
    var fcSource: FcSource
        get() = runCatching { FcSource.valueOf(sp.getString("fcSource", null) ?: "") }.getOrDefault(FcSource.FORECAST_SOLAR)
        set(v) = sp.edit { putString("fcSource", v.name) }
    /** Rounded to about 1 km before saving; NaN when not set. */
    /** Home's background: the live sky (default) or a plain page. */
    var homeSky: Boolean
        get() = sp.getBoolean("homeSky", true)
        set(v) = sp.edit { putBoolean("homeSky", v) }
    /** The last weather fetched for the sky (cloud and weather codes by hour). */
    var skyWeather: String?
        get() = sp.getString("skyWeather", null)
        set(v) = sp.edit { if (v == null) remove("skyWeather") else putString("skyWeather", v) }
    var fcLat: Double
        get() = sp.getString("fcLat", null)?.toDoubleOrNull() ?: Double.NaN
        set(v) = sp.edit { if (v.isNaN()) remove("fcLat") else putString("fcLat", "%.2f".format(java.util.Locale.US, v)) }
    var fcLon: Double
        get() = sp.getString("fcLon", null)?.toDoubleOrNull() ?: Double.NaN
        set(v) = sp.edit { if (v.isNaN()) remove("fcLon") else putString("fcLon", "%.2f".format(java.util.Locale.US, v)) }
    var fcPlace: String
        get() = sp.getString("fcPlace", "").orEmpty()
        set(v) = sp.edit { putString("fcPlace", v) }
    var fcKwp: Float
        get() = sp.getFloat("fcKwp", 0f)
        set(v) = sp.edit { putFloat("fcKwp", v) }
    var fcFacing: Facing
        get() = runCatching { Facing.valueOf(sp.getString("fcFacing", null) ?: "") }.getOrDefault(Facing.N)
        set(v) = sp.edit { putString("fcFacing", v.name) }
    var fcTilt: Int
        get() = sp.getInt("fcTilt", 25)
        set(v) = sp.edit { putInt("fcTilt", v) }
    var solcastKey: String
        get() = sp.getString("solcastKey_enc", null)?.let { SecureStore.decrypt(it) }.orEmpty()
        set(v) = sp.edit { if (v.isBlank()) remove("solcastKey_enc") else putString("solcastKey_enc", SecureStore.encrypt(v)) }
    var solcastSite: String
        get() = sp.getString("solcastSite", "").orEmpty()
        set(v) = sp.edit { putString("solcastSite", v) }
    var fcCache: String?
        get() = sp.getString("fcCache", null)
        set(v) = sp.edit { putString("fcCache", v) }
    /** The settings the cached forecast was made for. */
    var fcConfig: String
        get() = sp.getString("fcConfig", "").orEmpty()
        set(v) = sp.edit { putString("fcConfig", v) }
    var fcError: String?
        get() = sp.getString("fcError", null)
        set(v) = sp.edit { putString("fcError", v) }
    var fcHintDismissed: Boolean
        get() = sp.getBoolean("fcHintDismissed", false)
        set(v) = sp.edit { putBoolean("fcHintDismissed", v) }

    /** Home: the order of the cards, which are hidden, and the one-row Live diagram. */
    var homeOrder: List<String>
        get() = sp.getString("homeOrder", "").orEmpty().split(",").filter { it.isNotBlank() }
        set(v) = sp.edit { putString("homeOrder", v.joinToString(",")) }
    var homeHidden: Set<String>
        get() = sp.getString("homeHidden", "").orEmpty().split(",").filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit { putString("homeHidden", v.joinToString(",")) }
    var liveCompact: Boolean
        get() = sp.getBoolean("liveCompact", false)
        set(v) = sp.edit { putBoolean("liveCompact", v) }
    /** True once "Battery stops at" has been set (even to 0%). */
    val reserveSet: Boolean get() = sp.contains("battReserve")
    /** The first-run checklist on Home. */
    var checklistHidden: Boolean
        get() = sp.getBoolean("checklistHidden", false)
        set(v) = sp.edit { putBoolean("checklistHidden", v) }

    /** History: draw yesterday's solar for comparison. */
    /** Widgets tint their background by what the battery is doing: green charging, amber on battery, red grid off. */
    var widgetTintStatus: Boolean
        get() = sp.getBoolean("widgetTintStatus", false)
        set(v) = sp.edit { putBoolean("widgetTintStatus", v) }
    var compareYesterday: Boolean
        get() = sp.getBoolean("compareYesterday", false)
        set(v) = sp.edit { putBoolean("compareYesterday", v) }
    /** A countdown notification while the grid is off. */
    var outageCountdown: Boolean
        get() = sp.getBoolean("outageCountdown", true)
        set(v) = sp.edit { putBoolean("outageCountdown", v) }

    /** Smoothed home use and the highest recent charge rate, for the forecast-based estimate. */
    var avgHomeKw: Float
        get() = sp.getFloat("avgHomeKw", 0f)
        set(v) = sp.edit { putFloat("avgHomeKw", v) }
    var maxChargeKw: Float
        get() = sp.getFloat("maxChargeKw", 0f)
        set(v) = sp.edit { putFloat("maxChargeKw", v) }

    /** When the inverter itself last reported (0 = unknown). */
    var lastReadingAt: Long
        get() = sp.getLong("lastReadingAt", 0L)
        set(v) = sp.edit { putLong("lastReadingAt", v) }

    /** History chart lines the user has switched off, e.g. "BATTERY,GRID". */
    var hiddenSeries: Set<String>
        get() = sp.getString("hiddenSeries", "").orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit { putString("hiddenSeries", v.joinToString(",")) }

    var inverterSn: String
        get() = sp.getString("inverterSn", "").orEmpty()
        set(v) = sp.edit { putString("inverterSn", v) }

    /** Grid status from the last check: true on, false off, null unknown. */
    var gridUp: Boolean?
        get() = if (sp.contains("gridUp")) sp.getBoolean("gridUp", true) else null
        set(v) = sp.edit { if (v == null) remove("gridUp") else putBoolean("gridUp", v) }

    // ---- Alerts: switches ----
    var alertLow: Boolean
        get() = sp.getBoolean("alertLow", false)
        set(v) = sp.edit { putBoolean("alertLow", v) }
    var alertLowLevel: Int
        get() = sp.getInt("alertLowLevel", 20)
        set(v) = sp.edit { putInt("alertLowLevel", v) }
    var alertGridOff: Boolean
        get() = sp.getBoolean("alertGridOff", false)
        set(v) = sp.edit { putBoolean("alertGridOff", v) }
    var alertGridBack: Boolean
        get() = sp.getBoolean("alertGridBack", false)
        set(v) = sp.edit { putBoolean("alertGridBack", v) }
    var alertOffline: Boolean
        get() = sp.getBoolean("alertOffline", false)
        set(v) = sp.edit { putBoolean("alertOffline", v) }
    var alertSummary: Boolean
        get() = sp.getBoolean("alertSummary", false)
        set(v) = sp.edit { putBoolean("alertSummary", v) }

    // ---- Alerts: what has already been sent ----
    var lowSent: Boolean
        get() = sp.getBoolean("lowSent", false)
        set(v) = sp.edit { putBoolean("lowSent", v) }
    var gridOffSince: Long
        get() = sp.getLong("gridOffSince", 0L)
        set(v) = sp.edit { putLong("gridOffSince", v) }
    var offlineSent: Boolean
        get() = sp.getBoolean("offlineSent", false)
        set(v) = sp.edit { putBoolean("offlineSent", v) }
    var solarSeenDate: String
        get() = sp.getString("solarSeenDate", "").orEmpty()
        set(v) = sp.edit { putString("solarSeenDate", v) }
    var summaryDate: String
        get() = sp.getString("summaryDate", "").orEmpty()
        set(v) = sp.edit { putString("summaryDate", v) }

    val anyAlert: Boolean get() = alertLow || alertGridOff || alertGridBack || alertOffline || alertSummary

    /** Forget everything tied to the current system (used when switching systems). */
    fun clearSystem() = sp.edit {
        for (k in listOf("snapshot", "inverterSn", "gridUp", "battAuto", "battAutoAt", "lowSent", "gridOffSince",
            "offlineSent", "solarSeenDate", "summaryDate", "lastError", "outStart", "outEnd", "todayStats", "lastReadingAt")) remove(k)
    }

    val isSignedIn: Boolean get() = username.isNotBlank() && sp.contains("password_enc")

    fun clear() = sp.edit { this.clear() }
}
