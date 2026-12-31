package com.solarwidget.sunsynk

import android.app.backup.BackupManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings backup for a new phone. Only the settings below are copied, never passwords, keys,
 * tokens or cached readings. They go to a separate small file that Android's own backup saves
 * (see res/xml/backup_rules.xml), and can also be saved to or restored from a file.
 */
object Backup {
    private const val FILE = "settings_backup"

    /** The settings that travel to a new phone. Anything not listed here stays on this phone. */
    val KEYS = setOf(
        "server", "username", "deyeRegion", "plantId", "plantName", "interval", "widgetTheme", "appTheme", "homeSky",
        "alertLow", "alertLowLevel", "alertGridOff", "alertGridBack", "alertOffline", "alertSummary", "outageCountdown",
        "battManual", "battReserve",
        "fcEnabled", "fcSource", "fcLat", "fcLon", "fcPlace", "fcKwp", "fcFacing", "fcTilt", "solcastSite", "fcHintDismissed",
        "compareYesterday", "widgetTintStatus", "hiddenSeries", "homeOrder", "homeHidden", "liveCompact", "checklistHidden"
    )

    private fun main(c: Context) = c.applicationContext.getSharedPreferences("solarwidget", Context.MODE_PRIVATE)
    private fun copy(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Copies the listed settings into the backup file and tells Android they changed. */
    fun save(context: Context) {
        val json = toJson(main(context).all).toString()
        val b = copy(context)
        if (b.getString("settings", null) == json) return
        b.edit().putString("settings", json).putLong("savedAt", System.currentTimeMillis()).apply()
        try { BackupManager(context).dataChanged() } catch (_: Exception) { }
    }

    /** On a new phone (nothing set up yet), brings back settings Android restored. True if it did. */
    fun restoreIfNew(context: Context): Boolean {
        val m = main(context)
        if (m.getBoolean("backupChecked", false)) return false
        m.edit().putBoolean("backupChecked", true).apply()
        if (m.contains("username")) return false
        val json = copy(context).getString("settings", null) ?: return false
        return apply(context, json) > 0
    }

    /** The file contents for "Save to file". */
    fun export(context: Context): String = JSONObject()
        .put("app", "solar-widget").put("version", 1)
        .put("savedAt", System.currentTimeMillis())
        .put("settings", toJson(main(context).all)).toString(2)

    /** Reads a saved file (or the backup copy). Returns how many settings were applied. */
    fun restore(context: Context, text: String): Int {
        val o = JSONObject(text)
        require(o.optString("app") == "solar-widget") { "This isn't a Solar Glance settings file" }
        return apply(context, o.getJSONObject("settings").toString())
    }

    private fun apply(context: Context, json: String): Int {
        val o = JSONObject(json)
        val e = main(context).edit()
        var n = 0
        for (key in o.keys()) {
            if (key !in KEYS) continue
            val item = o.getJSONObject(key)
            when (item.getString("t")) {
                "b" -> e.putBoolean(key, item.getBoolean("v"))
                "i" -> e.putInt(key, item.getInt("v"))
                "l" -> e.putLong(key, item.getLong("v"))
                "f" -> e.putFloat(key, item.getDouble("v").toFloat())
                "s" -> e.putString(key, item.getString("v"))
                "set" -> { val a = item.getJSONArray("v"); e.putStringSet(key, (0 until a.length()).map { a.getString(it) }.toSet()) }
                else -> continue
            }
            n++
        }
        e.apply()
        return n
    }

    private fun toJson(all: Map<String, *>): JSONObject {
        val o = JSONObject()
        for ((k, v) in all) {
            if (k !in KEYS || v == null) continue
            val item = when (v) {
                is Boolean -> JSONObject().put("t", "b").put("v", v)
                is Int -> JSONObject().put("t", "i").put("v", v)
                is Long -> JSONObject().put("t", "l").put("v", v)
                is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                is String -> JSONObject().put("t", "s").put("v", v)
                is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                else -> continue
            }
            o.put(k, item)
        }
        return o
    }
}
