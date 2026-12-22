package com.solarwidget.sunsynk

import android.content.Context
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import com.google.home.DeviceType
import com.google.home.DeviceTypeFactory
import com.google.home.FactoryRegistry
import com.google.home.Home
import com.google.home.HomeClient
import com.google.home.HomeConfig
import com.google.home.ForcePermissionFlow
import com.google.home.PermissionsResultStatus
import com.google.home.PermissionsState
import com.google.home.Trait
import com.google.home.TraitFactory
import com.google.home.matter.standard.BasicInformation
import com.google.home.matter.standard.ElectricalPowerMeasurement
import com.google.home.matter.standard.ColorTemperatureLightDevice
import com.google.home.matter.standard.DimmableLightDevice
import com.google.home.matter.standard.ExtendedColorLightDevice
import com.google.home.matter.standard.GenericSwitchDevice
import com.google.home.matter.standard.LevelControl
import com.google.home.matter.standard.OnOff
import com.google.home.matter.standard.OnOffLightDevice
import com.google.home.matter.standard.OnOffLightSwitchDevice
import com.google.home.matter.standard.OnOffPluginUnitDevice
import com.google.home.matter.standard.TemperatureControl
import com.google.home.matter.standard.TemperatureMeasurement
import com.google.home.google.GoogleBoilerDevice
import com.google.home.google.GooglePowerControlDevice
import com.google.home.google.GoogleWaterHeaterDevice
import com.google.home.google.Time
import com.google.home.automation.automation
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

/**
 * Google Home: the devices the user shared with Solar Glance, read and switched through Google's Home APIs.
 * Everything here needs Android 10 or newer; callers check [supported] first.
 * Google's own screen asks the user which home and devices to share; nothing passes through any server of ours.
 */
object GoogleHome {
    /** True: this build has Google Home control (on Android 10 and newer; see [supported]). */
    const val available = true
    fun supported() = Build.VERSION.SDK_INT >= 29

    @Volatile private var client: HomeClient? = null

    @RequiresApi(29)
    private fun client(ctx: Context): HomeClient = client ?: synchronized(this) {
        client ?: run {
            // Only the kinds of device that switch on and off: plugs, switches, water heaters (geyser controllers
            // often show up as one), power controls and lights.
            val types: List<DeviceTypeFactory<out DeviceType>> = listOf(
                OnOffPluginUnitDevice, OnOffLightSwitchDevice, GenericSwitchDevice, GoogleWaterHeaterDevice,
                GoogleBoilerDevice, GooglePowerControlDevice, OnOffLightDevice, DimmableLightDevice,
                ColorTemperatureLightDevice, ExtendedColorLightDevice)
            val traits: List<TraitFactory<out Trait>> = listOf(OnOff, LevelControl, BasicInformation, TemperatureControl, TemperatureMeasurement,
                ElectricalPowerMeasurement, Time)
            // Errors inside Google's library are reported in the app rather than closing it.
            val safety = kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
                android.util.Log.e("GoogleHome", "Google Home library error", e)
                ctx.applicationContext.getSharedPreferences("google_home", Context.MODE_PRIVATE).edit()
                    .putString("error", "Google Home hit a problem: ${e.javaClass.simpleName}${e.message?.let { ": $it" } ?: ""}").apply()
            }
            // No Job in here: Google's library runs its flows on this context, and flows don't allow one.
            val config = HomeConfig(coroutineContext = Dispatchers.IO + safety,
                factoryRegistry = FactoryRegistry(types = types, traits = traits))
            Home.getClient(ctx.applicationContext, homeConfig = config).also { client = it }
        }
    }

    /** Must be called from the activity's onCreate, so Google's permission screen can report back. */
    fun register(activity: ComponentActivity) {
        if (!supported()) return
        runCatching { client(activity).registerActivityResultCallerForPermissions(activity) }
    }

    /** True once the user has shared at least one home with Solar Glance. */
    suspend fun hasAccess(ctx: Context): Boolean {
        if (!supported()) return false
        return runCatching {
            withTimeout(15_000) {
                client(ctx).hasPermissions().first { it != PermissionsState.PERMISSIONS_STATE_UNINITIALIZED } == PermissionsState.GRANTED
            }
        }.getOrDefault(false)
    }

    /** Opens Google's screen to choose the home and devices. Returns true if the user allowed it. */
    suspend fun requestAccess(ctx: Context): Boolean {
        if (!supported()) return false
        val result = client(ctx).requestPermissions(ForcePermissionFlow.FORCE_LAUNCH)
        return result.status == PermissionsResultStatus.SUCCESS
    }

    /**
     * Every shared device that turns on and off, with its room and whether it's on now.
     * Also saves a one-line note of everything Google shared (each device and its kind), so the
     * Google Home section can show what came through when a device doesn't appear.
     */
    suspend fun devices(ctx: Context): List<HomeDevice> {
        if (!supported()) return emptyList()
        val out = ArrayList<HomeDevice>()
        val seen = ArrayList<String>()
        withTimeout(30_000) {
            val structures = client(ctx).structures().first()
            if (structures.isEmpty()) seen += "no homes"
            for (structure in structures) {
                val roomOf = HashMap<String, String>()
                runCatching { for (room in structure.rooms().first()) for (d in room.devices().first()) roomOf[d.id.id] = room.name }
                val all = structure.devices().first()
                if (all.isEmpty()) seen += "${structure.name}: no devices"
                for (device in all) {
                    val types = runCatching { device.types().first() }.getOrDefault(emptySet())
                    val kinds = types.joinToString("/") { it.javaClass.simpleName.removeSuffix("Device").removeSuffix("Impl") }.ifBlank { "unknown" }
                    val traits = types.flatMap { it.traits() }
                    val onOff = traits.filterIsInstance<OnOff>().firstOrNull()
                    // Some devices (Matter plugs and switches) report what they draw, in milliwatts.
                    val reported = runCatching { traits.filterIsInstance<ElectricalPowerMeasurement>().firstOrNull()?.activePower }.getOrNull()
                    seen += "${device.name} (${kinds}${if (onOff == null) ", no on/off" else ""}${if (reported != null) ", reports power" else ""})"
                    if (onOff != null) out += HomeDevice(device.id.id, device.name, roomOf[device.id.id].orEmpty(), onOff.onOff,
                        kindOf(kinds, device.name), reported?.let { kotlin.math.abs(it) / 1000.0 })
                }
            }
        }
        ctx.getSharedPreferences("google_home", Context.MODE_PRIVATE).edit()
            .putString("shared", seen.joinToString(", ")).apply()
        return out.distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }

    /** Geyser, plug, light or switch, from Google's device kind (and the name, as geyser controllers often show up as switches). */
    private fun kindOf(kinds: String, name: String): String {
        val k = kinds.lowercase(); val n = name.lowercase()
        return when {
            "waterheater" in k || "boiler" in k || "geyser" in n || "water heater" in n || "geyser" in k -> "geyser"
            "light" in k && "switch" !in k -> "light"
            "plugin" in k || "outlet" in k || "plug" in n -> "plug"
            else -> "switch"
        }
    }

    /** Switches one device. Throws if Google Home can't reach it. */
    suspend fun set(ctx: Context, id: String, on: Boolean) {
        if (!supported()) return
        withTimeout(30_000) {
            for (structure in client(ctx).structures().first()) {
                val device = structure.devices().first().firstOrNull { it.id.id == id } ?: continue
                val onOff = device.types().first().flatMap { it.traits() }.filterIsInstance<OnOff>().firstOrNull()
                    ?: throw IllegalStateException("${device.name} can't be switched")
                if (on) onOff.on() else onOff.off()
                return@withTimeout
            }
            throw IllegalStateException("That device isn't shared with Solar Glance any more")
        }
    }

    // ---------- Timers, as Google Home automations ----------

    /**
     * Creates an automation that switches the device on at [onMin] (minute of the day) on [days], and off [minutes] later.
     * Returns its id. Throws with a readable message if Google Home won't run it (no home address, say).
     */
    suspend fun createTimer(ctx: Context, deviceId: String, onMin: Int, minutes: Int, days: List<DayOfWeek>, name: String, active: Boolean): String {
        if (!supported()) throw IllegalStateException("Needs Android 10 or newer")
        return withTimeout(45_000) {
            for (structure in client(ctx).structures().first()) {
                val device = structure.devices().first().firstOrNull { it.id.id == deviceId } ?: continue
                val type = device.types().first().firstOrNull { t -> t.traits().any { it is OnOff } }
                    ?: throw IllegalStateException("${device.name} can't be switched")
                val factory = type.factory
                val title = name.take(60)
                // Does Google Home offer scheduled times for this home? (It needs the home's address for the time zone.)
                val timeCandidate = runCatching {
                    withTimeout(15_000) {
                        structure.allCandidates().first().filterIsInstance<com.google.home.automation.EventCandidate>()
                            .firstOrNull { it.eventFactory == Time.ScheduledTimeEvent || it.eventId.contains("ScheduledTime", true) }
                    }
                }.getOrNull()
                val reasons = timeCandidate?.unsupportedReasons.orEmpty()
                if (reasons.any { it is com.google.home.automation.MissingStructureAddressSetup })
                    throw IllegalStateException("Google Home needs your home's address to know its time zone. Add it in the Google Home app (tap Settings, then Home information), then try again.")
                fun draft(withDays: Boolean) = automation {
                    this.name = title
                    description = "Made by Solar Glance. Change or delete it in Solar Glance."
                    isActive = active
                    sequential {
                        starter(structure, Time.ScheduledTimeEvent) {
                            parameter(Time.ScheduledTimeEvent.clockTime(LocalTime.of(onMin / 60 % 24, onMin % 60)))
                            if (withDays) parameter(Time.ScheduledTimeEvent.daysOfWeek(days))
                        }
                        action(device, factory) { command(OnOff.on()) }
                        delayFor(Duration.ofMinutes(minutes.toLong().coerceIn(1, 24 * 60 - 1)))
                        action(device, factory) { command(OnOff.off()) }
                    }
                }
                fun describe(a: com.google.home.automation.Automation) = a.validationIssues.joinToString(", ") { i ->
                    "${i.issueType.name} (${i.node?.javaClass?.simpleName ?: "?"})" }
                var created = structure.createAutomation(draft(true))
                if (!created.isValid && days.size == 7 && created.validationIssues.any { it.issueType.name.contains("Parameter") }) {
                    // Every day: the day list isn't needed, so try without it.
                    runCatching { structure.deleteAutomation(created) }
                    created = structure.createAutomation(draft(false))
                }
                if (!created.isValid) {
                    val issues = describe(created)
                    runCatching { structure.deleteAutomation(created) }
                    val offer = if (timeCandidate == null) "Google Home didn't list scheduled times for this home. " else
                        reasons.takeIf { it.isNotEmpty() }?.joinToString(", ", "Google says: ", ". ") { it.javaClass.simpleName } ?: ""
                    val params = timeCandidate?.fields?.keys?.joinToString(", ")?.let { " Time options: $it." } ?: ""
                    throw IllegalStateException("Google Home couldn't set up this timer. ${offer}Problem: $issues.$params")
                }
                return@withTimeout created.id.id
            }
            throw IllegalStateException("That device isn't shared with Solar Glance any more")
        }
    }

    private suspend fun findAutomation(ctx: Context, automationId: String): Pair<com.google.home.Structure, com.google.home.automation.Automation>? {
        for (structure in client(ctx).structures().first()) {
            val a = structure.automations().first().firstOrNull { it.id.id == automationId }
            if (a != null) return structure to a
        }
        return null
    }

    /** Pauses or resumes a timer's automation. */
    suspend fun setAutomationActive(ctx: Context, automationId: String, active: Boolean) {
        if (!supported()) return
        withTimeout(30_000) {
            val (_, a) = findAutomation(ctx, automationId) ?: throw IllegalStateException("That timer isn't in Google Home any more")
            if (a.isActive != active) a.update { isActive = active }
        }
    }

    /** Deletes a timer's automation (fine if it's already gone). */
    suspend fun deleteAutomation(ctx: Context, automationId: String) {
        if (!supported()) return
        withTimeout(30_000) {
            val (structure, a) = findAutomation(ctx, automationId) ?: return@withTimeout
            structure.deleteAutomation(a)
        }
    }
}
