package com.solarwidget.sunsynk

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.roundToInt

/** A device in the user's Google Home that turns on and off. */
data class HomeDevice(val id: String, val name: String, val room: String, val isOn: Boolean?, val kind: String = "switch",
                      val reportedW: Double? = null)   // the device's own power reading, if it reports one to Google Home

/** What the user set for one Google Home device. */
data class DeviceRule(
    val id: String,
    val name: String,
    val room: String = "",
    val enabled: Boolean = true,
    val onBattery: Int = 90,        // turn on when the battery is at least this full…
    val onSpareW: Int = 3000,       // …and solar beats what the house is using by this much (the device's power)
    val fromHour: Int = 9,          // only between these hours
    val toHour: Int = 16,
    val offBattery: Int = 70,       // turn off if the battery drops below this
    val offOnOutage: Boolean = true,
    val maxMinutes: Int = 180,      // a day; 0 = no limit
    val kind: String = "switch",    // geyser, plug, light or switch: for its icon and labels
    val backup: Boolean = false,    // make sure it runs a while each day, from the grid if solar fell short…
    val backupMinutes: Int = 120,   // …this long…
    val backupHour: Int = 17        // …by this time
) {
    /** The device's power: it turns on when there's at least this much spare solar. */
    val powerW get() = onSpareW
    val isGeyser get() = kind == "geyser"
    fun toJson() = JSONObject().put("id", id).put("name", name).put("room", room).put("enabled", enabled)
        .put("onBattery", onBattery).put("onSpareW", onSpareW).put("fromHour", fromHour).put("toHour", toHour)
        .put("offBattery", offBattery).put("offOnOutage", offOnOutage).put("maxMinutes", maxMinutes)
        .put("kind", kind).put("backup", backup).put("backupMinutes", backupMinutes).put("backupHour", backupHour)
    companion object {
        fun from(o: JSONObject) = DeviceRule(o.getString("id"), o.optString("name"), o.optString("room"), o.optBoolean("enabled", true),
            o.optInt("onBattery", 90), o.optInt("onSpareW", 3000), o.optInt("fromHour", 9), o.optInt("toHour", 16),
            o.optInt("offBattery", 70), o.optBoolean("offOnOutage", true), o.optInt("maxMinutes", 180),
            o.optString("kind", "switch"), o.optBoolean("backup", false), o.optInt("backupMinutes", 120), o.optInt("backupHour", 17))
    }
}

/** What the rules last did with a device, and why. */
data class DeviceState(
    val isOn: Boolean? = null,
    val lastCommand: Boolean? = null,   // what Solar Glance last asked for
    val lastSwitchAt: Long = 0,
    val pausedUntil: Long = 0,          // the user switched it themselves
    val minutesToday: Int = 0,
    val day: String = "",
    val seenAt: Long = 0,
    val reason: String = "",
    val onSince: Long = 0,              // when it was last seen turning on (0 while off)
    val periods: String = ""            // today's finished runs, "11:20–13:05, 14:00–14:30"
) {
    fun toJson() = JSONObject().put("isOn", isOn ?: JSONObject.NULL).put("lastCommand", lastCommand ?: JSONObject.NULL)
        .put("lastSwitchAt", lastSwitchAt).put("pausedUntil", pausedUntil).put("minutesToday", minutesToday)
        .put("day", day).put("seenAt", seenAt).put("reason", reason).put("onSince", onSince).put("periods", periods)
    companion object {
        private fun JSONObject.bool(k: String) = if (isNull(k) || !has(k)) null else getBoolean(k)
        fun from(o: JSONObject) = DeviceState(o.bool("isOn"), o.bool("lastCommand"), o.optLong("lastSwitchAt"), o.optLong("pausedUntil"),
            o.optInt("minutesToday"), o.optString("day"), o.optLong("seenAt"), o.optString("reason"), o.optLong("onSince"), o.optString("periods"))
    }
}

/** What the rules decided for a device: switch it (on/off), or leave it (null), and why. */
data class Decision(val switchTo: Boolean?, val reason: String)

object HomeRules {
    const val MIN_GAP = 15 * 60_000L          // never switch a device again within 15 minutes
    const val PAUSE_AFTER_MANUAL = 2 * 3_600_000L

    // ---------- Storage ----------
    private fun sp(ctx: Context) = ctx.getSharedPreferences("google_home", Context.MODE_PRIVATE)

    fun rules(ctx: Context): List<DeviceRule> = runCatching {
        val a = JSONArray(sp(ctx).getString("rules", "[]")); (0 until a.length()).map { DeviceRule.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())
    fun saveRules(ctx: Context, list: List<DeviceRule>) =
        sp(ctx).edit().putString("rules", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    fun update(ctx: Context, rule: DeviceRule) = saveRules(ctx, rules(ctx).map { if (it.id == rule.id) rule else it })

    fun states(ctx: Context): MutableMap<String, DeviceState> = runCatching {
        val o = JSONObject(sp(ctx).getString("states", "{}"))
        o.keys().asSequence().associateWith { DeviceState.from(o.getJSONObject(it)) }.toMutableMap()
    }.getOrDefault(mutableMapOf())
    fun saveStates(ctx: Context, m: Map<String, DeviceState>) =
        sp(ctx).edit().putString("states", JSONObject().apply { m.forEach { (k, v) -> put(k, v.toJson()) } }.toString()).apply()

    var Context.homeConnected: Boolean
        get() = sp(this).getBoolean("connected", false)
        set(v) { sp(this).edit().putBoolean("connected", v).apply() }
    var Context.homeNotify: Boolean
        get() = sp(this).getBoolean("notify", true)
        set(v) { sp(this).edit().putBoolean("notify", v).apply() }
    var Context.homePaused: Boolean
        get() = sp(this).getBoolean("paused", false)
        set(v) { sp(this).edit().putBoolean("paused", v).apply() }
    var Context.homeError: String?
        get() = sp(this).getString("error", null)
        set(v) { sp(this).edit().putString("error", v).apply() }

    /** Forget everything (the user stopped using Google Home in the app). */
    fun clear(ctx: Context) = sp(ctx).edit().clear().apply()

    /** Keeps the saved devices in step with what's shared: new ones are added (rules off until the user sets them), gone ones dropped. */
    fun sync(ctx: Context, devices: List<HomeDevice>): List<DeviceRule> {
        val old = rules(ctx).associateBy { it.id }
        // Keep the user's order; new devices go at the end.
        val known = old.values.mapNotNull { r -> devices.firstOrNull { it.id == r.id } }
        val ordered = rules(ctx).mapNotNull { r -> known.firstOrNull { it.id == r.id } } + devices.filter { d -> old[d.id] == null }
        val list = ordered.map { d -> old[d.id]?.copy(name = d.name, room = d.room, kind = d.kind) ?: DeviceRule(d.id, d.name, d.room, enabled = false,
            kind = d.kind, onSpareW = defaultPower(d.kind)) }
        saveRules(ctx, list)
        val st = states(ctx)
        val now = System.currentTimeMillis()
        devices.forEach { d -> st[d.id] = observe(st[d.id] ?: DeviceState(), d.isOn, now) }
        saveStates(ctx, st.filterKeys { k -> devices.any { it.id == k } })
        return list
    }

    /** A sensible starting power for each kind of device. */
    fun defaultPower(kind: String) = when (kind) { "geyser" -> 3000; "light" -> 250; "plug" -> 1000; else -> 1000 }

    /** Notes a device's on/off state: starts or finishes a run in today's list, and starts a new list each day. */
    fun observe(st0: DeviceState, isOn: Boolean?, now: Long): DeviceState {
        val today = LocalDate.now().toString()
        var st = if (st0.day != today) st0.copy(day = today, minutesToday = 0, periods = "",
            onSince = if (st0.isOn == true) startOfToday() else 0) else st0
        if (isOn == true && st.onSince == 0L) st = st.copy(onSince = now)
        if (isOn == false && st.onSince > 0L) {
            val run = "${hm(st.onSince)}–${hm(now)}"
            st = st.copy(onSince = 0, periods = if (st.periods.isBlank()) run else "${st.periods}, $run")
        }
        return st.copy(isOn = isOn ?: st.isOn)
    }
    private fun startOfToday() = LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun hm(t: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(t))

    /** "11:20–13:05, on since 14:00 · 2 h 15 min", or null if it hasn't run today. */
    fun todayText(st: DeviceState?): String? {
        if (st == null || st.day != LocalDate.now().toString()) return null
        val parts = listOfNotNull(st.periods.ifBlank { null }, if (st.onSince > 0) "on since ${hm(st.onSince)}" else null)
        if (parts.isEmpty()) return null
        return parts.joinToString(", ") + if (st.minutesToday > 0) " · ${hours(st.minutesToday)}" else ""
    }

    // ---------- Skipping today's grid top-up (when tomorrow is sunnier) ----------
    fun backupSkippedToday(ctx: Context) = sp(ctx).getString("skipBackup", "") == LocalDate.now().toString()
    fun skipBackupToday(ctx: Context, skip: Boolean) = sp(ctx).edit().putString("skipBackup", if (skip) LocalDate.now().toString() else "").apply()

    /** Check every 5 minutes (not 15) while rules could switch something: daytime, or a device is on. */
    fun fastChecksWanted(ctx: Context): Boolean {
        if (!GoogleHome.supported() || !ctx.homeConnected || ctx.homePaused || CrashLog.homeCrashed(ctx)) return false
        val all = rules(ctx)
        val states = states(ctx)
        // A device that's on (by its rules, a timer or by hand): check often, to see when it heats and how long.
        if (all.any { states[it.id]?.isOn == true }) return true
        val rules = all.filter { it.enabled }
        if (rules.isEmpty()) return false
        val hour = LocalTime.now().hour
        return rules.any { r -> hour in (r.fromHour - 1) until maxOf(r.toHour, if (r.backup) r.backupHour + 1 else 0) }
    }

    // ---------- Deciding ----------
    fun hh(h: Int) = "%02d:00".format(h % 24)
    private fun kw(w: Double) = if (w >= 1000) "%.1f kW".format(w / 1000) else "${w.roundToInt()} W"
    fun hours(min: Int) = if (min < 60) "$min min" else if (min % 60 == 0) "${min / 60} h" else "${min / 60} h ${min % 60} min"

    /**
     * The rules for one device, given the latest reading. Pure: no clocks or storage, so it's easy to test.
     * While a device is on, its own power is part of what the house uses, so "spare solar" can't be used to keep it on;
     * instead it stays on until the battery starts covering it (or the grid does), or another limit is reached.
     */
    fun decide(r: DeviceRule, st: DeviceState, s: Snapshot, gridUp: Boolean?, now: Long, hour: Int, isOn: Boolean,
               earlierTurnedOn: Boolean, skipBackup: Boolean = false, minuteOfDay: Int = hour * 60): Decision {
        if (!r.enabled) return Decision(null, "Rules off")
        if (now < st.pausedUntil) return Decision(null, "You switched it, so the rules wait until ${java.text.SimpleDateFormat("HH:mm").format(java.util.Date(st.pausedUntil))}")
        val outage = gridUp == false
        val inWindow = if (r.fromHour <= r.toHour) hour in r.fromHour until r.toHour else hour >= r.fromHour || hour < r.toHour
        val soc = if (s.soc.isNaN()) -1.0 else s.soc
        val spare = s.pvW - s.loadW
        val doneToday = r.maxMinutes > 0 && st.minutesToday >= r.maxMinutes
        // Backup ("hot by 17:00"): if it hasn't run long enough today, start in time to finish by then, solar or not.
        val short = r.backupMinutes - st.minutesToday
        val backupNow = r.backup && !skipBackup && short > 0 && !(outage && r.offOnOutage) &&
            minuteOfDay >= r.backupHour * 60 - short && minuteOfDay < r.backupHour * 60 + 60
        val want: Boolean
        val why: String
        if (isOn) {
            when {
                outage && r.offOnOutage -> { want = false; why = "The grid is off" }
                soc in 0.0..(r.offBattery - 0.5) -> { want = false; why = "The battery dropped to ${soc.roundToInt()}%" }
                backupNow -> { want = true; why = "Making sure it runs ${hours(r.backupMinutes)} by ${hh(r.backupHour)}" }
                doneToday -> { want = false; why = "On for ${hours(st.minutesToday)} today" }
                !inWindow -> { want = false; why = "Outside ${hh(r.fromHour)} to ${hh(r.toHour)}" }
                s.discharging && kotlin.math.abs(s.battW) > 300 -> { want = false; why = "Not enough solar: the battery was covering ${kw(kotlin.math.abs(s.battW))}" }
                s.importing && kotlin.math.abs(s.gridW) > 300 -> { want = false; why = "Not enough solar: using ${kw(kotlin.math.abs(s.gridW))} from the grid" }
                else -> { want = true; why = "Running on spare solar" }
            }
        } else {
            when {
                outage && r.offOnOutage -> { want = false; why = "Waiting: the grid is off" }
                backupNow && soc !in 0.0..(r.offBattery - 0.5) -> { want = true; why = "Only ${hours(st.minutesToday)} today, so topping up by ${hh(r.backupHour)}" }
                !inWindow -> { want = false; why = "Waits until ${hh(r.fromHour)}" }
                doneToday -> { want = false; why = "Done for today: on for ${hours(st.minutesToday)}" }
                earlierTurnedOn -> { want = false; why = "Waiting: another device just took the spare solar" }
                soc >= r.onBattery && spare >= r.powerW -> { want = true; why = "Battery ${soc.roundToInt()}% with ${kw(spare)} spare solar" }
                else -> { want = false; why = "Waiting for the battery at ${r.onBattery}% and ${kw(r.powerW.toDouble())} spare" }
            }
        }
        if (want == isOn) return Decision(null, why)
        if (now - st.lastSwitchAt < MIN_GAP) return Decision(null, "$why (waits 15 minutes between switches)")
        return Decision(want, why)
    }

    /**
     * Runs after each new reading: reads the devices' states, notices when the user switched one themselves,
     * counts today's running time, and switches devices whose rules say so. Devices higher in the list go first;
     * at most one device turns on per reading, so they don't all grab the same spare solar.
     */
    suspend fun run(ctx: Context, s: Snapshot, gridUp: Boolean?) {
        if (!GoogleHome.supported() || !ctx.homeConnected || CrashLog.homeCrashed(ctx)) return
        val saved = rules(ctx)
        if (saved.isEmpty()) return
        val devices = try { GoogleHome.devices(ctx).associateBy { it.id } } catch (e: Exception) {
            ctx.homeError = "Couldn't reach Google Home: ${e.message ?: "no answer"}"; return
        }
        ctx.homeError = null
        val now = System.currentTimeMillis()
        val today = LocalDate.now().toString()
        val hour = LocalTime.now().hour
        // What each device did since the last reading (heating, energy, solar share), rules or not.
        runCatching { DeviceTracks.record(ctx, devices, saved, s, now) }
        // Timers set to skip outages: paused in Google Home while the grid is off.
        runCatching { HomeTimers.checkOutage(ctx, gridUp, devices) }
        val states = states(ctx)
        val tracks = DeviceTracks.all(ctx)
        var turnedOn = false
        for (r0 in saved) {
            val d = devices[r0.id] ?: continue
            val isOn = d.isOn ?: continue
            // Rules use the measured element power once there is one.
            val r = tracks[r0.id]?.measuredW?.takeIf { it > 0 }?.let { r0.copy(onSpareW = it) } ?: r0
            var st = states[r.id] ?: DeviceState()
            // Running time today, counted from what we saw last time (gaps over 30 minutes count as 30).
            var minutes = if (st.day == today) st.minutesToday else 0
            if (st.isOn == true && st.day == today && st.seenAt > 0) minutes += ((now - st.seenAt) / 60_000L).toInt().coerceIn(0, 30)
            st = observe(st, isOn, now).copy(minutesToday = minutes, day = today, seenAt = now)
            // Switched by hand (in Google Home, by voice or at the wall)? Then the person wins for a while.
            if (st.lastCommand != null && st.lastCommand != isOn && now - st.lastSwitchAt > 2 * 60_000L) {
                st = st.copy(lastCommand = isOn, pausedUntil = now + PAUSE_AFTER_MANUAL)
            }
            if (!r.enabled || ctx.homePaused) { states[r.id] = st; continue }
            val dec = decide(r, st, s, gridUp, now, hour, isOn, turnedOn, backupSkippedToday(ctx), LocalTime.now().let { it.hour * 60 + it.minute })
            if (dec.switchTo != null) {
                try {
                    GoogleHome.set(ctx, r.id, dec.switchTo)
                    st = observe(st, dec.switchTo, now).copy(lastCommand = dec.switchTo, lastSwitchAt = now, reason = dec.reason)
                    if (dec.switchTo) turnedOn = true
                    if (ctx.homeNotify) Alerts.notify(ctx, 40 + saved.indexOf(r0), "${r.name} ${if (dec.switchTo) "on" else "off"}", dec.reason + ".")
                } catch (e: Exception) {
                    st = st.copy(reason = "Couldn't switch it: ${e.message ?: "no answer"}")
                }
            } else st = st.copy(reason = dec.reason)
            states[r.id] = st
        }
        saveStates(ctx, states)
    }

    /** The user switched a device from the app: do it, and let the rules wait. */
    suspend fun manual(ctx: Context, id: String, on: Boolean) {
        GoogleHome.set(ctx, id, on)
        val now = System.currentTimeMillis()
        val states = states(ctx)
        val st = states[id] ?: DeviceState()
        val rulesOn = rules(ctx).firstOrNull { it.id == id }?.enabled == true
        states[id] = observe(st, on, now).copy(lastCommand = on, lastSwitchAt = now, pausedUntil = now + PAUSE_AFTER_MANUAL,
            reason = if (rulesOn) "You switched it ${if (on) "on" else "off"}, so the rules wait 2 hours" else "")
        saveStates(ctx, states)
    }
}
