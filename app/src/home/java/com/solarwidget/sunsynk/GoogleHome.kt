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
            val traits: List<TraitFactory<out Trait>> = listOf(OnOff, LevelControl, BasicInformation, TemperatureControl, TemperatureMeasurement)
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
                    val onOff = types.flatMap { it.traits() }.filterIsInstance<OnOff>().firstOrNull()
                    seen += "${device.name} (${kinds}${if (onOff == null) ", no on/off" else ""})"
                    if (onOff != null) out += HomeDevice(device.id.id, device.name, roomOf[device.id.id].orEmpty(), onOff.onOff, kindOf(kinds, device.name))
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
}
