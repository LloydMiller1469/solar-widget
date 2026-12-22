package com.solarwidget.sunsynk

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalTime

/**
 * A timer for one Google Home device: on at a time, off at another, on chosen days.
 * Each one is saved as a Google Home automation, so Google Home switches it on time even when the phone is off.
 * "Skip during outages" is the one part Solar Glance does itself: it pauses the automation while the grid is off.
 */
data class HomeTimer(
    val id: String,
    val deviceId: String,
    val onMin: Int,                  // minute of the day
    val offMin: Int,
    val days: Int = 0b0011111,       // bit 0 = Monday … bit 6 = Sunday
    val skipOutage: Boolean = true,
    val enabled: Boolean = true,
    val automationId: String = "",
    val pausedForOutage: Boolean = false
) {
    /** How long it stays on; past midnight is fine (05:00–06:00 is 60, 22:00–01:00 is 180). */
    val minutes get() = ((offMin - onMin) + 1440) % 1440
    val dayList get() = DayOfWeek.values().filter { days and (1 shl (it.value - 1)) != 0 }
    fun toJson() = JSONObject().put("id", id).put("deviceId", deviceId).put("onMin", onMin).put("offMin", offMin).put("days", days)
        .put("skipOutage", skipOutage).put("enabled", enabled).put("automationId", automationId).put("pausedForOutage", pausedForOutage)
    companion object {
        fun from(o: JSONObject) = HomeTimer(o.getString("id"), o.getString("deviceId"), o.optInt("onMin"), o.optInt("offMin"),
            o.optInt("days", 0b0011111), o.optBoolean("skipOutage", true), o.optBoolean("enabled", true),
            o.optString("automationId"), o.optBoolean("pausedForOutage"))
        fun hm(min: Int) = "%02d:%02d".format((min / 60) % 24, min % 60)
    }

    /** "05:00 – 06:00" */
    val times get() = "${hm(onMin)} – ${hm(offMin)}"

    /** "Mon to Fri", "Every day", "Sat, Sun", "Mon, Wed, Fri" */
    val daysText: String get() {
        val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val on = (0..6).filter { days and (1 shl it) != 0 }
        return when {
            on.size == 7 -> "Every day"
            on.isEmpty() -> "No days"
            on == (0..4).toList() -> "Mon to Fri"
            on == listOf(5, 6) -> "Sat, Sun"
            on.size >= 3 && on.zipWithNext().all { (a, b) -> b == a + 1 } -> "${names[on.first()]} to ${names[on.last()]}"
            else -> on.joinToString(", ") { names[it] }
        }
    }

    /** True if, right now, the timer would have the device on. */
    fun activeNow(now: LocalTime = LocalTime.now(), today: DayOfWeek = java.time.LocalDate.now().dayOfWeek): Boolean {
        val m = now.hour * 60 + now.minute
        val startDay = if (m >= onMin) today else today.minus(1)
        if (days and (1 shl (startDay.value - 1)) == 0) return false
        val since = ((m - onMin) + 1440) % 1440
        return since < minutes
    }
}

object HomeTimers {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("google_home", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<HomeTimer> = runCatching {
        val a = JSONArray(sp(ctx).getString("timers", "[]")); (0 until a.length()).map { HomeTimer.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())
    fun save(ctx: Context, list: List<HomeTimer>) =
        sp(ctx).edit().putString("timers", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    fun forDevice(ctx: Context, deviceId: String) = all(ctx).filter { it.deviceId == deviceId }.sortedBy { it.onMin }
    private fun put(ctx: Context, t: HomeTimer) = save(ctx, all(ctx).filter { it.id != t.id } + t)

    private fun name(ctx: Context, t: HomeTimer): String {
        val device = HomeRules.rules(ctx).firstOrNull { it.id == t.deviceId }?.name ?: "Device"
        return "$device ${t.times} (Solar Glance)"
    }

    /** Saves a new or changed timer, and its automation in Google Home. Throws with a readable message if Google Home refuses. */
    suspend fun saveTimer(ctx: Context, t: HomeTimer): HomeTimer {
        // Google Home automations can't be edited node by node, so a changed timer replaces the old automation.
        val old = all(ctx).firstOrNull { it.id == t.id }
        if (old != null && old.automationId.isNotBlank()) runCatching { GoogleHome.deleteAutomation(ctx, old.automationId) }
        val active = t.enabled && !t.pausedForOutage
        val aid = GoogleHome.createTimer(ctx, t.deviceId, t.onMin, t.minutes, t.dayList, name(ctx, t), active)
        val saved = t.copy(automationId = aid)
        put(ctx, saved)
        return saved
    }

    /** Switches a timer on or off (its automation stays, paused). */
    suspend fun setEnabled(ctx: Context, t: HomeTimer, on: Boolean): HomeTimer {
        val n = t.copy(enabled = on)
        if (t.automationId.isNotBlank()) GoogleHome.setAutomationActive(ctx, t.automationId, on && !t.pausedForOutage)
        put(ctx, n)
        return n
    }

    suspend fun delete(ctx: Context, t: HomeTimer) {
        if (t.automationId.isNotBlank()) GoogleHome.deleteAutomation(ctx, t.automationId)
        save(ctx, all(ctx).filter { it.id != t.id })
    }

    /** Removes every timer from Google Home (the user stopped using Google Home in the app). Best effort. */
    suspend fun deleteAll(ctx: Context) {
        for (t in all(ctx)) if (t.automationId.isNotBlank()) runCatching { GoogleHome.deleteAutomation(ctx, t.automationId) }
        save(ctx, emptyList())
    }

    /**
     * At each reading: while the grid is off, timers set to skip outages are paused in Google Home (and a device one of
     * them switched on is switched off); when the grid is back they carry on.
     */
    suspend fun checkOutage(ctx: Context, gridUp: Boolean?, devices: Map<String, HomeDevice>) {
        if (gridUp == null) return
        val list = all(ctx)
        if (list.none { it.skipOutage }) return
        val out = ArrayList<HomeTimer>()
        for (t in list) {
            var n = t
            if (t.skipOutage && t.enabled && t.automationId.isNotBlank()) {
                if (!gridUp && !t.pausedForOutage) {
                    runCatching {
                        GoogleHome.setAutomationActive(ctx, t.automationId, false)
                        n = t.copy(pausedForOutage = true)
                        if (t.activeNow() && devices[t.deviceId]?.isOn == true) GoogleHome.set(ctx, t.deviceId, false)
                    }
                } else if (gridUp && t.pausedForOutage) {
                    runCatching { GoogleHome.setAutomationActive(ctx, t.automationId, true); n = t.copy(pausedForOutage = false) }
                }
            }
            out += n
        }
        if (out != list) save(ctx, out)
    }
}
