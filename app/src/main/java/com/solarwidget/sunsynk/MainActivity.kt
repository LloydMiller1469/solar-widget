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
        if (prefs.isSignedIn || smokeTest) showPage(R.id.navHome) else showSignIn()
        checkForUpdate()
    }

    override fun onResume() {
        super.onResume()
        if (!prefs.isSignedIn) return
        renderHome()
        val age = System.currentTimeMillis() - (prefs.snapshot?.fetchedAt ?: 0L)
        if (age > 2 * 60_000L) refreshHome()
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
            loadTodayStats()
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
            getColor(R.color.chart_solar), getColor(R.color.chart_battery), getColor(R.color.chart_grid))
        findViewById<TextView>(R.id.homeSoc).text = snap.socText
        findViewById<CircularProgressIndicator>(R.id.homeRing)
            .setProgressCompat(if (snap.soc.isNaN()) 0 else snap.soc.roundToInt(), true)
        val est = Insights.estimate(snap, prefs.batteryKwh) ?: snap.batteryStatus
        findViewById<TextView>(R.id.homeEstimate).text = est
        findViewById<View>(R.id.homeEstimateRow).visibility = View.VISIBLE
    }

    /** Today's totals under the flow: solar made, home used, share from the sun. */
    private fun loadTodayStats() {
        lifecycleScope.launch {
            val box = findViewById<LinearLayout>(R.id.homeStats)
            try {
                val day = repo.history(HistoryDate(Period.DAY, LocalDate.now()))
                fun total(r: Role) = day.firstOrNull { it.role == r }?.let { val (x, y) = Energy.dayPoints(it); Energy.kwh(x, y) }
                val solar = total(Role.SOLAR)
                val home = total(Role.HOME)
                val grid = total(Role.GRID) ?: total(Role.IMPORT)
                box.removeAllViews()
                solar?.let { stat(box, "Solar today", "%.1f kWh".format(it)) }
                home?.let { stat(box, "Home today", "%.1f kWh".format(it)) }
                if (home != null && home > 0 && grid != null) {
                    stat(box, "From the sun", "${((1 - grid / home) * 100).coerceIn(0f, 100f).roundToInt()}%")
                }
            } catch (e: Exception) {
                box.removeAllViews()
            }
        }
    }

    private fun stat(box: LinearLayout, label: String, value: String) {
        val v = LayoutInflater.from(this).inflate(R.layout.item_stat, box, false)
        v.findViewById<TextView>(R.id.statLabel).text = label
        v.findViewById<TextView>(R.id.statValue).text = value
        val lp = v.layoutParams as LinearLayout.LayoutParams
        if (box.childCount > 0) lp.marginStart = (8 * resources.displayMetrics.density).toInt()
        box.addView(v, lp)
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
        email.setText(prefs.username)

        button.setOnClickListener {
            val user = email.text?.toString()?.trim().orEmpty()
            val pw = pass.text?.toString().orEmpty()
            if (user.isBlank() || pw.isBlank()) {
                status.text = "Enter your Sunsynk email and password."
                status.visibility = View.VISIBLE
                return@setOnClickListener
            }
            prefs.username = user
            prefs.password = pw
            prefs.server = if (server.checkedButtonId == R.id.signInteless) Server.INTELESS else Server.SUNSYNK
            prefs.token = null; prefs.plantId = 0L; prefs.plantName = ""
            button.isEnabled = false
            button.text = "Signing in…"
            status.visibility = View.GONE
            lifecycleScope.launch {
                try {
                    repo.refresh()
                    pass.setText("")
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
        for ((kind, name, desc) in items) {
            val v = LayoutInflater.from(this).inflate(R.layout.item_widget, list, false)
            v.findViewById<TextView>(R.id.wName).text = name
            v.findViewById<TextView>(R.id.wDesc).text = desc
            v.findViewById<MaterialButton>(R.id.wAdd).setOnClickListener {
                if (manager.isRequestPinAppWidgetSupported) {
                    manager.requestPinAppWidget(ComponentName(this, kind.provider), null, null)
                } else {
                    Toast.makeText(this, "Long-press your home screen, then Widgets → Solar Widget", Toast.LENGTH_LONG).show()
                }
            }
            list.addView(v)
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
        findViewById<Slider>(R.id.aLowLevel).value = prefs.alertLowLevel.toFloat().coerceIn(10f, 60f)
        findViewById<TextView>(R.id.aLowLevelText).text = "${prefs.alertLowLevel}%"
        val battery = findViewById<TextInputEditText>(R.id.setBattery)
        if (!battery.hasFocus()) battery.setText(if (prefs.batteryKwhManual > 0) "%.1f".format(prefs.batteryKwhManual) else "")
        findViewById<TextInputLayout>(R.id.setBatteryLayout).helperText = when {
            prefs.batteryKwhManual > 0 -> "Used for the battery time estimate"
            prefs.batteryKwhAuto > 0 -> "Blank uses Sunsynk's figure: %.1f kWh".format(prefs.batteryKwhAuto)
            else -> "Sunsynk didn't report one; enter yours for time estimates"
        }
        binding = false
    }

    private fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
}
