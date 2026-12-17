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

        // Keep the solar forecast fresh (it only fetches when the cached one is old).
        runCatching { kotlinx.coroutines.runBlocking { Forecasts.refresh(ctx) } }

        Alerts.check(ctx, snap, extras.gridUp, extras.lastUpdate) {
            val day = api.history(token, plant.id, Period.DAY, LocalDate.now().toString())
            fun total(r: Role) = day.firstOrNull { it.role == r }?.let { val (x, y) = Energy.dayPoints(it); Energy.kwh(x, y) }
            val solar = total(Role.SOLAR) ?: return@check null
            Triple(solar, total(Role.HOME) ?: 0f, total(Role.GRID) ?: total(Role.IMPORT) ?: 0f)
        }
        snap
    }

    suspend fun history(date: HistoryDate): List<HistSeries> = withSession { api, token ->
        api.history(token, plant(api, token).id, date.period, date.apiDate())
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
