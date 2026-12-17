package com.solarwidget.sunsynk

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.launch

/** A widget's own settings: which system, which colours, and what tapping it does. */
class WidgetConfigActivity : AppCompatActivity() {
    private var id = AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var cfg: WidgetConfig
    private lateinit var kind: WidgetKind

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // If the screen is closed without saving, the launcher doesn't add the widget.
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID && !intent.getBooleanExtra("smokeTest", false)) { finish(); return }
        setContentView(R.layout.activity_widget_config)

        val m = AppWidgetManager.getInstance(this)
        val provider = m.getAppWidgetInfo(id)?.provider?.className
        kind = WidgetKind.entries.firstOrNull { it.provider.name == provider } ?: WidgetKind.ADAPTIVE
        val existing = WidgetConfigs.get(this, id)
        cfg = existing
        val prefs = Prefs(this)
        findViewById<TextView>(R.id.cfgKind).text = when (kind) {
            WidgetKind.ADAPTIVE -> "Resizable: drag its edges to show more or less"
            WidgetKind.CLASSIC -> "Classic"; WidgetKind.RING -> "Battery ring"; WidgetKind.FLOW -> "Energy flow"
            WidgetKind.BIG -> "Big battery"; WidgetKind.STRIP -> "Strip"; WidgetKind.DOT -> "Battery dot"
        }
        val placedBefore = intent.getBooleanExtra("reconfigure", false) ||
            getSharedPreferences("widget_configs", MODE_PRIVATE).contains("w${id}_tap")
        findViewById<MaterialButton>(R.id.cfgDone).text = if (placedBefore) "Save" else "Add widget"

        // Colours
        val themes = findViewById<ChipGroup>(R.id.cfgTheme)
        val options = listOf<Pair<WidgetTheme?, String>>(null to "Like the app", WidgetTheme.AUTO to "Match phone",
            WidgetTheme.LIGHT to "Light", WidgetTheme.DARK to "Dark", WidgetTheme.DYNAMIC to "From wallpaper")
        for ((theme, label) in options) {
            themes.addView(Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
                text = label; isCheckable = true; isCheckedIconVisible = true
                isChecked = cfg.theme == theme
                setOnCheckedChangeListener { _, on -> if (on) { cfg = cfg.copy(theme = theme); preview() } }
            })
        }

        // Tapping it
        val taps = findViewById<RadioGroup>(R.id.cfgTap)
        for (t in WidgetTap.entries) {
            taps.addView(RadioButton(this).apply {
                text = t.label; this.id = View.generateViewId(); isChecked = cfg.tap == t
                minHeight = (48 * resources.displayMetrics.density).toInt()
                setOnCheckedChangeListener { _, on -> if (on) cfg = cfg.copy(tap = t) }
            })
        }

        // System: only when the account has more than one
        if (prefs.isSignedIn) lifecycleScope.launch {
            val plants = runCatching { Repository(this@WidgetConfigActivity).plants() }.getOrDefault(emptyList())
            if (plants.size < 2) return@launch
            findViewById<View>(R.id.cfgSystemBox).visibility = View.VISIBLE
            val group = findViewById<RadioGroup>(R.id.cfgSystem)
            fun add(label: String, pid: Long, name: String) = group.addView(RadioButton(this@WidgetConfigActivity).apply {
                text = label; this.id = View.generateViewId()
                isChecked = cfg.plantId == pid
                minHeight = (48 * resources.displayMetrics.density).toInt()
                setOnCheckedChangeListener { _, on -> if (on) { cfg = cfg.copy(plantId = pid, plantName = name); preview() } }
            })
            add("Same as the app (${prefs.plantName.ifBlank { "current system" }})", 0L, "")
            plants.filter { it.id != prefs.plantId }.forEach { add(it.name, it.id, it.name) }
        }

        findViewById<View>(R.id.cfgCancel).setOnClickListener { finish() }
        findViewById<View>(R.id.cfgDone).setOnClickListener {
            WidgetConfigs.set(this, id, cfg)
            if (cfg.plantId != 0L && cfg.plantId != prefs.plantId) Scheduler.refreshNow(this)
            Scheduler.schedulePeriodic(this)
            m.updateAppWidget(id, Widgets.buildFor(this, kind, id, m))
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
            finish()
        }
        preview()
    }

    /** The widget as it will look, drawn with the real layout. */
    private fun preview() {
        val area = findViewById<FrameLayout>(R.id.cfgPreview)
        area.removeAllViews()
        val d = resources.displayMetrics.density
        area.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(MaterialColors.getColor(area, com.google.android.material.R.attr.colorPrimaryContainer),
                MaterialColors.getColor(area, com.google.android.material.R.attr.colorTertiaryContainer))
        ).apply { cornerRadius = 18 * d }
        val shown = if (kind == WidgetKind.ADAPTIVE) WidgetKind.RING else kind
        val (w, h) = when (shown) {
            WidgetKind.FLOW -> 300 to 224; WidgetKind.BIG -> 160 to 160; WidgetKind.STRIP -> 190 to 66
            WidgetKind.DOT -> 72 to 72; else -> 320 to 150
        }
        val areaW = resources.displayMetrics.widthPixels / d - 40 - 16
        val k = minOf(1f, areaW / w, 160f / h)
        val holder = FrameLayout(this)
        try {
            holder.addView(Widgets.build(this, shown, cfg).apply(applicationContext, holder))
        } catch (e: Exception) { return }
        holder.scaleX = k; holder.scaleY = k
        area.addView(holder, FrameLayout.LayoutParams((w * d).toInt(), (h * d).toInt(), android.view.Gravity.CENTER))
    }
}
