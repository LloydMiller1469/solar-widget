package com.solarwidget.sunsynk

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.time.LocalDate

/**
 * Sends the latest readings to a paired Wear OS watch (the Solar Widget watch app).
 * Everything the watch shows is worked out here, so the watch needs no account of its own.
 * Phones without Google Play services, or without a watch, simply skip this.
 */
object WearSync {
    const val STATE_PATH = "/solar/state"
    const val REFRESH_PATH = "/solar/refresh"

    fun push(context: Context) {
        try {
            val p = Prefs(context)
            val s = p.snapshot ?: return
            val req = PutDataMapRequest.create(STATE_PATH)
            val m = req.dataMap
            m.putString("plant", s.plantName)
            m.putDouble("soc", s.soc)
            m.putDouble("pv", s.pvW); m.putDouble("load", s.loadW)
            m.putDouble("grid", s.gridW); m.putDouble("batt", s.battW)
            m.putBoolean("charging", s.charging); m.putBoolean("discharging", s.discharging)
            m.putBoolean("importing", s.importing); m.putBoolean("exporting", s.exporting)
            m.putInt("gridUp", when (p.gridUp) { true -> 1; false -> 0; null -> -1 })
            m.putLong("gridOffSince", p.gridOffSince)
            m.putLong("fetchedAt", s.fetchedAt)
            m.putLong("readAt", p.lastReadingAt.takeIf { it in 1..s.fetchedAt } ?: s.fetchedAt)
            m.putInt("lowLevel", p.alertLowLevel)
            m.putBoolean("refreshing", p.refreshing)
            val plan = ChargeForecast.plan(p, s)
            m.putString("est", Insights.shortEstimate(s, p.batteryKwh, plan, p.batteryReserve).orEmpty())
            m.putString("estLong", Insights.estimate(s, p.batteryKwh, plan, p.batteryReserve).orEmpty())

            // Solar forecast: day names and expected kWh
            val f = Forecasts.cached(p)
            m.putBoolean("fcOn", p.fcEnabled)
            if (f != null) {
                val today = LocalDate.now()
                val days = f.days().filter { f.has(it) }
                m.putStringArray("fcDays", days.map {
                    when (it) {
                        today -> "Today"; today.plusDays(1) -> "Tomorrow"
                        else -> it.format(java.time.format.DateTimeFormatter.ofPattern("EEE"))
                    }
                }.toTypedArray())
                m.putFloatArray("fcKwh", days.map { d ->
                    if (d == today) {
                        val soFar = p.todayStats?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
                            ?.takeIf { it.optString("date") == today.toString() && it.has("solar") }?.optDouble("solar")?.toFloat()
                        soFar?.let { it + f.remainingToday() } ?: f.kwh(d)
                    } else f.kwh(d)
                }.toFloatArray())
                m.putLong("fcAt", f.fetchedAt)
            }
            req.setUrgent()
            Wearable.getDataClient(context).putDataItem(req.asPutDataRequest())
                .addOnFailureListener { Log.d("WearSync", "No watch connection: ${it.message}") }
        } catch (e: Throwable) {
            // No Play services, or something else unavailable: the phone app works without a watch.
            Log.d("WearSync", "Skipped: ${e.message}")
        }
    }
}

/** Listens for the watch asking for fresh readings (when its tile or screen opens, or Refresh is tapped). */
class WatchListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == WearSync.REFRESH_PATH) {
            WearSync.push(this)              // what we have now, straight away
            if (Prefs(this).isSignedIn) Scheduler.refreshNow(this)   // then a fresh reading
        }
    }
}
