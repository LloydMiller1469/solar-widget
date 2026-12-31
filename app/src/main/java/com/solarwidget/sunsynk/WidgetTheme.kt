package com.solarwidget.sunsynk

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import com.google.android.material.color.MaterialColors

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
    val solarC: Int, val homeC: Int, val gridC: Int, val battC: Int,
    /** Idle lines in the flow widget, and bars when readings are old. */
    val line: Int,
    /** Battery colours when it's getting low (amber) and below the alert level (red). */
    val warn: Int, val danger: Int,
    /** Background behind the warning text. */
    val warnC: Int
)

/** Day and night palettes; Android picks between them in the launcher on Android 12+. */
data class Palettes(val day: Pal, val night: Pal, val current: Pal)

object Themes {
    private val LIGHT = Pal(
        surface = 0xFFFFFFFF.toInt(), onSurface = 0xFF1B1D21.toInt(), onSurfaceVariant = 0xFF5F646B.toInt(),
        primary = 0xFF1E9E5A.toInt(), track = 0xFFE3E5E8.toInt(),
        solar = 0xFFB07800.toInt(), home = 0xFF1D6FC0.toInt(), grid = 0xFF7A55C8.toInt(),
        solarC = 0xFFFFF1CC.toInt(), homeC = 0xFFDCEBFB.toInt(), gridC = 0xFFECE4FA.toInt(), battC = 0xFFD5F2E2.toInt(),
        line = 0xFFC9CDD3.toInt(), warn = 0xFFB26B00.toInt(), danger = 0xFFC62828.toInt(), warnC = 0xFFFFE7C2.toInt()
    )
    private val DARK = Pal(
        surface = 0xFF1B1F24.toInt(), onSurface = 0xFFFFFFFF.toInt(), onSurfaceVariant = 0xFFC8CCD2.toInt(),
        primary = 0xFF4CD08A.toInt(), track = 0xFF3A3F46.toInt(),
        solar = 0xFFFFC23D.toInt(), home = 0xFF6FB7FF.toInt(), grid = 0xFFC7A6FF.toInt(),
        solarC = 0x40FFC23D, homeC = 0x406FB7FF, gridC = 0x40C7A6FF, battC = 0x404CD08A,
        line = 0xFF5A616B.toInt(), warn = 0xFFFFB547.toInt(), danger = 0xFFFF6B6B.toInt(), warnC = 0x38FFB547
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

    /**
     * Material You colours in light or dark mode. Surfaces, text and the battery come from the
     * wallpaper. Solar, home and grid keep their own hues (amber, blue, purple), nudged towards
     * the wallpaper colour so they still match but stay easy to tell apart.
     */
    private fun dynamic(context: Context, night: Boolean): Pal {
        val cfg = Configuration(context.resources.configuration)
        cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        val c = context.createConfigurationContext(cfg)
        fun col(id: Int) = c.getColor(id)
        val primary = col(R.color.dyn_primary)
        fun h(color: Long) = MaterialColors.harmonize(color.toInt(), primary)
        return if (night) Pal(
            surface = col(R.color.dyn_surface), onSurface = col(R.color.dyn_on_surface),
            onSurfaceVariant = col(R.color.dyn_on_surface_variant),
            primary = primary, track = col(R.color.dyn_track),
            solar = h(0xFFF5C04A), home = h(0xFF8EC2FF), grid = h(0xFFCDB2FF),
            solarC = h(0xFF4D3A00), homeC = h(0xFF12385E), gridC = h(0xFF3B2A66), battC = col(R.color.dyn_batt_c),
            line = col(R.color.dyn_line), warn = h(0xFFFFB547), danger = h(0xFFFF8A80), warnC = h(0xFF4A3000)
        ) else Pal(
            surface = col(R.color.dyn_surface), onSurface = col(R.color.dyn_on_surface),
            onSurfaceVariant = col(R.color.dyn_on_surface_variant),
            primary = primary, track = col(R.color.dyn_track),
            solar = h(0xFF946600), home = h(0xFF2F6FB0), grid = h(0xFF7350B8),
            solarC = h(0xFFF8E2A8), homeC = h(0xFFD3E4F8), gridC = h(0xFFE8DEF6), battC = col(R.color.dyn_batt_c),
            line = col(R.color.dyn_line), warn = h(0xFFA15C00), danger = h(0xFFBA1A1A), warnC = h(0xFFFFDDB3)
        )
    }

    enum class Status { CHARGING, ON_BATTERY, GRID_OFF }

    /** The same colours on a background tinted by what the battery is doing (light and dark versions). */
    fun withStatus(p: Palettes, status: Status?): Palettes {
        if (status == null) return p
        val (day, night) = when (status) {
            Status.CHARGING -> 0xFFD3F1D6.toInt() to 0xFF0F3A1A.toInt()
            Status.ON_BATTERY -> 0xFFFFE3B3.toInt() to 0xFF4A3300.toInt()
            Status.GRID_OFF -> 0xFFFFD8D3.toInt() to 0xFF4F1612.toInt()
        }
        fun tint(pal: Pal, bg: Int): Pal {
            // Which of the two the palette is: light surfaces get the light tint.
            val light = androidx.core.graphics.ColorUtils.calculateLuminance(pal.surface) > 0.4
            return pal.copy(surface = if (light) day else night, track = if (light) 0x99FFFFFF.toInt() else 0x40FFFFFF)
        }
        val d = tint(p.day, day); val n = tint(p.night, night)
        val cur = if (p.current === p.night) n else d
        return Palettes(d, n, cur)
    }

    /** Battery colour for a level: normal, amber below 30%, red below the low-battery level. */
    fun level(p: Pal, soc: Double, lowLevel: Int): Int = when {
        soc.isNaN() -> p.primary
        soc < lowLevel.coerceIn(5, 50) -> p.danger
        soc < 30 -> p.warn
        else -> p.primary
    }
}
