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
        val sn = runCatching { serial(api, token, plant) }.getOrNull()
        if (sn != null && prefs.batteryKwhManual <= 0f &&
            System.currentTimeMillis() - prefs.batteryAutoAt > 7 * 24 * 3_600_000L) {
            runCatching { api.batteryKwh(token, sn) }.getOrNull()?.let { prefs.batteryKwhAuto = it }
            prefs.batteryAutoAt = System.currentTimeMillis()
        }
        val gridUp = if (sn != null) runCatching { api.gridUp(token, sn) }.getOrNull() else null
        if (gridUp != null && !(prefs.alertGridOff || prefs.alertGridBack)) prefs.gridUp = gridUp
        val lastUpdate = if (sn != null && prefs.alertOffline) runCatching { api.lastUpdate(token, sn) }.getOrNull() else null

        Alerts.check(ctx, snap, gridUp, lastUpdate) {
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

    /** Switches the app and widgets to another system on the account. */
    fun select(plant: Plant) {
        if (plant.id == prefs.plantId) return
        prefs.clearSystem()
        prefs.plantId = plant.id
        prefs.plantName = plant.name
    }

    /** Runs [block] with a token, signing in again once if Sunsynk says the token has expired. */
    private suspend fun <T> withSession(block: (SunsynkApi, String) -> T): T = withContext(Dispatchers.IO) {
        val user = prefs.username
        val pass = prefs.password ?: throw AuthException("Open the app and sign in")
        val api = SunsynkApi(prefs.server)
        fun freshToken(): String = api.login(user, pass).also { prefs.token = it }.accessToken
        val token = prefs.token?.accessToken ?: freshToken()
        try {
            block(api, token)
        } catch (e: AuthException) {
            prefs.token = null
            block(api, freshToken())
        }
    }

    private fun plant(api: SunsynkApi, token: String): Plant {
        if (prefs.plantId != 0L) return Plant(prefs.plantId, prefs.plantName)
        val first = api.plants(token).firstOrNull()
            ?: throw java.io.IOException("No systems found on this Sunsynk account")
        prefs.plantId = first.id
        prefs.plantName = first.name
        return first
    }

    private fun serial(api: SunsynkApi, token: String, plant: Plant): String? {
        prefs.inverterSn.takeIf { it.isNotBlank() }?.let { return it }
        return api.inverterSn(token, plant.id)?.also { prefs.inverterSn = it }
    }
}
