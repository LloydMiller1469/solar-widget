package com.solarwidget.sunsynk

import android.appwidget.AppWidgetManager
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputLayout
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.content.res.ColorStateList
import android.graphics.Color
import android.transition.AutoTransition
import android.transition.TransitionManager
import com.google.android.material.color.MaterialColors
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var repo: Repository
    private lateinit var nav: LinearLayout
    private var currentTab = 0
    private lateinit var pages: Map<Int, View>
    private lateinit var signIn: View
    private lateinit var history: HistoryPage

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        repo = Repository(this)

        nav = findViewById(R.id.navBar)
        pages = mapOf(
            R.id.navHome to findViewById(R.id.pageHome),
            R.id.navHistory to findViewById(R.id.pageHistory),
            R.id.navWidgets to findViewById(R.id.pageWidgets),
            R.id.navSettings to findViewById(R.id.pageSettings)
        )
        signIn = findViewById(R.id.pageSignIn)
        history = HistoryPage(this, findViewById(R.id.pageHistory))

        pages.keys.forEach { id -> findViewById<View>(id).setOnClickListener { showPage(id) } }
        setUpHome()
        setUpSignIn()
        setUpWidgets()
        setUpSettings()

        // "smokeTest" lets the release check open every tab on an emulator without an account.
        val smokeTest = intent.getBooleanExtra("smokeTest", false)
        if (smokeTest && !prefs.isSignedIn) seedExampleReadings()
        if (prefs.isSignedIn || smokeTest) showPage(R.id.navHome) else showSignIn()
        checkForUpdate()
        handleOpen(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpen(intent)
    }

    /** App shortcuts, the outage notification and the Quick Settings tile open the app here. */
    private fun handleOpen(intent: Intent?) {
        val what = intent?.getStringExtra("open") ?: return
        intent.removeExtra("open")
        if (!prefs.isSignedIn && !intent.getBooleanExtra("smokeTest", false)) return
        when (what) {
            "refresh" -> { showPage(R.id.navHome); refreshHome() }
            "history" -> showPage(R.id.navHistory)
            "battery" -> { showPage(R.id.navHome); nav.post { openDetail(Part.BATTERY) } }
            "forecast" -> { showPage(R.id.navHome); nav.post { openForecast() } }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!prefs.isSignedIn) return
        renderHome()
        renderTodayStats()
        val age = System.currentTimeMillis() - (prefs.snapshot?.fetchedAt ?: 0L)
        if (age > 2 * 60_000L) refreshHome() else { loadTodayStats(); loadForecast() }
    }

    /** Release check only (emulator, no account): example readings so every screen has something to draw. */
    private fun seedExampleReadings() {
        val now = System.currentTimeMillis()
        prefs.snapshot = Snapshot("Example home", 82.0, 3900.0, 390.0, 0.0, 2400.0,
            charging = true, discharging = false, importing = false, exporting = false, pvTodayKwh = 19.3, fetchedAt = now)
        prefs.lastReadingAt = now
        Repository.example = true
        prefs.compareYesterday = true
        prefs.batteryKwhManual = 25.6f
        if (intent.getBooleanExtra("smokeOutage", false)) {
            // A grid outage in the evening: on battery, counting down to the 25% cut-off.
            prefs.snapshot = Snapshot("Example home", 62.0, 0.0, 1300.0, 0.0, -1300.0,
                charging = false, discharging = true, importing = false, exporting = false, pvTodayKwh = 19.3, fetchedAt = now)
            prefs.gridUp = false
            prefs.gridOffSince = now - 95 * 60_000L
            prefs.batteryReserve = 25
            prefs.outageCountdown = true
            renderHome()
            Outage.update(this)
            return
        }
        prefs.avgHomeKw = 0.6f; prefs.maxChargeKw = 5f
        prefs.todayStats = org.json.JSONObject().apply {
            put("date", LocalDate.now().toString()); put("solar", 19.3); put("home", 7.8); put("sun", 94)
        }.toString()
        val xs = FloatArray(160) { it / 12f + 0.5f }
        val solar = FloatArray(xs.size) { i -> val h = xs[i]; if (h in 6f..19f) (4.3f * kotlin.math.sin((h - 6f) / 13f * Math.PI.toFloat())) else 0f }
        val home = FloatArray(xs.size) { i -> 0.4f + if (i % 37 == 0) 1.6f else 0f }
        todayLines = listOf(
            LineChartView.Line("Solar", getColor(R.color.chart_solar), xs, solar, true),
            LineChartView.Line("Home", getColor(R.color.chart_home), xs, home, false))
        // Example forecast: a sunny today and a cloudier tomorrow.
        prefs.fcEnabled = true; prefs.fcSource = FcSource.FORECAST_SOLAR
        prefs.fcLat = -25.75; prefs.fcLon = 28.19; prefs.fcPlace = "Pretoria, South Africa"; prefs.fcKwp = 8.2f
        val zone = java.time.ZoneId.systemDefault()
        val pts = ArrayList<FcPoint>()
        for (day in 0..1) {
            val start = LocalDate.now().plusDays(day.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
            for (q in 1..96) {
                val h = q / 4f
                val sine = kotlin.math.sin((h - 5.9f) / 13.2f * Math.PI.toFloat()).coerceAtLeast(0f)
                var kw = if (h in 5.9f..19.1f) 4.4f * Math.pow(sine.toDouble(), 1.3).toFloat() else 0f
                if (day == 1) kw *= 1f - 0.55f * ((h - 11.5f) / 2f).coerceIn(0f, 1f)
                pts.add(FcPoint(start + q * 15 * 60_000L, kw, kw / 4f))
            }
        }
        prefs.fcCache = SolarForecast(pts, now, FcSource.FORECAST_SOLAR).toJson()
        prefs.fcConfig = Forecasts.config(prefs)
        renderHome()
        renderTodayStats()
    }

    // ---------------- Navigation ----------------

    /** Shows one tab's page and highlights it in the bar. */
    private fun showPage(id: Int) {
        signIn.visibility = View.GONE
        nav.visibility = View.VISIBLE
        pages.forEach { (k, v) -> v.visibility = if (k == id) View.VISIBLE else View.GONE }
        styleBar(id)
        when (id) {
            R.id.navHistory -> history.onShow()
            R.id.navSettings -> renderSettings()
            R.id.navWidgets -> renderWidgetPreviews()
        }
    }

    /** The open tab grows into a filled pill showing its name; the others shrink to icons. */
    private fun styleBar(id: Int) {
        if (currentTab != 0 && currentTab != id) {
            TransitionManager.beginDelayedTransition(nav, AutoTransition().setDuration(180))
        }
        currentTab = id
        val primary = MaterialColors.getColor(nav, androidx.appcompat.R.attr.colorPrimary)
        val onPrimary = MaterialColors.getColor(nav, com.google.android.material.R.attr.colorOnPrimary)
        val muted = MaterialColors.getColor(nav, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val items = mapOf(
            R.id.navHome to (R.id.navHomeIcon to R.id.navHomeLabel),
            R.id.navHistory to (R.id.navHistoryIcon to R.id.navHistoryLabel),
            R.id.navWidgets to (R.id.navWidgetsIcon to R.id.navWidgetsLabel),
            R.id.navSettings to (R.id.navSettingsIcon to R.id.navSettingsLabel)
        )
        items.forEach { (itemId, parts) ->
            val on = itemId == id
            val item = findViewById<LinearLayout>(itemId)
            (item.layoutParams as LinearLayout.LayoutParams).weight = if (on) 1.7f else 1f
            item.requestLayout()
            item.backgroundTintList = ColorStateList.valueOf(if (on) primary else Color.TRANSPARENT)
            item.isSelected = on
            findViewById<ImageView>(parts.first).imageTintList = ColorStateList.valueOf(if (on) onPrimary else muted)
            val label = findViewById<TextView>(parts.second)
            label.setTextColor(onPrimary)
            label.visibility = if (on) View.VISIBLE else View.GONE
        }
    }

    private fun showSignIn() {
        pages.values.forEach { it.visibility = View.GONE }
        nav.visibility = View.GONE
        signIn.visibility = View.VISIBLE
    }

    // ---------------- Home ----------------

    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var flow: FlowView

    private fun setUpHome() {
        swipe = findViewById(R.id.pageHome)
        flow = findViewById(R.id.homeFlow)
        swipe.setOnRefreshListener { refreshHome() }
        findViewById<MaterialButton>(R.id.homeRefresh).setOnClickListener { swipe.isRefreshing = true; refreshHome() }
        findViewById<View>(R.id.homePicker).setOnClickListener { openPicker() }
        flow.onPartTapped = { openDetail(it) }
        findViewById<View>(R.id.homeTodayMore).setOnClickListener { showPage(R.id.navHistory) }
        findViewById<View>(R.id.homeForecastCard).setOnClickListener { openForecast() }
        findViewById<View>(R.id.fcMore).setOnClickListener { openForecast() }
        findViewById<View>(R.id.fcHintSetUp).setOnClickListener {
            showPage(R.id.navSettings)
            findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.fcSwitch).isChecked = true
        }
        findViewById<View>(R.id.fcHintClose).setOnClickListener {
            prefs.fcHintDismissed = true
            renderForecast()
        }
        findViewById<LineChartView>(R.id.homeToday).apply { unit = "kW"; showNow = true }
        findViewById<View>(R.id.homeUpdateButton).setOnClickListener {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(UpdateCheck.DOWNLOAD)))
        }
    }

    /** Shows a card on Home when GitHub has a newer build. */
    private fun checkForUpdate() {
        lifecycleScope.launch {
            val newer = UpdateCheck.newerBuild(this@MainActivity) ?: return@launch
            findViewById<TextView>(R.id.homeUpdateText).text = "Update available: build $newer"
            findViewById<View>(R.id.homeUpdateCard).visibility = View.VISIBLE
        }
    }

    private fun refreshHome() {
        swipe.isRefreshing = true
        lifecycleScope.launch {
            try {
                repo.refresh()
            } catch (e: AuthException) {
                prefs.lastError = "Sign-in failed: ${e.message}"
            } catch (e: Exception) {
                prefs.lastError = e.message ?: "Couldn't reach Sunsynk"
            }
            Widgets.updateAll(this@MainActivity)
            renderHome()
            renderWidgetPreviews()
            loadTodayStats()
            loadForecast()
            swipe.isRefreshing = false
        }
    }

    private fun renderHome() {
        val snap = prefs.snapshot
        findViewById<TextView>(R.id.homeTitle).text = prefs.plantName.ifBlank { "My home" }
        findViewById<TextView>(R.id.homeUpdated).text = if (snap != null) "Updated ${time(snap.fetchedAt)}" else ""
        val err = findViewById<TextView>(R.id.homeError)
        err.visibility = if (prefs.lastError != null) View.VISIBLE else View.GONE
        err.text = prefs.lastError?.let { "⚠ $it" }
        val sentence = findViewById<TextView>(R.id.homeSentence)
        flow.set(snap, prefs.gridUp)
        if (snap == null) {
            sentence.text = "Waiting for the first reading…"
            findViewById<View>(R.id.homeEstimateRow).visibility = View.GONE
            return
        }
        sentence.text = Insights.sentence(snap, prefs.gridUp,
            getColor(R.color.text_solar), getColor(R.color.chart_battery), getColor(R.color.chart_grid))
        findViewById<TextView>(R.id.homeSoc).text = snap.socText
        findViewById<CircularProgressIndicator>(R.id.homeRing)
            .setProgressCompat(if (snap.soc.isNaN()) 0 else snap.soc.roundToInt(), true)
        val est = Insights.cardEstimate(snap, prefs.batteryKwh, ChargeForecast.plan(prefs, snap), prefs.batteryReserve) ?: snap.batteryStatus
        findViewById<TextView>(R.id.homeEstimate).text = est
        findViewById<View>(R.id.homeEstimateRow).visibility = View.VISIBLE
    }

    /** Today's totals under the flow: solar made, home used, share from the sun. */
    private fun loadTodayStats() {
        lifecycleScope.launch {
            try {
                val day = repo.history(HistoryDate(Period.DAY, LocalDate.now()))
                fun total(r: Role) = day.firstOrNull { it.role == r }?.let { val (x, y) = Energy.dayPoints(it); Energy.kwh(x, y) }
                val solar = total(Role.SOLAR)
                val home = total(Role.HOME)
                val grid = total(Role.GRID) ?: total(Role.IMPORT)
                val sun = if (home != null && home > 0 && grid != null) ((1 - grid / home) * 100).coerceIn(0f, 100f).roundToInt() else null
                todayLines = listOfNotNull(
                    day.firstOrNull { it.role == Role.SOLAR }?.let { val (x, y) = Energy.dayPoints(it); LineChartView.Line("Solar", getColor(R.color.chart_solar), x, y, true) },
                    day.firstOrNull { it.role == Role.HOME }?.let { val (x, y) = Energy.dayPoints(it); LineChartView.Line("Home", getColor(R.color.chart_home), x, y, false) }
                ).filter { it.xs.isNotEmpty() }
                if (solar != null || home != null) {
                    prefs.todayStats = org.json.JSONObject().apply {
                        put("date", LocalDate.now().toString())
                        solar?.let { put("solar", it.toDouble()) }
                        home?.let { put("home", it.toDouble()) }
                        sun?.let { put("sun", it) }
                    }.toString()
                }
            } catch (e: Exception) {
                // Keep showing the last totals rather than leaving a gap.
            }
            renderTodayStats()
        }
    }

    /** Today's solar and home curves for the small chart on Home (kept while the app is open). */
    private var todayLines: List<LineChartView.Line> = emptyList()

    private fun renderTodayChart() {
        val card = findViewById<View>(R.id.homeTodayCard)
        if (todayLines.isEmpty()) { card.visibility = View.GONE; return }
        card.visibility = View.VISIBLE
        val lines = todayLines + listOfNotNull(forecastRestOfToday())
        findViewById<LineChartView>(R.id.homeToday).setLines(lines)
        val legend = android.text.SpannableStringBuilder()
        lines.forEach { l ->
            if (legend.isNotEmpty()) legend.append("   ")
            val start = legend.length
            legend.append(if (l.dashed) "┄" else "●")
            legend.setSpan(android.text.style.ForegroundColorSpan(l.color), start, legend.length, 0)
            legend.append(" ").append(l.title)
        }
        findViewById<TextView>(R.id.homeTodayLegend).text = legend
    }

    // ---------------- Solar forecast ----------------

    private fun loadForecast() {
        if (!Forecasts.isSetUp(prefs)) { renderForecast(); return }
        lifecycleScope.launch {
            Forecasts.refresh(this@MainActivity)
            renderForecast()
            renderTodayChart()
            renderForecastSettingsStatus()
        }
    }

    /** Solar so far today (from today's totals), or null if not known yet. */
    private fun solarSoFar(): Float? {
        val j = prefs.todayStats?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return null
        if (j.optString("date") != LocalDate.now().toString() || !j.has("solar")) return null
        return j.optDouble("solar").toFloat()
    }

    /** What today should add up to: actual so far plus the forecast for the rest of the day. */
    private fun todayExpected(f: SolarForecast): Float =
        solarSoFar()?.let { it + f.remainingToday() } ?: f.kwh(LocalDate.now())

    private fun forecastRestOfToday(): LineChartView.Line? {
        val f = Forecasts.cached(prefs) ?: return null
        val now = System.currentTimeMillis()
        val pts = f.dayPoints(LocalDate.now()).filter { it.t > now - 30 * 60_000L }
        if (pts.size < 2 || pts.all { it.kw <= 0f }) return null
        return LineChartView.Line("Forecast", getColor(R.color.chart_solar),
            pts.map { f.hour(it) }.toFloatArray(), pts.map { it.kw }.toFloatArray(), false, dashed = true)
    }

    private fun hhmm(t: java.time.LocalTime) = t.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))

    private fun renderForecast() {
        val card = findViewById<View>(R.id.homeForecastCard)
        val hint = findViewById<View>(R.id.fcHintCard)
        hint.visibility = if (!prefs.fcEnabled && !prefs.fcHintDismissed && prefs.snapshot != null) View.VISIBLE else View.GONE
        val f = Forecasts.cached(prefs)
        if (!prefs.fcEnabled) { card.visibility = View.GONE; return }
        card.visibility = View.VISIBLE
        val status = findViewById<TextView>(R.id.fcStatus)
        val todayV = findViewById<TextView>(R.id.fcTodayValue)
        val tomorrowV = findViewById<TextView>(R.id.fcTomorrowValue)
        val tip = findViewById<View>(R.id.fcTipCard)
        if (f == null) {
            todayV.text = "--"; tomorrowV.text = "--"
            findViewById<TextView>(R.id.fcTodaySub).text = ""
            findViewById<TextView>(R.id.fcTomorrowSub).text = ""
            findViewById<View>(R.id.fcTodayBar).visibility = View.GONE
            tip.visibility = View.GONE
            status.visibility = View.VISIBLE
            status.text = when {
                !Forecasts.isSetUp(prefs) -> "Finish setting up the forecast in Settings."
                prefs.fcError != null -> "⚠ ${prefs.fcError}"
                else -> "Getting the forecast…"
            }
            return
        }
        val today = LocalDate.now(); val tomorrow = today.plusDays(1)
        val expected = todayExpected(f)
        val soFar = solarSoFar()
        todayV.text = "%.0f kWh".format(expected)
        val bar = findViewById<com.google.android.material.progressindicator.LinearProgressIndicator>(R.id.fcTodayBar)
        if (soFar != null && expected > 0f) {
            bar.visibility = View.VISIBLE
            bar.progress = (100 * soFar / expected).roundToInt().coerceIn(0, 100)
            findViewById<TextView>(R.id.fcTodaySub).text = "%.1f kWh so far".format(soFar)
        } else {
            bar.visibility = View.GONE
            findViewById<TextView>(R.id.fcTodaySub).text = "expected"
        }
        val tk = if (f.has(tomorrow)) f.kwh(tomorrow) else null
        tomorrowV.text = tk?.let { "%.0f kWh".format(it) } ?: "--"
        findViewById<TextView>(R.id.fcTomorrowSub).text = when {
            tk == null -> "Not available yet"
            expected <= 0f -> ""
            tk < expected * 0.8f -> "%.0f%% less than today".format((1 - tk / expected) * 100)
            tk > expected * 1.2f -> "%.0f%% more than today".format((tk / expected - 1) * 100)
            else -> "About the same as today"
        }
        findViewById<ImageView>(R.id.fcTomorrowIcon).setImageResource(
            if (tk != null && tk < expected * 0.6f) R.drawable.ic_cloud else R.drawable.ic_sun)

        // A tip when tomorrow is clearly weaker or stronger than today.
        val remaining = f.remainingToday()
        val tipText = when {
            tk != null && tk < expected * 0.75f && remaining >= 1f ->
                f.lastStrong()?.let { "Tomorrow looks weaker. Run heavy appliances like the washing machine or pool pump today, before about ${hhmm(it)}." }
            tk != null && tk > expected * 1.25f ->
                f.bestWindow(tomorrow)?.let { (a, b) -> "Tomorrow looks sunnier. Heavy jobs can wait until tomorrow, ideally ${hhmm(a)} to ${hhmm(b)}." }
            else -> null
        }
        tip.visibility = if (tipText != null) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.fcTip).text = tipText
        val err = prefs.fcError
        status.visibility = if (err != null) View.VISIBLE else View.GONE
        status.text = err?.let { "⚠ $it Showing the forecast from ${time(f.fetchedAt)}." }
        equalHeights(findViewById(R.id.fcTiles))
    }

    /** Makes the cards in a row as tall as the tallest one. */
    private fun equalHeights(row: LinearLayout) {
        val cards = (0 until row.childCount).map { row.getChildAt(it) }.filterIsInstance<MaterialCardView>()
        cards.forEach { it.layoutParams = it.layoutParams.apply { height = LinearLayout.LayoutParams.WRAP_CONTENT } }
        row.post {
            val h = cards.maxOfOrNull { it.height } ?: return@post
            if (h <= 0) return@post
            cards.forEach { c -> if (c.height != h) c.layoutParams = c.layoutParams.apply { height = h } }
        }
    }

    /** Bottom sheet: the next days, and one day hour by hour. */
    private fun openForecast() {
        val f = Forecasts.cached(prefs)
        if (f == null) { showPage(R.id.navSettings); return }
        val dialog = BottomSheetDialog(this)
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_forecast, null)
        dialog.setContentView(v)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        v.findViewById<View>(R.id.fcsClose).setOnClickListener { dialog.dismiss() }
        val chart = v.findViewById<LineChartView>(R.id.fcsChart).apply { unit = "kW" }
        val days = f.days().filter { f.has(it) }
        val today = LocalDate.now()
        fun dayName(d: LocalDate) = when (d) {
            today -> "Today"; today.plusDays(1) -> "Tomorrow"
            else -> d.format(java.time.format.DateTimeFormatter.ofPattern("EEE"))
        }
        fun kwhFor(d: LocalDate) = if (d == today) todayExpected(f) else f.kwh(d)
        fun show(d: LocalDate) {
            val k = kwhFor(d)
            v.findViewById<TextView>(R.id.fcsTitle).text =
                if (d == today) "%.0f kWh expected today".format(k) else "%.0f kWh %s".format(k, dayName(d).lowercase().let { if (d == today.plusDays(1)) it else "on ${dayName(d)}" })
            v.findViewById<TextView>(R.id.fcsChartTitle).text = "${dayName(d)}, hour by hour"
            val pts = f.dayPoints(d)
            val xs = pts.map { f.hour(it) }.toFloatArray()
            val hasRange = pts.any { !it.lo.isNaN() }
            val lines = ArrayList<LineChartView.Line>()
            if (d == today) {
                todayLines.firstOrNull { it.title == "Solar" }?.let { lines.add(it) }
                val now = System.currentTimeMillis()
                val rest = pts.filter { it.t > now - 30 * 60_000L }
                if (rest.size >= 2) lines.add(LineChartView.Line("Forecast", getColor(R.color.chart_solar),
                    rest.map { f.hour(it) }.toFloatArray(), rest.map { it.kw }.toFloatArray(), false, dashed = true,
                    lo = if (hasRange) rest.map { it.lo }.toFloatArray() else null, hi = if (hasRange) rest.map { it.hi }.toFloatArray() else null))
                chart.showNow = true
            } else {
                lines.add(LineChartView.Line("Forecast", getColor(R.color.chart_solar), xs, pts.map { it.kw }.toFloatArray(), true,
                    lo = if (hasRange) pts.map { it.lo }.toFloatArray() else null, hi = if (hasRange) pts.map { it.hi }.toFloatArray() else null))
                chart.showNow = false
            }
            chart.emptyText = "No forecast for this day"
            chart.setLines(lines)
            v.findViewById<TextView>(R.id.fcsLegend).text = listOfNotNull(
                if (d == today && lines.size > 1) "Solid: actual so far · dashed: forecast" else null,
                if (hasRange) "Shaded: likely range" else null).joinToString(" · ")
            val tiles = v.findViewById<LinearLayout>(R.id.fcsTiles)
            tiles.removeAllViews()
            f.bestWindow(d)?.let { (a, b) -> stat(tiles, "Best hours", "${hhmm(a)} to ${hhmm(b)}") }
            // Today: when the battery should be full (or how high it gets), from the forecast.
            val snap = prefs.snapshot
            val plan = if (d == today && snap != null) ChargeForecast.plan(prefs, snap) else null
            val batteryTile: Triple<String, String, String?>? = when {
                d != today || snap == null || snap.soc.isNaN() -> null
                snap.soc >= 99 -> Triple("Battery", "Full", null)
                plan is ChargePlan.FullAt -> Triple("Battery full by", "about ${ChargeForecast.hhmm(plan.at)}", "at normal home use")
                plan is ChargePlan.Peaks -> Triple("Battery today", "Up to ${plan.soc.roundToInt()}%", "around ${ChargeForecast.hhmm(plan.at)}")
                else -> null
            }
            if (batteryTile != null) {
                stat(tiles, batteryTile.first, batteryTile.second)
                batteryTile.third?.let { sub ->
                    tiles.getChildAt(tiles.childCount - 1).findViewById<TextView>(R.id.statSub).apply { text = sub; visibility = View.VISIBLE }
                }
            } else f.peak(d)?.let { p ->
                val at = java.time.Instant.ofEpochMilli(p.t).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                stat(tiles, "Peak", "%.1f kW".format(p.kw))
                (tiles.getChildAt(tiles.childCount - 1).findViewById<TextView>(R.id.statSub)).apply { text = "around ${hhmm(at)}"; visibility = View.VISIBLE }
            }
        }
        // Day cards: name and expected kWh; the selected one is highlighted.
        val row = v.findViewById<LinearLayout>(R.id.fcsDays)
        val dp = resources.displayMetrics.density
        val fill = days.size <= 4
        val cards = ArrayList<MaterialCardView>()
        fun color(attr: Int) = MaterialColors.getColor(row, attr)
        fun select(d: LocalDate) {
            cards.forEachIndexed { i, c ->
                val on = days[i] == d
                c.isSelected = on
                c.setCardBackgroundColor(color(if (on) com.google.android.material.R.attr.colorSecondaryContainer
                    else com.google.android.material.R.attr.colorSurfaceContainer))
                c.strokeWidth = if (on) (2 * dp).toInt() else 0
            }
            show(d)
        }
        days.forEachIndexed { i, d ->
            val card = MaterialCardView(this).apply {
                radius = 16 * dp
                cardElevation = 0f
                strokeColor = color(androidx.appcompat.R.attr.colorPrimary)
                isClickable = true; isFocusable = true
                contentDescription = "${dayName(d)}, %.0f kilowatt hours".format(kwhFor(d))
                setOnClickListener { select(d) }
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
            }
            fun text(t: String, appearance: Int, muted: Boolean) = TextView(this).apply {
                text = t
                setTextAppearance(appearance)
                if (muted) setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
                gravity = android.view.Gravity.CENTER
                maxLines = 1
            }
            box.addView(text(dayName(d), com.google.android.material.R.style.TextAppearance_Material3_LabelLarge, true))
            box.addView(text("%.0f".format(kwhFor(d)), com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall, false))
            box.addView(text("kWh", com.google.android.material.R.style.TextAppearance_Material3_BodySmall, true))
            card.addView(box)
            val lp = if (fill) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                     else LinearLayout.LayoutParams((84 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            if (i < days.lastIndex) lp.marginEnd = (8 * dp).toInt()
            row.addView(card, lp)
            cards.add(card)
        }
        // Fill the width when there are only a few days.
        if (fill) row.layoutParams = row.layoutParams.apply { width = android.view.ViewGroup.LayoutParams.MATCH_PARENT }
        val start = if (days.contains(today.plusDays(1))) today.plusDays(1) else days.firstOrNull() ?: today
        if (days.isNotEmpty()) select(start) else show(start)
        v.findViewById<TextView>(R.id.fcsFooter).text = when (f.source) {
            FcSource.FORECAST_SOLAR -> "Forecast from Forecast.Solar, updated ${time(f.fetchedAt)}. For %.1f kW of panels facing %s at %d°."
                .format(prefs.fcKwp, prefs.fcFacing.label.lowercase(), prefs.fcTilt)
            FcSource.SOLCAST -> "Forecast from Solcast for your rooftop site, updated ${time(f.fetchedAt)}."
        }
        dialog.show()
    }

    private fun renderTodayStats() {
        renderTodayChart()
        renderForecast()
        val box = findViewById<LinearLayout>(R.id.homeStats)
        val j = prefs.todayStats?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
        box.removeAllViews()
        if (j == null || j.optString("date") != LocalDate.now().toString()) return
        if (j.has("solar")) stat(box, "Solar today", "%.1f kWh".format(j.optDouble("solar")))
        if (j.has("home")) stat(box, "Home today", "%.1f kWh".format(j.optDouble("home")))
        if (j.has("sun")) stat(box, "From the sun", "${j.optInt("sun")}%", j.optInt("sun"))
    }

    private fun stat(box: LinearLayout, label: String, value: String, bar: Int? = null) {
        val v = LayoutInflater.from(this).inflate(R.layout.item_stat, box, false)
        v.findViewById<TextView>(R.id.statLabel).text = label
        v.findViewById<TextView>(R.id.statValue).text = value
        if (bar != null) v.findViewById<com.google.android.material.progressindicator.LinearProgressIndicator>(R.id.statBar).apply {
            progress = bar.coerceIn(0, 100); visibility = View.VISIBLE
        }
        val lp = v.layoutParams as LinearLayout.LayoutParams
        if (box.childCount > 0) lp.marginStart = (8 * resources.displayMetrics.density).toInt()
        box.addView(v, lp)
    }

    /** Bottom sheet with more about solar, battery, grid or home. */
    private fun openDetail(part: Part) {
        val dialog = BottomSheetDialog(this)
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_detail, null)
        dialog.setContentView(v)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        v.findViewById<View>(R.id.detClose).setOnClickListener { dialog.dismiss() }

        val (icon, bgAttr, fgAttr) = when (part) {
            Part.SOLAR -> Triple(R.drawable.ic_sun, com.google.android.material.R.attr.colorTertiaryContainer, com.google.android.material.R.attr.colorOnTertiaryContainer)
            Part.BATTERY -> Triple(R.drawable.ic_battery, com.google.android.material.R.attr.colorPrimaryContainer, com.google.android.material.R.attr.colorOnPrimaryContainer)
            Part.GRID -> Triple(R.drawable.ic_grid, com.google.android.material.R.attr.colorSurfaceContainerHighest, com.google.android.material.R.attr.colorOnSurfaceVariant)
            Part.HOME -> Triple(R.drawable.ic_home, com.google.android.material.R.attr.colorSecondaryContainer, com.google.android.material.R.attr.colorOnSecondaryContainer)
        }
        v.findViewById<View>(R.id.detIconBg).backgroundTintList = ColorStateList.valueOf(MaterialColors.getColor(v, bgAttr))
        v.findViewById<ImageView>(R.id.detIcon).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(MaterialColors.getColor(v, fgAttr))
        }
        v.findViewById<TextView>(R.id.detTitle).text = part.title

        // Header from the latest reading, straight away
        val s = prefs.snapshot
        val value = v.findViewById<TextView>(R.id.detValue)
        val sub = v.findViewById<TextView>(R.id.detSub)
        fun showSub(t: String?) { sub.text = t; sub.visibility = if (t.isNullOrBlank()) View.GONE else View.VISIBLE }
        val cloud = prefs.cloud()
        when (part) {
            Part.SOLAR -> value.text = s?.let { "${Snapshot.power(it.pvW)} now" } ?: "--"
            Part.BATTERY -> {
                value.text = s?.let { "${it.socText} · " + when { it.charging -> "charging"; it.discharging -> "discharging"; else -> "idle" } } ?: "--"
                showSub(s?.let { Insights.estimate(it, prefs.batteryKwh, ChargeForecast.plan(prefs, it), prefs.batteryReserve)?.let { e -> "$e (${Snapshot.power(it.battW)})" } })
            }
            Part.GRID -> {
                val up = prefs.gridUp
                value.text = when {
                    up == false -> "Off"
                    s == null -> "--"
                    s.importing -> "Buying ${Snapshot.power(s.gridW)}"
                    s.exporting -> "Selling ${Snapshot.power(s.gridW)}"
                    else -> if (up == true) "On · idle" else "Idle"
                }
                showSub(when (up) {
                    false -> "Grid power is off" + (if (prefs.gridOffSince > 0) " since ${time(prefs.gridOffSince)}" else "") + "."
                    true -> "Grid power is on."
                    null -> null
                })
            }
            Part.HOME -> value.text = s?.let { "${Snapshot.power(it.loadW)} now" } ?: "--"
        }

        // Grid: last outage, tracked by the app
        if (part == Part.GRID) {
            val note = v.findViewById<TextView>(R.id.detNote)
            note.visibility = View.VISIBLE
            note.text = when {
                !cloud.supportsGridStatus -> "Grid on/off status isn't available from Deye Cloud."
                prefs.lastOutageStart > 0 -> {
                    val start = prefs.lastOutageStart; val end = prefs.lastOutageEnd
                    val day = java.time.Instant.ofEpochMilli(start).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                    val dayText = when (day) {
                        LocalDate.now() -> "Today"
                        LocalDate.now().minusDays(1) -> "Yesterday"
                        else -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM"))
                    }
                    "Last outage: $dayText, ${time(start)} to ${time(end)} (${Insights.duration((end - start) / 3_600_000.0)})"
                }
                else -> "No outages recorded yet. The app keeps track of them from now on."
            }
        }

        dialog.show()
        lifecycleScope.launch {
            val details = try { repo.details(part) } catch (e: Exception) { Details() }
            val day = try { repo.history(HistoryDate(Period.DAY, LocalDate.now())) } catch (e: Exception) { emptyList() }
            v.findViewById<View>(R.id.detLoading).visibility = View.GONE

            // Panel strings (solar)
            val box = v.findViewById<LinearLayout>(R.id.detStrings)
            val total = details.strings.sumOf { it.watts.toDouble() }.toFloat().coerceAtLeast(1f)
            for (st in details.strings) {
                val row = LayoutInflater.from(this@MainActivity).inflate(R.layout.item_string, box, false)
                row.findViewById<TextView>(R.id.strName).text = st.name
                row.findViewById<TextView>(R.id.strWatts).text = Snapshot.power(st.watts.toDouble())
                row.findViewById<com.google.android.material.progressindicator.LinearProgressIndicator>(R.id.strShare)
                    .setProgressCompat((st.watts / total * 100).roundToInt(), false)
                row.findViewById<TextView>(R.id.strVa).text = "%.0f V · %.1f A".format(st.volts, st.amps)
                box.addView(row)
            }

            // Tiles: the cloud's details plus a few worked out from today's chart
            val rows = ArrayList(details.rows)
            fun peak(role: Role): DetailRow? {
                val series = day.firstOrNull { it.role == role } ?: return null
                val (xs, ys) = Energy.dayPoints(series)
                val i = ys.indices.maxByOrNull { ys[it] } ?: return null
                if (ys[i] <= 0f) return null
                val h = xs[i]
                return DetailRow("Peak today", "%.1f kW".format(ys[i]), "at %02d:%02d".format(h.toInt(), ((h % 1) * 60).toInt() / 5 * 5))
            }
            when (part) {
                Part.SOLAR -> peak(Role.SOLAR)?.let { rows.add(it) }
                Part.HOME -> peak(Role.HOME)?.let { rows.add(it) }
                Part.BATTERY -> {
                    if (prefs.batteryKwh > 0f) rows.add(DetailRow("Size", "%.1f kWh".format(prefs.batteryKwh),
                        if (prefs.batteryKwhManual > 0f) "entered in Settings" else "from your inverter"))
                    prefs.snapshot?.let { ChargeForecast.plan(prefs, it) }?.let {
                        rows.add(DetailRow("Time estimate", "With forecast", "solar forecast and your usual home use (%.1f kW)".format(prefs.avgHomeKw)))
                    }
                }
                Part.GRID -> {}
            }
            val grid = v.findViewById<LinearLayout>(R.id.detRows)
            rows.chunked(2).forEach { pair ->
                val line = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.topMargin = (8 * resources.displayMetrics.density).toInt()
                pair.forEachIndexed { i, r ->
                    val t = LayoutInflater.from(this@MainActivity).inflate(R.layout.item_stat, line, false)
                    t.findViewById<TextView>(R.id.statLabel).text = r.label
                    t.findViewById<TextView>(R.id.statValue).text = r.value
                    if (r.sub.isNotBlank()) t.findViewById<TextView>(R.id.statSub).apply { text = r.sub; visibility = View.VISIBLE }
                    val tl = t.layoutParams as LinearLayout.LayoutParams
                    if (i > 0) tl.marginStart = (8 * resources.displayMetrics.density).toInt()
                    line.addView(t, tl)
                }
                if (pair.size == 1) line.addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 0, 1f).apply {
                    marginStart = (8 * resources.displayMetrics.density).toInt()
                })
                grid.addView(line, lp)
            }
            if (rows.isEmpty() && details.strings.isEmpty() && part != Part.GRID) {
                val note = v.findViewById<TextView>(R.id.detNote)
                note.text = "No extra details are available for this system right now."
                note.visibility = View.VISIBLE
            }

            // Today's chart for this part
            val role = when (part) { Part.SOLAR -> Role.SOLAR; Part.BATTERY -> Role.SOC; Part.GRID -> Role.GRID; Part.HOME -> Role.HOME }
            val series = day.firstOrNull { it.role == role }
                ?: if (part == Part.GRID) day.firstOrNull { it.role == Role.IMPORT } else null
            if (series != null) {
                val (xs, ys) = Energy.dayPoints(series)
                val chart = v.findViewById<LineChartView>(R.id.detChart)
                chart.showNow = true
                if (part == Part.BATTERY) {
                    chart.percent = true
                    // Same as History: a dashed estimate for the rest of today and a line at the cut-off level.
                    val (lines, est) = ChargeForecast.batteryLines(prefs, xs, ys,
                        MaterialColors.getColor(chart, androidx.appcompat.R.attr.colorPrimary),
                        MaterialColors.getColor(chart, com.google.android.material.R.attr.colorOutline))
                    chart.setLines(lines, 0f to 100f)
                    v.findViewById<TextView>(R.id.detChartNote).apply {
                        text = est?.let { "┄ $it" }
                        visibility = if (est != null) View.VISIBLE else View.GONE
                    }
                    v.findViewById<TextView>(R.id.detChartTitle).text = "Battery level today"
                    v.findViewById<TextView>(R.id.detChartRight).text = if (ys.isNotEmpty()) "${ys.last().roundToInt()}% now" else ""
                } else {
                    chart.unit = "kW"
                    chart.setLines(listOf(LineChartView.Line(part.title, getColor(series.role.colorRes), xs, ys, true)))
                    v.findViewById<TextView>(R.id.detChartTitle).text = "Today"
                    v.findViewById<TextView>(R.id.detChartRight).text = "kW · touch for values"
                }
                v.findViewById<View>(R.id.detChartCard).visibility = View.VISIBLE
            }
        }
    }

    /** Bottom sheet listing the systems on the account. */
    private fun openPicker() {
        val dialog = BottomSheetDialog(this)
        val sheet = LayoutInflater.from(this).inflate(R.layout.sheet_systems, null) as LinearLayout
        val hint = sheet.findViewById<TextView>(R.id.sheetHint)
        dialog.setContentView(sheet)
        dialog.show()
        hint.text = "Loading your systems…"
        lifecycleScope.launch {
            try {
                val plants = repo.plants()
                hint.text = "From your Sunsynk account. The widgets show the system you pick here."
                for (p in plants) {
                    val row = LayoutInflater.from(this@MainActivity).inflate(R.layout.item_system, sheet, false) as MaterialCardView
                    val selected = p.id == prefs.plantId
                    row.findViewById<TextView>(R.id.sysName).text = p.name
                    row.findViewById<TextView>(R.id.sysInfo).text = p.info.ifBlank { "Sunsynk system" }
                    row.findViewById<View>(R.id.sysCheck).visibility = if (selected) View.VISIBLE else View.INVISIBLE
                    row.setCardBackgroundColor(MaterialColors.getColor(row,
                        if (selected) com.google.android.material.R.attr.colorSecondaryContainer
                        else com.google.android.material.R.attr.colorSurfaceContainerLow))
                    row.setOnClickListener {
                        dialog.dismiss()
                        if (!selected) {
                            repo.select(p)
                            history.reset()
                            Widgets.updateAll(this@MainActivity)
                            renderHome()
                            refreshHome()
                        }
                    }
                    sheet.addView(row)
                }
            } catch (e: Exception) {
                hint.text = "Couldn't load your systems: ${e.message ?: "no connection"}"
            }
        }
    }

    // ---------------- Sign in ----------------

    private fun setUpSignIn() {
        val email = findViewById<TextInputEditText>(R.id.signEmail)
        val pass = findViewById<TextInputEditText>(R.id.signPassword)
        val server = findViewById<MaterialButtonToggleGroup>(R.id.signServer)
        val button = findViewById<MaterialButton>(R.id.signIn)
        val status = findViewById<TextView>(R.id.signStatus)
        val deyeBox = findViewById<View>(R.id.signDeyeBox)
        val region = findViewById<MaterialButtonToggleGroup>(R.id.signRegion)
        val appId = findViewById<TextInputEditText>(R.id.signAppId)
        val appSecret = findViewById<TextInputEditText>(R.id.signAppSecret)
        email.setText(prefs.username)
        appId.setText(prefs.deyeAppId)
        server.check(when (prefs.server) { Server.INTELESS -> R.id.signInteless; Server.DEYE -> R.id.signDeye; else -> R.id.signSunsynk })
        region.check(when (prefs.deyeRegion) { DeyeRegion.US -> R.id.regionUs; DeyeRegion.APAC -> R.id.regionApac; else -> R.id.regionEu })
        deyeBox.visibility = if (prefs.server == Server.DEYE) View.VISIBLE else View.GONE
        server.addOnButtonCheckedListener { _, id, checked ->
            if (checked) deyeBox.visibility = if (id == R.id.signDeye) View.VISIBLE else View.GONE
        }
        findViewById<View>(R.id.signDeyeSite).setOnClickListener {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://developer.deyecloud.com/app")))
        }

        button.setOnClickListener {
            val user = email.text?.toString()?.trim().orEmpty()
            val pw = pass.text?.toString().orEmpty()
            if (user.isBlank() || pw.isBlank()) {
                status.text = "Enter your Sunsynk email and password."
                status.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val chosen = when (server.checkedButtonId) {
                R.id.signInteless -> Server.INTELESS
                R.id.signDeye -> Server.DEYE
                else -> Server.SUNSYNK
            }
            if (chosen == Server.DEYE && (appId.text.isNullOrBlank() || appSecret.text.isNullOrBlank())) {
                status.text = "Enter your Deye App ID and App Secret. The box above explains where to get them."
                status.visibility = View.VISIBLE
                return@setOnClickListener
            }
            prefs.username = user
            prefs.password = pw
            prefs.server = chosen
            if (chosen == Server.DEYE) {
                prefs.deyeAppId = appId.text.toString().trim()
                prefs.deyeAppSecret = appSecret.text.toString().trim()
                prefs.deyeRegion = when (region.checkedButtonId) { R.id.regionUs -> DeyeRegion.US; R.id.regionApac -> DeyeRegion.APAC; else -> DeyeRegion.EU }
            }
            prefs.clearSystem()
            prefs.token = null; prefs.plantId = 0L; prefs.plantName = ""
            button.isEnabled = false
            button.text = "Signing in…"
            status.visibility = View.GONE
            lifecycleScope.launch {
                try {
                    repo.refresh()
                    pass.setText("")
                    appSecret.setText("")
                    Scheduler.schedulePeriodic(this@MainActivity, replace = true)
                    Widgets.updateAll(this@MainActivity)
                    history.reset()
                    showPage(R.id.navHome)
                    renderHome()
                    loadTodayStats()
                } catch (e: Exception) {
                    prefs.password = null
                    status.text = if (e is AuthException) "Sign-in failed: ${e.message}" else (e.message ?: "Couldn't reach Sunsynk")
                    status.visibility = View.VISIBLE
                } finally {
                    button.isEnabled = true
                    button.text = "Sign in"
                }
            }
        }
    }

    // ---------------- Widgets ----------------

    private fun setUpWidgets() {
        val list = findViewById<LinearLayout>(R.id.widgetsList)
        val items = listOf(
            Triple(WidgetKind.CLASSIC, "Classic", "4 × 2 · battery, solar, home and grid"),
            Triple(WidgetKind.RING, "Battery ring", "4 × 2 · battery ring with readings"),
            Triple(WidgetKind.FLOW, "Energy flow", "4 × 3 · where power is flowing"),
            Triple(WidgetKind.BIG, "Big battery", "2 × 2 · big battery percentage"),
            Triple(WidgetKind.STRIP, "Strip", "2 × 1 · battery and solar"),
            Triple(WidgetKind.DOT, "Battery dot", "1 × 1 · just the battery")
        )
        val manager = AppWidgetManager.getInstance(this)

        // Colour choice, shared with Settings
        val chips = findViewById<com.google.android.material.chip.ChipGroup>(R.id.widgetsTheme)
        val themes = listOf(WidgetTheme.DYNAMIC to "Dynamic", WidgetTheme.AUTO to "Match phone",
            WidgetTheme.LIGHT to "Light", WidgetTheme.DARK to "Dark")
        for ((theme, label) in themes) {
            if (theme == WidgetTheme.DYNAMIC && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) continue
            val chip = com.google.android.material.chip.Chip(this).apply {
                setChipDrawable(com.google.android.material.chip.ChipDrawable.createFromAttributes(
                    this@MainActivity, null, 0, com.google.android.material.R.style.Widget_Material3_Chip_Filter))
                id = View.generateViewId()
                text = label
                isCheckable = true
                isCheckedIconVisible = true
                tag = theme
                setOnClickListener {
                    if (prefs.widgetTheme != theme) {
                        prefs.widgetTheme = theme
                        Widgets.updateAll(this@MainActivity)
                        renderWidgetPreviews()
                    }
                }
            }
            chips.addView(chip)
        }

        for ((kind, name, desc) in items) {
            val v = LayoutInflater.from(this).inflate(R.layout.item_widget, list, false)
            v.findViewById<TextView>(R.id.wName).text = name
            v.findViewById<TextView>(R.id.wDesc).text = desc
            v.tag = kind
            v.findViewById<MaterialButton>(R.id.wAdd).setOnClickListener {
                if (manager.isRequestPinAppWidgetSupported) {
                    manager.requestPinAppWidget(ComponentName(this, kind.provider), null, null)
                } else {
                    Toast.makeText(this, "Long-press your home screen, then Widgets → Solar Widget", Toast.LENGTH_LONG).show()
                }
            }
            list.addView(v)
        }
        renderWidgetPreviews()
    }

    /** Natural size of each widget in dp, used to scale its preview to fit the card. */
    private val previewSize = mapOf(
        WidgetKind.CLASSIC to (320 to 150), WidgetKind.RING to (320 to 150), WidgetKind.FLOW to (300 to 224),
        WidgetKind.BIG to (160 to 160), WidgetKind.STRIP to (190 to 66), WidgetKind.DOT to (72 to 72)
    )

    /** Draws every widget preview with the real widget layout, current readings and colours. */
    private fun renderWidgetPreviews() {
        val list = findViewById<LinearLayout>(R.id.widgetsList) ?: return
        val chips = findViewById<com.google.android.material.chip.ChipGroup>(R.id.widgetsTheme)
        for (i in 0 until chips.childCount) {
            val c = chips.getChildAt(i) as com.google.android.material.chip.Chip
            c.isChecked = c.tag == prefs.widgetTheme
        }
        val d = resources.displayMetrics.density
        val areaW = resources.displayMetrics.widthPixels / d - 40 - 20 - 16
        val areaH = 156 - 16
        val wall = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                MaterialColors.getColor(list, com.google.android.material.R.attr.colorPrimaryContainer),
                MaterialColors.getColor(list, com.google.android.material.R.attr.colorTertiaryContainer)
            )
        ).apply { cornerRadius = 18 * d }
        for (i in 0 until list.childCount) {
            val card = list.getChildAt(i)
            val kind = card.tag as? WidgetKind ?: continue
            val area = card.findViewById<android.widget.FrameLayout>(R.id.wPreview)
            area.removeAllViews()
            area.background = wall.constantState?.newDrawable()?.mutate()
            val (w, h) = previewSize.getValue(kind)
            val k = minOf(1f, areaW / w, areaH.toFloat() / h)
            val holder = android.widget.FrameLayout(this)
            try {
                // The application context inflates plain views, as a launcher would (the activity
                // would swap in AppCompat views, which refuse some widget calls).
                holder.addView(Widgets.build(this, kind).apply(applicationContext, holder))
            } catch (e: Exception) {
                android.util.Log.w("WidgetPreview", "Couldn't draw the ${kind.name} preview", e)
                continue  // a preview that can't be drawn is simply left out
            }
            holder.scaleX = k; holder.scaleY = k
            // Cover the preview so taps don't trigger the widget's own buttons.
            holder.addView(View(this).apply { isClickable = true },
                android.widget.FrameLayout.LayoutParams(-1, -1))
            area.addView(holder, android.widget.FrameLayout.LayoutParams((w * d).toInt(), (h * d).toInt(),
                android.view.Gravity.CENTER))
        }
    }

    // ---------------- Settings ----------------

    private val themeCards by lazy {
        mapOf(
            WidgetTheme.DYNAMIC to findViewById<MaterialCardView>(R.id.tDynamic),
            WidgetTheme.AUTO to findViewById(R.id.tAuto),
            WidgetTheme.LIGHT to findViewById(R.id.tLight),
            WidgetTheme.DARK to findViewById(R.id.tDark)
        )
    }

    private var binding = false
    private var pendingSwitch: com.google.android.material.materialswitch.MaterialSwitch? = null
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            pendingSwitch?.isChecked = false
            Toast.makeText(this, "Allow notifications for Solar Widget to get alerts", Toast.LENGTH_LONG).show()
        }
        pendingSwitch = null
    }

    private val alertSwitches by lazy {
        listOf(
            Triple(R.id.aLow, { prefs.alertLow }, { v: Boolean -> prefs.alertLow = v }),
            Triple(R.id.aGridOff, { prefs.alertGridOff }, { v: Boolean -> prefs.alertGridOff = v }),
            Triple(R.id.aGridBack, { prefs.alertGridBack }, { v: Boolean -> prefs.alertGridBack = v }),
            Triple(R.id.aOutage, { prefs.outageCountdown }, { v: Boolean -> prefs.outageCountdown = v; Outage.update(this) }),
            Triple(R.id.aOffline, { prefs.alertOffline }, { v: Boolean -> prefs.alertOffline = v }),
            Triple(R.id.aSummary, { prefs.alertSummary }, { v: Boolean -> prefs.alertSummary = v })
        )
    }

    private fun setUpSettings() {
        findViewById<MaterialButton>(R.id.setSignOut).setOnClickListener {
            prefs.clear()
            Scheduler.cancelAll(this)
            Widgets.updateAll(this)
            history.reset()
            showSignIn()
        }
        val interval = findViewById<MaterialButtonToggleGroup>(R.id.setInterval)
        interval.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val minutes = when (id) { R.id.i30 -> 30; R.id.i60 -> 60; else -> 15 }
            if (minutes != prefs.intervalMinutes) {
                prefs.intervalMinutes = minutes
                Scheduler.schedulePeriodic(this, replace = true)
            }
        }
        themeCards.forEach { (theme, card) ->
            card.setOnClickListener {
                prefs.widgetTheme = theme
                Widgets.updateAll(this)
                renderSettings()
                renderWidgetPreviews()
            }
        }

        // Alerts
        for ((id, _, set) in alertSwitches) {
            val sw = findViewById<com.google.android.material.materialswitch.MaterialSwitch>(id)
            sw.setOnCheckedChangeListener { _, on ->
                if (binding) return@setOnCheckedChangeListener
                set(on)
                if (id == R.id.aLow) findViewById<View>(R.id.aLowLevelRow).visibility = if (on) View.VISIBLE else View.GONE
                if (on && Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    pendingSwitch = sw
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        val slider = findViewById<Slider>(R.id.aLowLevel)
        val level = findViewById<TextView>(R.id.aLowLevelText)
        slider.addOnChangeListener { _, v, _ ->
            level.text = "${v.toInt()}%"
            if (!binding) { prefs.alertLowLevel = v.toInt(); prefs.lowSent = false }
        }

        // Battery size: blank means "use Sunsynk's figure"
        val battery = findViewById<TextInputEditText>(R.id.setBattery)
        fun saveBattery() {
            val v = battery.text?.toString()?.replace(',', '.')?.toFloatOrNull()
            prefs.batteryKwhManual = if (v != null && v in 0.5f..500f) v else 0f
            renderSettings()
            renderHome()
        }
        battery.setOnFocusChangeListener { _, has -> if (!has) saveBattery() }
        battery.setOnEditorActionListener { v, _, _ -> saveBattery(); v.clearFocus(); false }

        // The level the inverter stops at: "time left" counts down to it
        findViewById<Slider>(R.id.setReserve).addOnChangeListener { _, v, _ ->
            findViewById<TextView>(R.id.setReserveText).text = "${v.toInt()}%"
            if (!binding) { prefs.batteryReserve = v.toInt(); renderHome(); Widgets.updateAll(this) }
        }

        setUpForecastSettings()

        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        findViewById<TextView>(R.id.setAbout).text =
            "Version $version · Unofficial app, not affiliated with Sunsynk. Your password is stored encrypted on this phone and only sent to Sunsynk."
    }

    private fun renderSettings() {
        binding = true
        findViewById<TextView>(R.id.setEmail).text = prefs.username
        findViewById<TextView>(R.id.setServer).text = prefs.server.label
        findViewById<MaterialButtonToggleGroup>(R.id.setInterval).check(
            when (prefs.intervalMinutes) { 30 -> R.id.i30; 60 -> R.id.i60; else -> R.id.i15 }
        )
        val current = prefs.widgetTheme
        themeCards.forEach { (theme, card) ->
            card.isChecked = theme == current
            card.strokeWidth = ((if (theme == current) 2 else 1) * resources.displayMetrics.density).toInt()
            card.setStrokeColor(ColorStateList.valueOf(MaterialColors.getColor(card,
                if (theme == current) androidx.appcompat.R.attr.colorPrimary
                else com.google.android.material.R.attr.colorOutlineVariant)))
        }
        for ((id, get, _) in alertSwitches) {
            findViewById<com.google.android.material.materialswitch.MaterialSwitch>(id).isChecked = get()
        }
        findViewById<View>(R.id.aLowLevelRow).visibility = if (prefs.alertLow) View.VISIBLE else View.GONE
        val canGrid = prefs.cloud().supportsGridStatus
        for (id in listOf(R.id.aGridOff, R.id.aGridBack)) {
            val sw = findViewById<com.google.android.material.materialswitch.MaterialSwitch>(id)
            sw.isEnabled = canGrid
            if (!canGrid) sw.isChecked = false
        }
        findViewById<TextView>(R.id.aGridNote).visibility = if (canGrid) View.GONE else View.VISIBLE
        findViewById<Slider>(R.id.aLowLevel).value = prefs.alertLowLevel.toFloat().coerceIn(10f, 60f)
        findViewById<TextView>(R.id.aLowLevelText).text = "${prefs.alertLowLevel}%"
        val battery = findViewById<TextInputEditText>(R.id.setBattery)
        if (!battery.hasFocus()) battery.setText(if (prefs.batteryKwhManual > 0) "%.1f".format(prefs.batteryKwhManual) else "")
        findViewById<TextInputLayout>(R.id.setBatteryLayout).helperText = when {
            prefs.batteryKwhManual > 0 -> "All batteries together, for example 2 × 5.1 = 10.2"
            prefs.batteryKwhAuto > 0 -> "Blank uses Sunsynk's figure: %.1f kWh".format(prefs.batteryKwhAuto)
            prefs.server == Server.DEYE -> "Deye Cloud doesn't report battery size; enter yours for time estimates"
            else -> "Sunsynk didn't report one; enter yours for time estimates"
        }
        findViewById<Slider>(R.id.setReserve).value = (prefs.batteryReserve / 5 * 5).toFloat().coerceIn(0f, 60f)
        findViewById<TextView>(R.id.setReserveText).text = "${prefs.batteryReserve}%"
        renderForecastSettings()
        binding = false
    }

    // ---------------- Solar forecast settings ----------------

    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) useMyLocation() else Toast.makeText(this, "Type your town instead", Toast.LENGTH_LONG).show()
    }

    private fun setUpForecastSettings() {
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.fcSwitch).setOnCheckedChangeListener { _, on ->
            if (binding) return@setOnCheckedChangeListener
            prefs.fcEnabled = on
            if (on) prefs.fcHintDismissed = true
            renderForecastSettings(); forecastChanged()
        }
        findViewById<MaterialButtonToggleGroup>(R.id.fcSourceGroup).addOnButtonCheckedListener { _, id, checked ->
            if (binding || !checked) return@addOnButtonCheckedListener
            prefs.fcSource = if (id == R.id.fcSrcSolcast) FcSource.SOLCAST else FcSource.FORECAST_SOLAR
            renderForecastSettings(); forecastChanged()
        }
        findViewById<View>(R.id.fcLocationBtn).setOnClickListener { askLocation() }
        findViewById<View>(R.id.fcFacingBtn).setOnClickListener {
            val all = Facing.entries
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Which way do your panels face?")
                .setSingleChoiceItems(all.map { it.label }.toTypedArray(), all.indexOf(prefs.fcFacing)) { d, i ->
                    prefs.fcFacing = all[i]; d.dismiss(); renderForecastSettings(); forecastChanged()
                }
                .setNegativeButton("Cancel", null).show()
        }
        val tilt = findViewById<Slider>(R.id.fcTilt)
        tilt.addOnChangeListener { _, v, _ -> findViewById<TextView>(R.id.fcTiltText).text = "${v.toInt()}°" }
        tilt.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) { prefs.fcTilt = slider.value.toInt(); forecastChanged() }
        })
        fun saveText(edit: TextInputEditText, save: (String) -> Unit) {
            edit.setOnFocusChangeListener { _, has -> if (!has) { save(edit.text?.toString().orEmpty().trim()); forecastChanged() } }
            edit.setOnEditorActionListener { e, _, _ -> e.clearFocus(); false }
        }
        saveText(findViewById(R.id.fcKwp)) { t ->
            val v = t.replace(',', '.').toFloatOrNull()
            prefs.fcKwp = if (v != null && v in 0.1f..1000f) v else 0f
        }
        saveText(findViewById(R.id.fcKey)) { prefs.solcastKey = it }
        saveText(findViewById(R.id.fcSite)) { prefs.solcastSite = it }
    }

    /** Settings changed: fetch a new forecast straight away. */
    private fun forecastChanged() {
        renderForecastSettingsStatus()
        renderForecast()
        if (!Forecasts.isSetUp(prefs)) return
        lifecycleScope.launch {
            findViewById<TextView>(R.id.fcSettingsStatus).text = "Getting the forecast…"
            Forecasts.refresh(this@MainActivity, force = true)
            renderForecastSettingsStatus(); renderForecast(); renderTodayChart()
        }
    }

    private fun renderForecastSettings() {
        val wasBinding = binding
        binding = true
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.fcSwitch).isChecked = prefs.fcEnabled
        findViewById<View>(R.id.fcOptions).visibility = if (prefs.fcEnabled) View.VISIBLE else View.GONE
        val solcast = prefs.fcSource == FcSource.SOLCAST
        findViewById<MaterialButtonToggleGroup>(R.id.fcSourceGroup).check(if (solcast) R.id.fcSrcSolcast else R.id.fcSrcFs)
        findViewById<View>(R.id.fcFsGroup).visibility = if (solcast) View.GONE else View.VISIBLE
        findViewById<View>(R.id.fcSolcastGroup).visibility = if (solcast) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.fcSourceNote).text = if (solcast)
            "Solcast is often more accurate. Make a free home account at toolkit.solcast.com.au, add your roof there, then copy your API key and the rooftop site ID here. The free plan allows 10 updates a day, so the app checks every 3 hours."
            else "Forecast.Solar needs no account. It covers today and tomorrow and updates hourly."
        findViewById<TextView>(R.id.fcLocationText).text = when {
            prefs.fcLat.isNaN() -> "Not set"
            prefs.fcPlace.isNotBlank() -> prefs.fcPlace
            else -> "%.2f, %.2f".format(prefs.fcLat, prefs.fcLon)
        }
        findViewById<TextView>(R.id.fcFacingText).text = prefs.fcFacing.label +
            if (prefs.fcFacing == Facing.N) " (most roofs in South Africa)" else ""
        val tilt = findViewById<Slider>(R.id.fcTilt)
        tilt.value = (prefs.fcTilt / 5 * 5).toFloat().coerceIn(0f, 60f)
        findViewById<TextView>(R.id.fcTiltText).text = "${prefs.fcTilt}°"
        val kwp = findViewById<TextInputEditText>(R.id.fcKwp)
        if (!kwp.hasFocus()) kwp.setText(if (prefs.fcKwp > 0) "%.1f".format(prefs.fcKwp) else "")
        val key = findViewById<TextInputEditText>(R.id.fcKey)
        if (!key.hasFocus()) key.setText(prefs.solcastKey)
        val site = findViewById<TextInputEditText>(R.id.fcSite)
        if (!site.hasFocus()) site.setText(prefs.solcastSite)
        renderForecastSettingsStatus()
        binding = wasBinding
    }

    private fun renderForecastSettingsStatus() {
        val t = findViewById<TextView>(R.id.fcSettingsStatus)
        val f = Forecasts.cached(prefs)
        t.text = when {
            !prefs.fcEnabled -> ""
            !Forecasts.isSetUp(prefs) -> if (prefs.fcSource == FcSource.SOLCAST) "Add your Solcast API key and rooftop site ID."
                else "Add your location and panel size to get a forecast."
            prefs.fcError != null -> "⚠ ${prefs.fcError}"
            f != null -> "Forecast updated ${time(f.fetchedAt)}: about %.0f kWh tomorrow.".format(f.kwh(LocalDate.now().plusDays(1)))
            else -> ""
        }
    }

    /** Town name or "lat, lon", or the phone's rough location. */
    private fun askLocation() {
        val input = TextInputEditText(this).apply {
            hint = "Town, or latitude, longitude"
            setText(prefs.fcPlace)
            setSingleLine()
        }
        val box = android.widget.FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Where are your panels?")
            .setMessage("Rounded to about 1 km. Only used for the forecast.")
            .setView(box)
            .setPositiveButton("Save") { _, _ -> lookUpPlace(input.text?.toString().orEmpty().trim()) }
            .setNeutralButton("Use my location") { _, _ ->
                if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) useMyLocation()
                else locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setForecastLocation(lat: Double, lon: Double, place: String) {
        prefs.fcLat = lat; prefs.fcLon = lon; prefs.fcPlace = place
        renderForecastSettings(); forecastChanged()
    }

    private fun lookUpPlace(text: String) {
        if (text.isBlank()) return
        val nums = Regex("""(-?\d+(?:[.,]\d+)?)\s*[,; ]\s*(-?\d+(?:[.,]\d+)?)""").matchEntire(text)
        if (nums != null) {
            val lat = nums.groupValues[1].replace(',', '.').toDouble()
            val lon = nums.groupValues[2].replace(',', '.').toDouble()
            if (lat in -90.0..90.0 && lon in -180.0..180.0) { setForecastLocation(lat, lon, ""); return }
        }
        lifecycleScope.launch {
            val hit = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    @Suppress("DEPRECATION")
                    android.location.Geocoder(this@MainActivity).getFromLocationName(text, 1)?.firstOrNull()
                }.getOrNull()
            }
            if (hit == null) Toast.makeText(this@MainActivity, "Couldn't find \"$text\". Try a nearby town or latitude, longitude.", Toast.LENGTH_LONG).show()
            else setForecastLocation(hit.latitude, hit.longitude, listOfNotNull(hit.locality ?: hit.subAdminArea, hit.countryName).joinToString(", ").ifBlank { text })
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun useMyLocation() {
        val lm = getSystemService(android.location.LocationManager::class.java)
        fun got(loc: android.location.Location?) {
            if (loc == null) { Toast.makeText(this, "Couldn't get your location. Type your town instead.", Toast.LENGTH_LONG).show(); return }
            lifecycleScope.launch {
                val name = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        android.location.Geocoder(this@MainActivity).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
                            ?.let { listOfNotNull(it.locality ?: it.subAdminArea, it.countryName).joinToString(", ") }
                    }.getOrNull().orEmpty()
                }
                setForecastLocation(loc.latitude, loc.longitude, name)
            }
        }
        val last = listOf(android.location.LocationManager.NETWORK_PROVIDER, android.location.LocationManager.PASSIVE_PROVIDER,
            android.location.LocationManager.GPS_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
        if (last != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { got(last); return }
        val provider = if (lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER))
            android.location.LocationManager.NETWORK_PROVIDER else android.location.LocationManager.GPS_PROVIDER
        runCatching { lm.getCurrentLocation(provider, null, mainExecutor) { got(it) } }.onFailure { got(null) }
    }

    private fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
}
