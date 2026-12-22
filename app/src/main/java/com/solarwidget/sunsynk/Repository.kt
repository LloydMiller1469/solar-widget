package com.solarwidget.sunsynk

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Signs in when needed, picks the system, fetches readings, caches them and checks alerts. */
class Repository(context: Context) {
    private val ctx = context.applicationContext
    private val prefs = Prefs(context)

    suspend fun refresh(): Snapshot = withSession { api, token ->
        val plant = plant(api, token)
        val snap = api.snapshot(token, plant)
        prefs.snapshot = snap
        prefs.lastError = null

        // Extra details are best-effort: a failure here never hides the main reading.
        val wantBattery = prefs.batteryKwhManual <= 0f &&
            System.currentTimeMillis() - prefs.batteryAutoAt > 7 * 24 * 3_600_000L
        val extras = runCatching { api.extras(token, plant, true, true, wantBattery) }.getOrDefault(Extras())
        prefs.lastReadingAt = extras.lastUpdate ?: 0L
        ChargeForecast.learn(prefs, snap)
        if (wantBattery) {
            extras.batteryKwh?.let { prefs.batteryKwhAuto = it }
            prefs.batteryAutoAt = System.currentTimeMillis()
        }

        // Widgets set to show another system on the account get its readings too (best effort).
        for ((id, name) in WidgetConfigs.otherPlants(ctx, plant.id)) {
            runCatching {
                var p = Plant(id, name)
                api.deviceId(token, p)?.let { p = p.copy(sn = it) }
                WidgetConfigs.saveSnapshot(ctx, id, api.snapshot(token, p))
            }
        }

        // Keep the solar forecast fresh (it only fetches when the cached one is old).
        runCatching { kotlinx.coroutines.runBlocking { Forecasts.refresh(ctx) } }

        Alerts.check(ctx, snap, extras.gridUp, extras.lastUpdate) {
            val day = api.history(token, plant.id, Period.DAY, LocalDate.now().toString())
            fun total(r: Role) = day.firstOrNull { it.role == r }?.let { val (x, y) = Energy.dayPoints(it); Energy.kwh(x, y) }
            val solar = total(Role.SOLAR) ?: return@check null
            Triple(solar, total(Role.HOME) ?: 0f, total(Role.GRID) ?: total(Role.IMPORT) ?: 0f)
        }
        // Google Home devices: switch them if their rules say so (best effort, never blocks the reading).
        if (!example && GoogleHome.supported()) runCatching { kotlinx.coroutines.runBlocking { HomeRules.run(ctx, snap, extras.gridUp) } }
        snap
    }

    suspend fun history(date: HistoryDate): List<HistSeries> {
        if (example && date.period == Period.DAY) return exampleDay(date.day)
        return withSession { api, token -> api.history(token, plant(api, token).id, date.period, date.apiDate()) }
    }

    companion object {
        /** Release check only (emulator, no account): History draws made-up days instead of asking the server. */
        @Volatile var example = false

        /** Example solar in kW at hour h: a clear-sky curve peaking about 4.3 kW. */
        fun exampleSolar(h: Float): Float = if (h in 6f..19f) 4.3f * kotlin.math.sin((h - 6f) / 13f * Math.PI.toFloat()) else 0f

        /** Example home use in kW: a low base, breakfast, a kettle now and then, and dinner. */
        fun exampleHome(h: Float): Float {
            fun bump(at: Float, width: Float, kw: Float) = kw * kotlin.math.exp(-((h - at) / width).let { it * it })
            return 0.36f + bump(7.1f, 0.5f, 0.9f) + bump(10.4f, 0.08f, 1.6f) + bump(13.1f, 0.25f, 0.7f) +
                bump(16.2f, 0.08f, 1.5f) + bump(18.6f, 0.9f, 1.1f) + bump(21f, 0.6f, 0.3f)
        }

        /** Example battery level (%) at hour h, matching 72% at 11:30 and full about 13:50. */
        fun exampleSoc(h: Float): Float = when {
            h < 6.5f -> 45f - 1.6f * h
            h < 9f -> 34.6f + 4.2f * (h - 6.5f)
            h < 11.5f -> 45.1f + 10.8f * (h - 9f)
            h < 13.83f -> (72f + 12f * (h - 11.5f)).coerceAtMost(100f)
            h < 17f -> 100f
            else -> 100f - 3.6f * (h - 17f)
        }

        private fun exampleDay(day: java.time.LocalDate): List<HistSeries> {
            val today = day == java.time.LocalDate.now()
            val nowMin = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
            val n = if (today) (nowMin / 5).coerceIn(12, 288) else 288
            val keys = List(n) { "%s %02d:%02d:00".format(day, it * 5 / 60, it * 5 % 60) }
            val cloud = if (day.dayOfMonth % 2 == 0) 0.84f else 1f
            fun f(g: (Float) -> Float) = FloatArray(n) { g(it * 5 / 60f) }
            val solar = f { h -> exampleSolar(h) * 1000f * cloud }
            val home = f { h -> exampleHome(h) * 1000f }
            // Battery level: drifting down overnight, charging with the sun, full early afternoon, then evening use.
            val soc = f { h -> exampleSoc(h) }
            // Battery power from how fast the level changes (25.6 kWh: 1 %/h is 256 W). + discharging, − charging.
            val battery = FloatArray(n) { i -> if (i == 0) 0f else -(soc[i] - soc[i - 1]) * 12f * 256f }
            // Whatever's left comes from (+) or goes to (−) the grid.
            val grid = FloatArray(n) { i -> (home[i] - solar[i] - battery[i]).let { if (kotlin.math.abs(it) < 60f) 0f else it } }
            return listOf(
                HistSeries("PV", "W", Role.SOLAR, keys, solar),
                HistSeries("Load", "W", Role.HOME, keys, home),
                HistSeries("Grid", "W", Role.GRID, keys, grid),
                HistSeries("Battery", "W", Role.BATTERY, keys, battery),
                HistSeries("SOC", "%", Role.SOC, keys, soc))
        }
    }

    suspend fun plants(): List<Plant> = withSession { api, token -> api.plants(token) }

    /** Extra readings for one part of the system (the tap-for-details panels). */
    suspend fun details(part: Part): Details = withSession { api, token -> api.details(token, plant(api, token), part) }

    /** Switches the app and widgets to another system on the account. */
    fun select(plant: Plant) {
        if (plant.id == prefs.plantId) return
        prefs.clearSystem()
        prefs.plantId = plant.id
        prefs.plantName = plant.name
    }

    /** Runs [block] with a token, signing in again once if Sunsynk says the token has expired. */
    private suspend fun <T> withSession(block: (SolarCloud, String) -> T): T = withContext(Dispatchers.IO) {
        val user = prefs.username
        val pass = prefs.password ?: throw AuthException("Open the app and sign in")
        val api = prefs.cloud()
        fun freshToken(): String = api.login(user, pass).also { prefs.token = it }.accessToken
        val token = prefs.token?.accessToken ?: freshToken()
        try {
            block(api, token)
        } catch (e: AuthException) {
            prefs.token = null
            block(api, freshToken())
        }
    }

    /** The chosen system, with its device id filled in when the cloud needs one. */
    private fun plant(api: SolarCloud, token: String): Plant {
        val p = if (prefs.plantId != 0L) Plant(prefs.plantId, prefs.plantName) else {
            val first = api.plants(token).firstOrNull()
                ?: throw java.io.IOException("No systems found on this account")
            prefs.plantId = first.id
            prefs.plantName = first.name
            first
        }
        val sn = prefs.inverterSn.ifBlank {
            runCatching { api.deviceId(token, p) }.getOrNull()?.also { prefs.inverterSn = it }.orEmpty()
        }
        return p.copy(sn = sn)
    }
}
