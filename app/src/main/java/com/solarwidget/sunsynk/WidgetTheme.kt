package com.solarwidget.sunsynk

import android.content.Context
import android.content.res.Configuration
import android.os.Build

/** Colour choice for the widgets. */
enum class WidgetTheme { DYNAMIC, AUTO, LIGHT, DARK;
    companion object {
        fun fromName(n: String?): WidgetTheme =
            entries.firstOrNull { it.name == n }
                ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) DYNAMIC else DARK
    }
}

/** The colour roles every widget layout uses. */
data class Pal(
    val surface: Int, val onSurface: Int, val onSurfaceVariant: Int,
    val primary: Int, val track: Int,
    val solar: Int, val home: Int, val grid: Int,
    val solarC: Int, val homeC: Int, val gridC: Int, val battC: Int
)

/** Day and night palettes; Android picks between them in the launcher on Android 12+. */
data class Palettes(val day: Pal, val night: Pal, val current: Pal)

object Themes {
    private val LIGHT = Pal(
        surface = 0xFFFFFFFF.toInt(), onSurface = 0xFF1B1D21.toInt(), onSurfaceVariant = 0xFF5F646B.toInt(),
        primary = 0xFF1E9E5A.toInt(), track = 0xFFE3E5E8.toInt(),
        solar = 0xFFC68A00.toInt(), home = 0xFF1D6FC0.toInt(), grid = 0xFF7A55C8.toInt(),
        solarC = 0xFFFFF1CC.toInt(), homeC = 0xFFDCEBFB.toInt(), gridC = 0xFFECE4FA.toInt(), battC = 0xFFD5F2E2.toInt()
    )
    private val DARK = Pal(
        surface = 0xFF1B1F24.toInt(), onSurface = 0xFFFFFFFF.toInt(), onSurfaceVariant = 0xFFC8CCD2.toInt(),
        primary = 0xFF4CD08A.toInt(), track = 0xFF3A3F46.toInt(),
        solar = 0xFFFFC23D.toInt(), home = 0xFF6FB7FF.toInt(), grid = 0xFFC7A6FF.toInt(),
        solarC = 0x40FFC23D, homeC = 0x406FB7FF, gridC = 0x40C7A6FF, battC = 0x404CD08A
    )

    fun resolve(context: Context, theme: WidgetTheme): Palettes {
        val (day, night) = when (theme) {
            WidgetTheme.LIGHT -> LIGHT to LIGHT
            WidgetTheme.DARK -> DARK to DARK
            WidgetTheme.AUTO -> LIGHT to DARK
            WidgetTheme.DYNAMIC -> dynamic(context, false) to dynamic(context, true)
        }
        val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return Palettes(day, night, if (isNight) night else day)
    }

    /** Reads the dyn_* colours (Material You on Android 12+) in light or dark mode. */
    private fun dynamic(context: Context, night: Boolean): Pal {
        val cfg = Configuration(context.resources.configuration)
        cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        val c = context.createConfigurationContext(cfg)
        fun col(id: Int) = c.getColor(id)
        return Pal(
            surface = col(R.color.dyn_surface), onSurface = col(R.color.dyn_on_surface),
            onSurfaceVariant = col(R.color.dyn_on_surface_variant),
            primary = col(R.color.dyn_primary), track = col(R.color.dyn_track),
            solar = col(R.color.dyn_solar), home = col(R.color.dyn_home), grid = col(R.color.dyn_grid),
            solarC = col(R.color.dyn_solar_c), homeC = col(R.color.dyn_home_c),
            gridC = col(R.color.dyn_grid_c), battC = col(R.color.dyn_batt_c)
        )
    }
}
