package com.solarwidget.sunsynk

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors

/** The app's colour language: each kind of thing has a soft tint, an ink for its figures and an icon colour. */
enum class Tint(val bg: Int, val ink: Int, val icon: Int) {
    SOLAR(R.color.tint_solar, R.color.ink_solar, R.color.chart_solar),
    HOME(R.color.tint_home, R.color.ink_home, R.color.chart_home),
    GRID(R.color.tint_grid, R.color.ink_grid, R.color.chart_grid),
    BATT(R.color.tint_batt, R.color.ink_batt, R.color.chart_battery),
    BATT_OUT(R.color.tint_batt_out, R.color.ink_batt_out, R.color.text_battery_out),
    SUN(R.color.tint_sun_share, R.color.ink_sun_share, R.color.ink_sun_share),
    GEYSER(R.color.tint_geyser, R.color.ink_geyser, R.color.ink_geyser),
    VIOLET(R.color.tint_violet, R.color.ink_violet, R.color.ink_violet),
    TEAL(R.color.tint_teal, R.color.ink_teal, R.color.ink_teal),
    RED(R.color.tint_red, R.color.ink_red, R.color.ink_red),
    /** The theme's own colours (follows Dynamic colour). */
    PRIMARY(0, 0, 0);

    fun bg(v: View) = if (this == PRIMARY) MaterialColors.getColor(v, com.google.android.material.R.attr.colorPrimaryContainer) else v.context.getColor(bg)
    fun ink(v: View) = if (this == PRIMARY) MaterialColors.getColor(v, com.google.android.material.R.attr.colorOnPrimaryContainer) else v.context.getColor(ink)
    fun icon(v: View) = if (this == PRIMARY) MaterialColors.getColor(v, com.google.android.material.R.attr.colorOnPrimaryContainer) else v.context.getColor(icon)
}

object Tiles {
    /**
     * A tinted figure tile ("Solar · 19.3 kWh"), added to a row of tiles. The bar, when given, is a gold
     * share-of-100 bar; every tile keeps its space so a row stays the same height.
     */
    fun add(box: LinearLayout, label: String, value: String, tint: Tint, icon: Int? = null, sub: String? = null, bar: Int? = null, keepBarSpace: Boolean = true, tight: Boolean = false): View {
        val ctx = box.context
        val dp = ctx.resources.displayMetrics.density
        val v = LayoutInflater.from(ctx).inflate(R.layout.item_stat, box, false) as MaterialCardView
        v.setCardBackgroundColor(tint.bg(box)); v.radius = 20 * dp
        if (tight) (v.getChildAt(0) as LinearLayout).setPadding((9 * dp).toInt(), (10 * dp).toInt(), (7 * dp).toInt(), (10 * dp).toInt())
        v.findViewById<TextView>(R.id.statLabel).apply {
            text = label
            if (tight) {
                // Four tiles in a row: one line, shrinking a little rather than breaking a word in half.
                maxLines = 1
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 9, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }
            if (icon != null) {
                compoundDrawablePadding = ((if (tight) 3 else 5) * dp).toInt()
                setCompoundDrawablesRelative(androidx.core.content.ContextCompat.getDrawable(ctx, icon)?.mutate()?.apply {
                    setBounds(0, 0, (14 * dp).toInt(), (14 * dp).toInt()); setTint(tint.icon(box)) }, null, null, null)
            }
        }
        v.findViewById<TextView>(R.id.statValue).apply {
            text = value; setTextColor(tint.ink(box)); setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        if (sub != null) v.findViewById<TextView>(R.id.statSub).apply { text = sub; visibility = View.VISIBLE; if (tight) textSize = 11f }
        v.findViewById<com.google.android.material.progressindicator.LinearProgressIndicator>(R.id.statBar).apply {
            if (bar != null) { progress = bar.coerceIn(0, 100); visibility = View.VISIBLE } else visibility = if (keepBarSpace) View.INVISIBLE else View.GONE
        }
        v.contentDescription = "$label: $value" + (sub?.let { ", $it" } ?: "")
        val lp = v.layoutParams as LinearLayout.LayoutParams
        if (box.childCount > 0) lp.marginStart = (6 * dp).toInt()
        box.addView(v, lp)
        return v
    }

    /** A small round tinted icon, for section headings built in code. */
    fun icon(ctx: Context, tint: Tint, drawable: Int, sizeDp: Int = 28, ref: View): ImageView {
        val dp = ctx.resources.displayMetrics.density
        return ImageView(ctx).apply {
            setImageResource(drawable)
            background = androidx.core.content.ContextCompat.getDrawable(ctx, R.drawable.circle)?.mutate()
            backgroundTintList = ColorStateList.valueOf(tint.bg(ref))
            imageTintList = ColorStateList.valueOf(tint.icon(ref))
            val pad = (sizeDp * dp * 0.22f).toInt(); setPadding(pad, pad, pad, pad)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams((sizeDp * dp).toInt(), (sizeDp * dp).toInt())
        }
    }

    /** Tints a round icon that's already in a layout. */
    fun paint(icon: ImageView, tint: Tint) {
        icon.backgroundTintList = ColorStateList.valueOf(tint.bg(icon))
        icon.imageTintList = ColorStateList.valueOf(tint.icon(icon))
    }
}
