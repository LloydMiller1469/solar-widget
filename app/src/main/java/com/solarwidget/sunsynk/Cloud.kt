package com.solarwidget.sunsynk

/** The four parts of a system shown in the Live diagram. */
enum class Part(val title: String) { SOLAR("Solar"), BATTERY("Battery"), GRID("Grid"), HOME("Home") }

/** One tile in a detail panel. */
data class DetailRow(val label: String, val value: String, val sub: String = "")

/** One panel string (MPPT input). */
data class PvString(val name: String, val volts: Float, val amps: Float, val watts: Float)

/** Everything a detail panel shows beyond the live reading. */
data class Details(val rows: List<DetailRow> = emptyList(), val strings: List<PvString> = emptyList())

/** Optional extras used for alerts and the time estimate; null means "not available". */
data class Extras(val gridUp: Boolean? = null, val lastUpdate: Long? = null, val batteryKwh: Float? = null)

/** A monitoring cloud: Sunsynk (and E-Linter), or Deye Cloud. */
interface SolarCloud {
    fun login(username: String, password: String): Token
    fun plants(token: String): List<Plant>
    fun snapshot(token: String, plant: Plant): Snapshot
    fun history(token: String, plantId: Long, period: Period, date: String?): List<HistSeries>

    /** An extra id some clouds need for device details (Sunsynk's inverter serial), or null. */
    fun deviceId(token: String, plant: Plant): String? = null
    fun extras(token: String, plant: Plant, wantGrid: Boolean, wantUpdate: Boolean, wantBattery: Boolean): Extras = Extras()
    fun details(token: String, plant: Plant, part: Part): Details = Details()

    /** Which features this cloud can provide. */
    val supportsGridStatus: Boolean get() = false
    val supportsBatterySize: Boolean get() = false
}
