package com.solarwidget.sunsynk

import android.content.Context

/** What tapping a widget does. */
enum class WidgetTap(val label: String) {
    APP("Opens the app"), REFRESH("Refreshes the readings"), BATTERY("Opens battery details"),
    HISTORY("Opens History"), FORECAST("Opens the solar forecast")
}

/**
 * One widget's own settings (from the screen shown when it's added, or "Widget settings" on Android 12+).
 * Anything left unset follows the app: the app's system and the colours chosen in Settings.
 */
data class WidgetConfig(
    val plantId: Long = 0L,          // 0 = the system the app shows
    val plantName: String = "",
    val theme: WidgetTheme? = null,  // null = the colours chosen in Settings
    val tap: WidgetTap = WidgetTap.APP
)

object WidgetConfigs {
    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("widget_configs", Context.MODE_PRIVATE)

    fun get(context: Context, id: Int): WidgetConfig {
        val s = sp(context)
        if (!s.contains("w${id}_tap")) return WidgetConfig()
        return WidgetConfig(
            plantId = s.getLong("w${id}_plant", 0L),
            plantName = s.getString("w${id}_plantName", "").orEmpty(),
            theme = s.getString("w${id}_theme", null)?.let { n -> WidgetTheme.entries.firstOrNull { it.name == n } },
            tap = WidgetTap.entries.firstOrNull { it.name == s.getString("w${id}_tap", null) } ?: WidgetTap.APP)
    }

    fun set(context: Context, id: Int, c: WidgetConfig) = sp(context).edit()
        .putLong("w${id}_plant", c.plantId).putString("w${id}_plantName", c.plantName)
        .putString("w${id}_theme", c.theme?.name).putString("w${id}_tap", c.tap.name).apply()

    fun remove(context: Context, ids: IntArray) = sp(context).edit().apply {
        ids.forEach { id -> listOf("plant", "plantName", "theme", "tap").forEach { remove("w${id}_$it") } }
    }.apply()

    /** Other systems that placed widgets want readings for (besides the app's own). */
    fun otherPlants(context: Context, appPlant: Long): Map<Long, String> {
        val s = sp(context)
        val m = android.appwidget.AppWidgetManager.getInstance(context)
        val placed = WidgetKind.entries.flatMap { k ->
            m.getAppWidgetIds(android.content.ComponentName(context, k.provider)).toList() }.toSet()
        return placed.mapNotNull { id ->
            val p = s.getLong("w${id}_plant", 0L)
            if (p == 0L || p == appPlant) null else p to s.getString("w${id}_plantName", "").orEmpty()
        }.toMap()
    }

    /** Readings for a system other than the app's, kept for widgets that show it. */
    fun snapshot(context: Context, plant: Long): Snapshot? = Snapshot.fromJson(sp(context).getString("snap_$plant", null))
    fun saveSnapshot(context: Context, plant: Long, s: Snapshot) = sp(context).edit().putString("snap_$plant", s.toJson()).apply()
}
