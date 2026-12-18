package com.solarwidget.wear

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** The watch screen: the same readings as the tile, with Refresh and Open on phone. */
class MainActivity : ComponentActivity() {

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> runOnUiThread { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Release check only (emulator, no phone): example readings so the screen and tiles have something to draw.
        if (intent.getBooleanExtra("smokeTest", false) && WatchStore.load(this) == null) {
            val now = System.currentTimeMillis()
            WatchStore.save(this, WatchState("Example home", 82.0, 3900.0, 390.0, 0.0, 2400.0, true, false, false, false,
                1, 0L, now, now, 20, false, "Full by 14:40", "Full by about 14:40",
                true, listOf("Today", "Tomorrow"), listOf(30f, 24f), now))
            PhoneLink.updateAll(this)
        }
        findViewById<Button>(R.id.refresh).setOnClickListener {
            findViewById<TextView>(R.id.updated).text = "Asking your phone…"
            lifecycleScope.launch {
                if (!PhoneLink.askForRefresh(this@MainActivity, force = true))
                    Toast.makeText(this@MainActivity, "Phone not connected", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.openPhone).setOnClickListener {
            lifecycleScope.launch {
                val ok = PhoneLink.openOnPhone(this@MainActivity)
                Toast.makeText(this@MainActivity, if (ok) "Opening on your phone" else "Phone not connected", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        WatchStore.prefs(this).registerOnSharedPreferenceChangeListener(listener)
        render()
        lifecycleScope.launch {
            PhoneLink.pull(this@MainActivity)
            PhoneLink.askForRefresh(this@MainActivity)
        }
    }

    override fun onPause() {
        WatchStore.prefs(this).unregisterOnSharedPreferenceChangeListener(listener)
        super.onPause()
    }

    private fun render() {
        val s = WatchStore.load(this)
        val status = findViewById<TextView>(R.id.status)
        if (s == null) {
            status.text = "Open Solar Glance on your phone and sign in. Readings appear here after the next refresh."
            findViewById<TextView>(R.id.soc).text = ""
            return
        }
        val level = WatchColors.level(s)
        status.text = s.status
        status.setTextColor(if (s.gridOff || s.stale) WatchColors.AMBER else WatchColors.MUTED)
        findViewById<TextView>(R.id.soc).apply { text = s.socText; setTextColor(if (s.stale) WatchColors.MUTED else WatchColors.ON) }
        findViewById<ProgressBar>(R.id.socBar).apply {
            progress = s.socInt
            progressTintList = ColorStateList.valueOf(level)
            progressBackgroundTintList = ColorStateList.valueOf(WatchColors.TRACK)
        }
        findViewById<TextView>(R.id.est).apply {
            text = if (s.stale) "" else s.estLong
            setTextColor(level)
        }
        val r = SpannableStringBuilder()
        fun line(label: String, value: String, color: Int) {
            if (r.isNotEmpty()) r.append("\n")
            val start = r.length
            r.append("● ")
            r.setSpan(ForegroundColorSpan(color), start, r.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            r.append("$label  ").append(value)
        }
        line("Solar", power(s.pvW), WatchColors.SOLAR)
        line("Home", power(s.loadW), WatchColors.HOME)
        line("Grid", power(s.gridW) + when {
            s.gridOff -> " (off)"
            s.importing && kotlin.math.abs(s.gridW) > 50 -> " in"
            s.exporting && kotlin.math.abs(s.gridW) > 50 -> " out"
            else -> ""
        }, WatchColors.GRID)
        findViewById<TextView>(R.id.readings).text = r
        val fc = findViewById<TextView>(R.id.forecast)
        if (s.fcOn && s.fcDays.isNotEmpty()) {
            fc.visibility = android.view.View.VISIBLE
            fc.text = "Solar forecast: " + s.fcDays.indices.joinToString(" · ") { "${s.fcDays[it]} %.0f kWh".format(s.fcKwh.getOrElse(it) { 0f }) }
        } else fc.visibility = android.view.View.GONE
        findViewById<TextView>(R.id.updated).text = (if (s.refreshing) "Refreshing… · " else "") +
            "Updated ${hhmm(s.fetchedAt)}" + if (s.plant.isNotBlank()) " · ${s.plant}" else ""
    }
}
