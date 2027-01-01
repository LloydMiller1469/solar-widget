package com.solarwidget.sunsynk

import android.appwidget.AppWidgetManager
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.enableEdgeToEdge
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
import android.view.ViewGroup
import androidx.lifecycle.repeatOnLifecycle
import android.widget.LinearLayout
import android.content.res.ColorStateList
import android.graphics.Color
import android.transition.AutoTransition
import android.transition.TransitionManager
import com.google.android.material.color.MaterialColors
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
        // Google Home starts only once it's in use (connected, or Connect was just tapped), and never
        // again on its own after it crashed the app. Its permission screen reports back to this activity.
        val ghPending = getSharedPreferences("google_home", MODE_PRIVATE).getBoolean("pendingConnect", false)
        // Cleared straight away, so a crash while connecting can't repeat on every start.
        if (ghPending) getSharedPreferences("google_home", MODE_PRIVATE).edit().putBoolean("pendingConnect", false).commit()
        if (GoogleHome.supported() && (ghPending || (ghConnected && !CrashLog.homeCrashed(this)))) {
            GoogleHome.register(this); ghRegistered = true
        }
        // Edge to edge on every Android version (15 and later do it anyway), so the sky reaches behind the clock.
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        val restored = Backup.restoreIfNew(this)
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
        // Unfolding or rotating recreates the screen: come back to the same tab.
        val savedTab = savedInstanceState?.getInt("tab", 0)?.takeIf { it in pages.keys }
        if (prefs.isSignedIn || smokeTest) showPage(savedTab ?: R.id.navHome) else showSignIn()
        if (ghPending && ghRegistered) {
            showPage(R.id.navSettings); openSection("GHome")
            window.decorView.post { connectGHome() }
        }
        CrashLog.takeNew(this)?.let { trace ->
            MaterialAlertDialogBuilder(this)
                .setTitle("Solar Glance stopped last time")
                .setMessage("Sorry about that. Copy the details and send them to the developer, so it can be fixed." +
                    if (CrashLog.homeCrashed(this)) "\n\nGoogle Home is paused until you tap Connect again." else "")
                .setPositiveButton("Copy details") { _, _ ->
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Solar Glance crash", trace))
                    Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Close", null)
                .show()
        }
        // Changing the theme or rotating redraws the screen: reopen the Settings sections that were open.
        if (!twoPane) savedInstanceState?.getStringArrayList("openSections")?.forEach { key ->
            if (key !in sectionKeys) return@forEach
            sectionOpen[key] = true
            secView(key, "Body").visibility = View.VISIBLE
            secView(key, "Chev").rotation = 180f
            shapeHead(key, true)
            androidx.core.view.ViewCompat.setStateDescription(secView(key), "expanded")
        }
        fitWideScreens()
        pages.values.forEach { Motion.pressAll(it) }
        findViewById<View>(R.id.tabletop)?.let { Motion.pressAll(it) }
        forceTabletop = intent.getBooleanExtra("tabletop", false)
        watchFold()
        checkForUpdate()
        handleOpen(intent)
        if (restored) Toast.makeText(this, "Settings restored from your backup. Sign in to carry on.", Toast.LENGTH_LONG).show()
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (::history.isInitialized && pages[R.id.navHistory]?.visibility == View.VISIBLE) history.onTouch(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (currentTab != 0) outState.putInt("tab", currentTab)
        outState.putStringArrayList("openSections", ArrayList(sectionOpen.filterValues { it }.keys))
    }

    override fun onPause() {
        super.onPause()
        nav.removeCallbacks(skyTicker)
        Backup.save(this)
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
            "signin" -> showSignIn()   // store screenshots only (needs the test-mode flag)
            "widgets" -> showPage(R.id.navWidgets)
            "settings" -> showPage(R.id.navSettings)
            // Screenshots only: the first Google Home device's panels
            "device", "timers", "rules" -> { showPage(R.id.navHome); nav.post {
                (if (what == "device") GeyserWidget.device(this) else HomeRules.rules(this).firstOrNull())?.let { r ->
                    when (what) { "device" -> openDeviceDetails(r.id); "timers" -> openTimers(r.id); else -> openDeviceRules(r.id) } } } }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!prefs.isSignedIn) return
        renderHome()
        renderTodayStats()
        syncGHome()
        scheduleSky()
        if (prefs.homeSky && Sky.weatherStale(prefs) && !Repository.example)
            lifecycleScope.launch { Sky.refreshWeather(this@MainActivity); renderHome() }
        val age = System.currentTimeMillis() - (prefs.snapshot?.fetchedAt ?: 0L)
        if (age > 2 * 60_000L) refreshHome() else { loadTodayStats(); loadForecast() }
    }

    /** Release check only (emulator, no account): example readings so every screen has something to draw. */
    private fun seedExampleReadings() {
        val now = System.currentTimeMillis()
        // Test only: two example Google Home devices, so the Home card and the rules panel can be checked.
        if (intent.getBooleanExtra("exampleHome", false)) {
            with(HomeRules) { this@MainActivity.homeConnected = true; this@MainActivity.homeError = null }
            HomeRules.saveRules(this, listOf(
                DeviceRule("ex-geyser", "Geyser", "Garage", enabled = true, kind = "geyser", backup = true),
                DeviceRule("ex-pump", "Pool pump", "Garden", enabled = false, kind = "plug", onSpareW = 1000)))
            val today = LocalDate.now().toString()
            HomeRules.saveStates(this, mapOf(
                "ex-geyser" to DeviceState(isOn = true, day = today, minutesToday = 85, onSince = now - 40 * 60_000L,
                    periods = "09:40–10:25", reason = "Battery 92% with 3.4 kW spare solar"),
                "ex-pump" to DeviceState(isOn = false, day = today)))
            // What the geyser did today and this week, and two timers, for the details panel.
            val nowMin = java.time.LocalTime.now().let { it.hour * 60 + it.minute }.coerceAtLeast(150)
            DeviceTracks.saveAll(this, mapOf("ex-geyser" to DeviceTrack(day = today, wasOn = true, heating = true,
                hotAt = now - 50 * 60_000L, lastLoadW = 3400.0, lastAt = now - 5 * 60_000L, lastPowerW = 2900.0, measuredW = 2900, samples = 3,
                onMin = 85.0, heatMin = 80.0, wh = 3870.0, solarWh = 3870.0, onStart = nowMin - 20, heatStart = nowMin - 20,
                onSegs = "${nowMin - 110}-${nowMin - 65}", heatSegs = "${nowMin - 110}-${nowMin - 70}")))
            val hist = mutableMapOf<String, DayStat>()
            listOf(84 to 12, 126 to 54, 72 to 0, 108 to 18, 144 to 96, 96 to 6).forEachIndexed { i, (heat, grid) ->
                val wh = heat * 2900 / 60
                hist[LocalDate.now().minusDays((6 - i).toLong()).toString()] = DayStat(heat + 10, heat, wh, wh * (heat - grid) / heat, false)
            }
            DeviceTracks.saveHistory(this, mapOf("ex-geyser" to hist))
            HomeTimers.save(this, listOf(HomeTimer("ex-t1", "ex-geyser", 5 * 60, 6 * 60, 0b0011111),
                HomeTimer("ex-t2", "ex-geyser", 21 * 60, 21 * 60 + 30, 0b1100000, skipOutage = false, enabled = false)))
        }
        // Store screenshots: a tidy, believable late morning, in the app's own green.
        val store = intent.getBooleanExtra("storeShots", false)
        val homeName = if (store) "My home" else "Example home"
        prefs.snapshot = if (store) Snapshot(homeName, 72.0, 3900.0, 420.0, 0.0, 3480.0,
                charging = true, discharging = false, importing = false, exporting = false, pvTodayKwh = 11.6, fetchedAt = now)
            else Snapshot(homeName, 82.0, 3900.0, 390.0, 0.0, 2400.0,
                charging = true, discharging = false, importing = false, exporting = false, pvTodayKwh = 19.3, fetchedAt = now)
        if (store) {
            getSharedPreferences("solarwidget", MODE_PRIVATE).edit().putBoolean("brandColours", true).apply()
            prefs.plantName = homeName
            prefs.username = "you@example.com"
            prefs.checklistHidden = true
            prefs.gridUp = true
            prefs.batteryReserve = 25
            prefs.alertLow = true; prefs.alertGridOff = true; prefs.alertGridBack = true
        }
        prefs.lastReadingAt = now
        Repository.example = true
        prefs.compareYesterday = true
        prefs.batteryKwhManual = 25.6f
        if (intent.getBooleanExtra("smokeOutage", false)) {
            // A grid outage in the evening: on battery, counting down to the 25% cut-off.
            prefs.snapshot = Snapshot(homeName, 62.0, 0.0, 1300.0, 0.0, -1300.0,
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
            if (store) { put("date", LocalDate.now().toString()); put("solar", 11.6); put("home", 3.9); put("sun", 91) }
            else { put("date", LocalDate.now().toString()); put("solar", 19.3); put("home", 7.8); put("sun", 94) }
        }.toString()
        val nowH = java.time.LocalTime.now().let { it.hour + it.minute / 60f }
        val xs = FloatArray(((nowH - 0.5f) * 12).toInt().coerceIn(12, 280)) { it / 12f + 0.5f }
        val solar = FloatArray(xs.size) { i -> Repository.exampleSolar(xs[i]) }
        val home = FloatArray(xs.size) { i -> Repository.exampleHome(xs[i]) }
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

    // ---------------- Google Home ----------------

    private val ghConnected get() = with(HomeRules) { this@MainActivity.homeConnected }

    private fun ghSummary(): String = when {
        !GoogleHome.supported() -> "Needs Android 10 or newer"
        !ghConnected -> "Not connected"
        else -> {
            val r = HomeRules.rules(this)
            when {
                r.isEmpty() -> "Connected · no devices"
                r.size == 1 -> "${r[0].name} · rules ${if (r[0].enabled) "on" else "off"}"
                else -> "${r.size} devices · ${r.count { it.enabled }} with rules"
            }
        }
    }

    private fun tv(text: CharSequence, style: Int, colorAttr: Int? = null, top: Int = 0) = TextView(this).apply {
        this.text = text
        setTextAppearance(style)
        colorAttr?.let { setTextColor(MaterialColors.getColor(this, it)) }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (top * dp).toInt() }
    }
    private fun ghBody(t: CharSequence, top: Int = 0) = tv(t, com.google.android.material.R.style.TextAppearance_Material3_BodyMedium, null, top)
    private fun ghSmall(t: CharSequence, top: Int = 6) = tv(t, com.google.android.material.R.style.TextAppearance_Material3_BodySmall,
        com.google.android.material.R.attr.colorOnSurfaceVariant, top)
    private fun ghButton(text: String, filled: Boolean, onClick: () -> Unit) = MaterialButton(this, null,
        if (filled) com.google.android.material.R.attr.materialButtonStyle else androidx.appcompat.R.attr.borderlessButtonStyle).apply {
        this.text = text; setOnClickListener { onClick() }; Motion.press(this)
    }
    /** One line and a switch: "Pause all rules". */
    private fun ghSwitchRow(title: String, on: Boolean, change: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, 0) }
        row.addView(tv(title, com.google.android.material.R.style.TextAppearance_Material3_BodyLarge),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(com.google.android.material.materialswitch.MaterialSwitch(this).apply { isChecked = on; setOnCheckedChangeListener { _, v -> change(v) } })
        return row
    }
    private fun ghIcon(kind: String) = when (kind) {
        "geyser" -> R.drawable.ic_geyser; "plug" -> R.drawable.ic_plug; "light" -> R.drawable.ic_bulb; else -> R.drawable.ic_power
    }
    private fun ghInfo() {
        MaterialAlertDialogBuilder(this)
            .setTitle("How rules work")
            .setMessage("Rules run each time Solar Glance gets a new reading: every 5 minutes in the day while a device has rules, " +
                "otherwise every ${prefs.intervalMinutes} minutes.\n\n" +
                "A device turns on when the battery is full enough and there's as much spare solar as it uses. It turns off when " +
                "the battery or grid starts covering it, the battery drops too low, the grid goes off, or it has run long enough today.\n\n" +
                "Devices higher in the list get spare solar first, and only one turns on per reading. A device won't switch again " +
                "within 15 minutes, and if you switch it yourself the rules wait 2 hours.\n\n" +
                "Backup makes sure it runs long enough by a set time, from the grid if solar fell short.")
            .setPositiveButton("OK", null).show()
    }

    /** The Google Home section in Settings: the shared devices (drag to reorder), and switches for all of them. */
    private fun renderGHome() {
        val box = findViewById<LinearLayout>(R.id.ghContent) ?: return
        box.removeAllViews()
        if (!GoogleHome.supported()) {
            box.addView(ghBody("Needs Android 10 or newer."))
            return
        }
        val err = with(HomeRules) { homeError }
        fun errorLine() = err?.let { box.addView(ghSmall(it).apply { setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError)) }) }
        if (!ghConnected) {
            box.addView(ghBody("Switch a geyser, pool pump or plugs with spare solar."))
            box.addView(ghButton("Connect Google Home", true) { connectGHome() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (10 * dp).toInt() })
            box.addView(ghSmall("Works with anything in Google Home that turns on and off."))
            errorLine()
            return
        }
        val rules = HomeRules.rules(this)
        val states = HomeRules.states(this)
        if (rules.isEmpty()) {
            box.addView(ghSmall("No devices that turn on and off are shared yet.", 0))
            getSharedPreferences("google_home", MODE_PRIVATE).getString("shared", null)?.let { box.addView(ghSmall("Google shared: $it")) }
        } else {
            // A list you can drag to set which device gets spare solar first.
            val recycler = androidx.recyclerview.widget.RecyclerView(this).apply {
                layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@MainActivity)
                isNestedScrollingEnabled = false
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(MaterialColors.getColor(this@MainActivity, com.google.android.material.R.attr.colorSurface, Color.WHITE)); cornerRadius = 16 * dp }
                clipToOutline = true
            }
            val order = rules.toMutableList()
            var helper: androidx.recyclerview.widget.ItemTouchHelper? = null
            val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
                override fun getItemCount() = order.size
                override fun onCreateViewHolder(parent: ViewGroup, type: Int) = object : androidx.recyclerview.widget.RecyclerView.ViewHolder(
                    LayoutInflater.from(parent.context).inflate(R.layout.item_home_device, parent, false)) {}
                @android.annotation.SuppressLint("ClickableViewAccessibility")
                override fun onBindViewHolder(h: androidx.recyclerview.widget.RecyclerView.ViewHolder, pos: Int) {
                    val r = order[pos]; val st = states[r.id]; val row = h.itemView
                    row.findViewById<ImageView>(R.id.hdIcon).setImageResource(ghIcon(r.kind))
                    paintLook(row.findViewById(R.id.hdIconBg), row.findViewById(R.id.hdIcon),
                        DeviceTracks.look(r, st, DeviceTracks.get(this@MainActivity, r.id), with(HomeRules) { this@MainActivity.homePaused }), false)
                    row.findViewById<TextView>(R.id.hdName).text = r.name
                    // Room, state and rules on one line, so the name and drag handle have room.
                    row.findViewById<TextView>(R.id.hdSub).text = listOfNotNull(r.room.ifBlank { null },
                        when (st?.isOn) { true -> "On"; false -> "Off"; else -> null }, if (r.enabled) "Rules on" else "Rules off").joinToString(" · ")
                    row.findViewById<View>(R.id.hdSwitch).visibility = View.GONE
                    row.findViewById<View>(R.id.hdHandle).apply {
                        visibility = if (order.size > 1) View.VISIBLE else View.GONE
                        setOnTouchListener { _, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) helper?.startDrag(h); false }
                    }
                    row.findViewById<View>(R.id.hdLine).visibility = if (pos == order.lastIndex) View.GONE else View.VISIBLE
                    row.setOnClickListener { openDeviceDetails(r.id) }
                }
            }
            recycler.adapter = adapter
            helper = androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
                androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN, 0) {
                override fun isLongPressDragEnabled() = false
                override fun onMove(rv: androidx.recyclerview.widget.RecyclerView, from: androidx.recyclerview.widget.RecyclerView.ViewHolder,
                                    to: androidx.recyclerview.widget.RecyclerView.ViewHolder): Boolean {
                    val a = from.bindingAdapterPosition; val b = to.bindingAdapterPosition
                    java.util.Collections.swap(order, a, b); adapter.notifyItemMoved(a, b); return true
                }
                override fun onSwiped(vh: androidx.recyclerview.widget.RecyclerView.ViewHolder, dir: Int) {}
                override fun clearView(rv: androidx.recyclerview.widget.RecyclerView, vh: androidx.recyclerview.widget.RecyclerView.ViewHolder) {
                    super.clearView(rv, vh)
                    HomeRules.saveRules(this@MainActivity, order.toList())
                    adapter.notifyDataSetChanged()   // the dividers follow the new order
                    renderHomeDevices()
                }
            }).also { it.attachToRecyclerView(recycler) }
            box.addView(recycler, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        box.addView(ghSwitchRow("Notify when it switches", with(HomeRules) { homeNotify }) { v ->
            with(HomeRules) { this@MainActivity.homeNotify = v } })
        box.addView(ghSwitchRow("Pause all rules", with(HomeRules) { homePaused }) { v ->
            with(HomeRules) { this@MainActivity.homePaused = v }; renderSummaries(); renderHomeDevices(); scheduleFastChecks() })
        errorLine()
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, 0) }
        buttons.addView(ghButton("Choose devices", false) { connectGHome() })
        buttons.addView(ghButton("Stop using", false) { stopGHome() }.apply {
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorError)) })
        buttons.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        buttons.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(R.drawable.ic_info); contentDescription = "How rules work"; setOnClickListener { ghInfo() } })
        box.addView(buttons)
    }

    /** Asks for checks every 5 minutes while rules could switch something (or stops them). */
    private fun scheduleFastChecks() {
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { Scheduler.scheduleFastChecks(this@MainActivity, fromFast = false) } }
    }

    private var ghRegistered = false

    /** Opens Google's screen to pick the home and devices, then reads what was shared. */
    private fun connectGHome() {
        if (!ghRegistered) {
            // Google's screen can only report back to an activity that registered when it opened.
            getSharedPreferences("google_home", MODE_PRIVATE).edit().putBoolean("pendingConnect", true).commit()
            CrashLog.clearHomeCrash(this)
            recreate()
            return
        }
        lifecycleScope.launch {
            try {
                val ok = GoogleHome.requestAccess(this@MainActivity)
                if (ok || GoogleHome.hasAccess(this@MainActivity)) {
                    with(HomeRules) { this@MainActivity.homeConnected = true; this@MainActivity.homeError = null }
                    val devices = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { GoogleHome.devices(this@MainActivity) }
                    HomeRules.sync(this@MainActivity, devices)
                    if (devices.isNotEmpty()) Toast.makeText(this@MainActivity, "Found ${devices.size} device${if (devices.size == 1) "" else "s"}. Tap one to set its rules.", Toast.LENGTH_LONG).show()
                } else Toast.makeText(this@MainActivity, "Google Home wasn't connected", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                val m = e.message.orEmpty()
                with(HomeRules) { this@MainActivity.homeError = when {
                    m.contains("play services", true) -> "Google Play services on this phone needs updating. Update it in the Play Store, then try again."
                    else -> "Couldn't connect: ${m.ifBlank { "no answer from Google Home" }}"
                } }
            }
            renderGHome(); renderSummaries(); renderHomeDevices()
        }
    }

    /** Reads the shared devices again (names, rooms, on or off) when the app comes to the front. */
    private fun syncGHome() {
        if (!GoogleHome.supported() || !ghConnected || Repository.example || !ghRegistered) return
        lifecycleScope.launch {
            try {
                if (!GoogleHome.hasAccess(this@MainActivity)) {
                    with(HomeRules) { this@MainActivity.homeError = "Google Home access was removed. Tap Choose devices to connect again." }
                } else {
                    val devices = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { GoogleHome.devices(this@MainActivity) }
                    HomeRules.sync(this@MainActivity, devices)
                    with(HomeRules) { this@MainActivity.homeError = null }
                }
            } catch (e: Exception) {
                with(HomeRules) { this@MainActivity.homeError = "Couldn't read your devices: ${e.javaClass.simpleName}${e.message?.let { ": $it" } ?: ""}" }
            }
            renderGHome(); renderSummaries(); renderHomeDevices()
        }
    }

    private fun stopGHome() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Stop using Google Home?")
            .setMessage("Solar Glance stops switching your devices, forgets their rules and removes its timers from Google Home. To remove its access completely, open the Google Home app, go to Settings and remove Solar Glance from the apps that can use your home.")
            .setPositiveButton("Stop using") { _, _ ->
                lifecycleScope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { HomeTimers.deleteAll(this@MainActivity) } }
                    HomeRules.clear(this@MainActivity); renderGHome(); renderSummaries(); renderHomeDevices()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** One device's rules, in a panel: quick choices, saved straight away. */
    private fun openDeviceRules(id: String) {
        var r = HomeRules.rules(this).firstOrNull { it.id == id } ?: return
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_device_rules, null)
        fun save() { HomeRules.update(this, r); renderGHome(); renderSummaries(); renderHomeDevices(); scheduleFastChecks() }
        v.findViewById<TextView>(R.id.drName).text = r.name
        v.findViewById<TextView>(R.id.drRoom).apply { text = r.room; visibility = if (r.room.isBlank()) View.GONE else View.VISIBLE }
        v.findViewById<TextView>(R.id.drToday).text = HomeRules.todayText(HomeRules.states(this)[id])?.let { "Today: $it" } ?: "Not on yet today"

        /** Fills a chip group with choices; the current value gets its own chip if it isn't one of them. */
        fun choices(groupId: Int, options: List<Pair<String, Int>>, current: Int, label: (Int) -> String, tint: Tint = Tint.PRIMARY, pick: (Int) -> Unit) {
            val g = v.findViewById<com.google.android.material.chip.ChipGroup>(groupId)
            val all = if (options.any { it.second == current }) options else (options + (label(current) to current)).sortedBy { it.second.let { x -> if (x == 0) Int.MAX_VALUE else x } }
            for ((text, value) in all) {
                val chip = com.google.android.material.chip.Chip(this).apply {
                    setChipDrawable(com.google.android.material.chip.ChipDrawable.createFromAttributes(
                        this@MainActivity, null, 0, com.google.android.material.R.style.Widget_Material3_Chip_Filter))
                    this.id = View.generateViewId(); this.text = text; isCheckable = true; isCheckedIconVisible = true
                    // The chosen option is filled in its section's colour.
                    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                    chipBackgroundColor = ColorStateList(states, intArrayOf(tint.bg(g), android.graphics.Color.TRANSPARENT))
                    chipStrokeColor = ColorStateList(states, intArrayOf(tint.icon(g), MaterialColors.getColor(g, com.google.android.material.R.attr.colorOutline)))
                    chipStrokeWidth = 1.5f * dp
                    setTextColor(ColorStateList(states, intArrayOf(tint.ink(g), MaterialColors.getColor(g, com.google.android.material.R.attr.colorOnSurface))))
                    checkedIconTint = ColorStateList.valueOf(tint.ink(g))
                    isChecked = value == current
                    setOnClickListener { if (isChecked) pick(value) }
                }
                g.addView(chip)
            }
        }
        val pct = { x: Int -> "$x%" }
        choices(R.id.drOnBattery, listOf("80%" to 80, "90%" to 90, "100%" to 100), r.onBattery, pct, Tint.BATT) { r = r.copy(onBattery = it); save() }
        choices(R.id.drOffBattery, listOf("50%" to 50, "60%" to 60, "70%" to 70), r.offBattery, pct, Tint.BATT_OUT) { r = r.copy(offBattery = it); save() }
        val hrs = { m: Int -> if (m == 0) "No limit" else if (m % 60 == 0) "${m / 60} h" else "%.1f h".format(m / 60f) }
        choices(R.id.drMax, listOf("2 h" to 120, "3 h" to 180, "4 h" to 240, "No limit" to 0), r.maxMinutes, hrs, Tint.BATT_OUT) { r = r.copy(maxMinutes = it); save() }
        choices(R.id.drBackupMin, listOf("1 h" to 60, "2 h" to 120, "3 h" to 180), r.backupMinutes, hrs, Tint.HOME) { r = r.copy(backupMinutes = it); save() }
        val kw = { w: Int -> if (w % 1000 == 0) "${w / 1000} kW" else "%.1f kW".format(w / 1000f) }
        val powers = if (r.isGeyser) listOf("2 kW" to 2000, "3 kW" to 3000, "4 kW" to 4000)
            else listOf("0.5 kW" to 500, "1 kW" to 1000, "2 kW" to 2000, "3 kW" to 3000)
        val note = v.findViewById<TextView>(R.id.drPowerNote)
        val measuredW = DeviceTracks.get(this, id)?.measuredW ?: 0
        fun noteText() { note.text = if (measuredW > 0) "Measured at ${DeviceTracks.kw(measuredW)}, so it turns on with that much spare solar. " +
            "Your choice is used until it's measured." else "Turns on with ${kw(r.powerW)} of spare solar" }
        noteText()
        choices(R.id.drPower, powers, r.powerW, kw, Tint.GEYSER) { r = r.copy(onSpareW = it); noteText(); save() }
        v.findViewById<TextView>(R.id.drPowerTitle).text = if (r.isGeyser) "Geyser" else "Device"
        v.findViewById<TextView>(R.id.drPowerLabel).text = if (r.isGeyser) "Element" else "Power"

        // Times: tap to change, in whole hours.
        fun timeButton(btnId: Int, hour: Int, set: (Int) -> Unit) {
            val b = v.findViewById<MaterialButton>(btnId)
            b.text = HomeRules.hh(hour)
            b.setOnClickListener {
                val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
                    .setTimeFormat(com.google.android.material.timepicker.TimeFormat.CLOCK_24H)
                    .setHour(hour % 24).setMinute(0)
                    .setInputMode(com.google.android.material.timepicker.MaterialTimePicker.INPUT_MODE_CLOCK)
                    .build()
                picker.addOnPositiveButtonClickListener {
                    val h = (picker.hour + if (picker.minute >= 30) 1 else 0).coerceIn(0, 24)
                    b.text = HomeRules.hh(h); set(h)
                }
                picker.show(supportFragmentManager, "time")
            }
        }
        timeButton(R.id.drFrom, r.fromHour) { h -> r = r.copy(fromHour = minOf(h, 23)); save() }
        timeButton(R.id.drTo, r.toHour) { h -> r = r.copy(toHour = if (h == 0) 24 else h); save() }
        timeButton(R.id.drBackupBy, r.backupHour) { h -> r = r.copy(backupHour = h.coerceIn(1, 23)); save() }

        v.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.drOutage).apply {
            isChecked = r.offOnOutage; setOnCheckedChangeListener { _, on -> r = r.copy(offOnOutage = on); save() } }
        val backupControls = v.findViewById<View>(R.id.drBackupControls)
        v.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.drBackup).apply {
            isChecked = r.backup; backupControls.visibility = if (r.backup) View.VISIBLE else View.GONE
            setOnCheckedChangeListener { _, on -> r = r.copy(backup = on); backupControls.visibility = if (on) View.VISIBLE else View.GONE; save() }
        }

        // With rules off, the choices are shown but locked.
        val enabled = v.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.drEnabled)
        val controls = v.findViewById<ViewGroup>(R.id.drControls)
        fun lock(on: Boolean) {
            controls.alpha = if (on) 1f else 0.45f
            fun walk(x: View) { x.isEnabled = on; if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i)) }
            walk(controls)
        }
        enabled.isChecked = r.enabled; lock(r.enabled)
        enabled.setOnCheckedChangeListener { _, on -> r = r.copy(enabled = on); lock(on); save() }
        v.findViewById<View>(R.id.drHelp).setOnClickListener { ghInfo() }
        val d = panel(v)
        v.findViewById<View>(R.id.drClose).setOnClickListener { d.dismiss() }
        d.show()
    }

    /** The "Your home" card on Home: every shared device with an on/off switch, and what it's doing. */
    private fun renderHomeDevices() {
        val card = findViewById<View>(R.id.homeDevicesCard) ?: return
        GeyserWidget.updateAll(this)
        val list = findViewById<LinearLayout>(R.id.homeDevicesList)
        val rules = if (GoogleHome.supported() && ghConnected && !CrashLog.homeCrashed(this)) HomeRules.rules(this) else emptyList()
        card.visibility = if (rules.isEmpty()) View.GONE else View.VISIBLE
        glows.forEach { it.cancel() }; glows.clear()
        list.removeAllViews()
        val states = HomeRules.states(this)
        val tracks = DeviceTracks.all(this)
        val paused = with(HomeRules) { homePaused }
        rules.forEachIndexed { i, r ->
            val st = states[r.id]
            val t = tracks[r.id]
            val row = LayoutInflater.from(this).inflate(R.layout.item_home_device, list, false)
            row.findViewById<ImageView>(R.id.hdIcon).setImageResource(ghIcon(r.kind))
            row.findViewById<TextView>(R.id.hdName).text = r.name
            val look = DeviceTracks.look(r, st, t, paused)
            paintLook(row.findViewById(R.id.hdIconBg), row.findViewById(R.id.hdIcon), look, true)
            row.findViewById<TextView>(R.id.hdSub).text = deviceLine(r, st, t, look, paused)
            val sw = row.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.hdSwitch)
            sw.isChecked = st?.isOn == true
            sw.setOnCheckedChangeListener { b, on ->
                b.isEnabled = false
                lifecycleScope.launch {
                    try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { HomeRules.manual(this@MainActivity, r.id, on) }
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "Couldn't switch ${r.name}: ${e.message ?: "no answer"}", Toast.LENGTH_LONG).show()
                    }
                    renderHomeDevices()
                }
            }
            row.setOnClickListener { openDeviceDetails(r.id) }
            if (i == rules.lastIndex) row.findViewById<View>(R.id.hdLine).visibility = View.GONE
            list.addView(row)
        }
    }

    private val glows = ArrayList<android.animation.Animator>()

    /** The icon's colours for what the device is doing; a soft glow that breathes while a geyser heats. */
    private fun paintLook(bg: View, icon: ImageView, look: DeviceTracks.Look, glow: Boolean) {
        val (b, f) = when (look) {
            DeviceTracks.Look.OFF -> R.color.gs_off_bg to R.color.gs_off_fg
            DeviceTracks.Look.WAITING -> R.color.gs_wait_bg to R.color.gs_wait_fg
            DeviceTracks.Look.HEATING -> R.color.gs_heat_bg to R.color.gs_heat_fg
            DeviceTracks.Look.HOT -> R.color.gs_hot_bg to R.color.gs_hot_fg
            DeviceTracks.Look.ON -> 0 to 0
        }
        if (look == DeviceTracks.Look.ON) {
            bg.background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(MaterialColors.getColor(bg, com.google.android.material.R.attr.colorTertiaryContainer)) }
            icon.imageTintList = ColorStateList.valueOf(MaterialColors.getColor(bg, com.google.android.material.R.attr.colorOnTertiaryContainer))
            return
        }
        val bgc = getColor(b)
        val shape = android.graphics.drawable.GradientDrawable().apply { this.shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(bgc) }
        bg.backgroundTintList = null
        bg.background = shape
        icon.imageTintList = ColorStateList.valueOf(getColor(f))
        if (look == DeviceTracks.Look.HEATING && glow) {
            // A ring of the same colour around it, fading in and out.
            val ringColor = { a: Int -> androidx.core.graphics.ColorUtils.setAlphaComponent(getColor(f), a) }
            shape.setStroke((3 * dp).toInt(), ringColor(70))
            if (Motion.on()) {
                val anim = android.animation.ValueAnimator.ofInt(30, 120).apply {
                    duration = 1400; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = android.animation.ValueAnimator.INFINITE
                    addUpdateListener { shape.setStroke((3 * dp).toInt(), ringColor(it.animatedValue as Int)) }
                    start()
                }
                glows += anim
            }
        }
    }

    /** One line under a device's name on Home: what it's doing, today's heating, and what the rules are up to. */
    private fun deviceLine(r: DeviceRule, st: DeviceState?, t: DeviceTrack?, look: DeviceTracks.Look, paused: Boolean): String {
        val today = LocalDate.now().toString()
        val tt = t?.takeIf { it.day == today }
        val snap = prefs.snapshot
        val onSolar = snap != null && !(snap.importing && kotlin.math.abs(snap.gridW) > 300) && !(snap.discharging && kotlin.math.abs(snap.battW) > 300)
        val heatToday = tt?.heatMin?.takeIf { it >= 1 }?.let { "${DeviceTracks.dur(it)} today" }
        return when (look) {
            DeviceTracks.Look.HEATING -> listOfNotNull("Heating", if (onSolar) "on solar" else "partly battery or grid", heatToday).joinToString(" · ")
            DeviceTracks.Look.HOT -> listOfNotNull("Hot", tt?.hotAt?.takeIf { it > 0 }?.let { "element off since ${DeviceTracks.hm(it)}" }, heatToday).joinToString(" · ")
            DeviceTracks.Look.WAITING -> listOfNotNull("Waiting for sun", heatToday).joinToString(" · ")
            else -> {
                val state = when (st?.isOn) { true -> "On"; false -> "Off"; else -> "Not known yet" }
                val hot = if (r.isGeyser && st?.isOn == false) tt?.hotAt?.takeIf { it > 0 }?.let { "hot at ${DeviceTracks.hm(it)}" } else null
                when {
                    !r.enabled -> listOfNotNull(state, hot, r.room.ifBlank { null }).joinToString(" · ")
                    paused -> listOfNotNull(state, hot, "all rules paused").joinToString(" · ")
                    else -> listOfNotNull(state, hot, st?.reason?.ifBlank { null }).joinToString(" · ")
                }
            }
        }
    }

    /** A device's day and week: status, figures, today's timeline and the last 7 days. */
    private fun openDeviceDetails(id: String) {
        val r = HomeRules.rules(this).firstOrNull { it.id == id } ?: return
        val st = HomeRules.states(this)[id]
        val t = DeviceTracks.get(this, id)?.takeIf { it.day == LocalDate.now().toString() }
        val paused = with(HomeRules) { homePaused }
        val look = DeviceTracks.look(r, st, t, paused)
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_device_details, null)
        paintLook(v.findViewById(R.id.ddIconBg), v.findViewById<ImageView>(R.id.ddIcon).apply { setImageResource(ghIcon(r.kind)) }, look, false)
        v.findViewById<TextView>(R.id.ddName).text = r.name
        val power = DeviceTracks.powerW(DeviceTracks.get(this, id), r.powerW)
        val measured = (DeviceTracks.get(this, id)?.measuredW ?: 0) > 0
        val reported = t?.reported == true
        v.findViewById<TextView>(R.id.ddSub).text = listOfNotNull(r.room.ifBlank { null },
            "${if (r.isGeyser) "element" else "uses"} ${if (measured) "" else "about "}${DeviceTracks.kw(power)}").joinToString(" · ")

        // Status line, in the icon's colours.
        val nowMin = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
        val timers = HomeTimers.forDevice(this, id)
        val timerNow = timers.any { it.enabled && !it.pausedForOutage && it.activeNow() }
        val by = when { timerNow -> " · timer"; r.enabled && !paused -> " · rules on"; else -> "" }
        val snap = prefs.snapshot
        val onSolar = snap != null && !(snap.importing && kotlin.math.abs(snap.gridW) > 300) && !(snap.discharging && kotlin.math.abs(snap.battW) > 300)
        val status = v.findViewById<TextView>(R.id.ddStatus)
        status.text = when (look) {
            DeviceTracks.Look.HEATING -> (if (onSolar) "Heating on spare solar" else "Heating, partly from the battery or grid") +
                (t?.heatStart?.takeIf { it >= 0 }?.let { " since ${HomeTimer.hm(it)}" } ?: "") + by
            DeviceTracks.Look.HOT -> "Hot" + (t?.hotAt?.takeIf { it > 0 }?.let { ": the element switched off at ${DeviceTracks.hm(it)}" } ?: "") + " · still on$by"
            DeviceTracks.Look.WAITING -> "Waiting for spare solar" + by
            DeviceTracks.Look.ON -> "On" + (t?.onStart?.takeIf { it >= 0 }?.let { " since ${HomeTimer.hm(it)}" } ?: "") + by
            DeviceTracks.Look.OFF -> listOfNotNull("Off", if (r.isGeyser) t?.hotAt?.takeIf { it > 0 }?.let { "hot at ${DeviceTracks.hm(it)}" } else null,
                nextTimerText(timers)).joinToString(" · ")
        }
        val (sb, sf) = when (look) {
            DeviceTracks.Look.OFF -> getColor(R.color.gs_off_bg) to getColor(R.color.gs_off_fg)
            DeviceTracks.Look.WAITING -> getColor(R.color.gs_wait_bg) to getColor(R.color.gs_wait_fg)
            DeviceTracks.Look.HEATING -> getColor(R.color.gs_heat_bg) to getColor(R.color.gs_heat_fg)
            DeviceTracks.Look.HOT -> getColor(R.color.gs_hot_bg) to getColor(R.color.gs_hot_fg)
            DeviceTracks.Look.ON -> MaterialColors.getColor(v, com.google.android.material.R.attr.colorTertiaryContainer) to
                MaterialColors.getColor(v, com.google.android.material.R.attr.colorOnTertiaryContainer)
        }
        status.background = android.graphics.drawable.GradientDrawable().apply { setColor(sb); cornerRadius = 14 * dp }
        status.setTextColor(sf)

        // Where the figures come from.
        val src = v.findViewById<TextView>(R.id.ddSource)
        val (cb, cf) = if (reported) getColor(R.color.gs_measured_bg) to getColor(R.color.gs_measured_fg)
            else MaterialColors.getColor(v, com.google.android.material.R.attr.colorSurfaceContainerHighest) to
                MaterialColors.getColor(v, com.google.android.material.R.attr.colorOnSurfaceVariant)
        src.text = if (reported) "Measured by the device" else "Estimated from your inverter"
        src.setTextColor(cf)
        src.background = android.graphics.drawable.GradientDrawable().apply { setColor(cb); cornerRadius = 14 * dp }
        src.setCompoundDrawablesRelative(androidx.core.content.ContextCompat.getDrawable(this,
            if (reported) R.drawable.ic_check else R.drawable.ic_info)?.mutate()?.apply {
                setBounds(0, 0, (16 * dp).toInt(), (16 * dp).toInt()); setTint(cf) }, null, null, null)
        src.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle(if (reported) "Measured by the device" else "Estimated from your inverter")
                .setMessage(if (reported) "${r.name} reports its own power to Google Home, so its heating time and energy are measured. " +
                        "How much came from solar is still worked out from your inverter's readings."
                    else "Solar Glance works these out from your inverter's readings every few minutes. " +
                        (if (r.isGeyser) "When the geyser switches on, your home's use jumps by about the element's power; when the thermostat cuts out, it drops again. " else "") +
                        "Something else switching at the same moment can throw a reading off, so treat them as close estimates.\n\n" +
                        "If a device reports its own power to Google Home, Solar Glance uses that instead.")
                .setPositiveButton("OK", null).show()
        }

        // Figures.
        val word = if (reported) "measured" else "estimated"
        // Tinted tiles: heating in geyser orange, energy in blue, solar in gold, the element in the theme colour.
        val tileTints = mapOf(R.id.ddTile1 to (if (r.isGeyser) Tint.GEYSER else Tint.HOME), R.id.ddTile2 to Tint.HOME,
            R.id.ddTile3 to Tint.SOLAR, R.id.ddTile4 to Tint.PRIMARY)
        fun tile(tileId: Int, label: String, value: String, sub: String, @Suppress("UNUSED_PARAMETER") color: Int? = null) {
            val tl = v.findViewById<View>(tileId)
            val tint = tileTints.getValue(tileId)
            tl.backgroundTintList = ColorStateList.valueOf(tint.bg(v))
            tl.findViewById<TextView>(R.id.stLabel).text = label
            tl.findViewById<TextView>(R.id.stValue).apply { text = value; setTextColor(tint.ink(v)) }
            tl.findViewById<TextView>(R.id.stSub).text = sub
        }
        val onMin = t?.onMin ?: 0.0
        val heatMin = t?.heatMin ?: 0.0
        val wh = t?.wh ?: 0.0
        if (r.isGeyser) tile(R.id.ddTile1, "Heated today", DeviceTracks.dur(heatMin), "on for ${DeviceTracks.dur(onMin)}")
        else tile(R.id.ddTile1, "On today", DeviceTracks.dur(onMin), t?.segments(false, nowMin)?.size?.let { n -> "$n run${if (n == 1) "" else "s"}" } ?: "not yet")
        tile(R.id.ddTile2, "Energy", if (wh > 0) DeviceTracks.kwh(wh) else "0 kWh", word)
        tile(R.id.ddTile3, "From solar", if (wh > 0) "${(t!!.solarWh / wh * 100).roundToInt()}%" else "–", if (wh > 0) word else "today",
            getColor(R.color.text_solar))
        tile(R.id.ddTile4, if (r.isGeyser) "Element" else "Power", DeviceTracks.kw(power),
            when { reported -> "measured by the device"; measured -> "measured from home use"; else -> "your setting" },
            MaterialColors.getColor(v, androidx.appcompat.R.attr.colorPrimary))

        // Today's timeline.
        val heatColor = getColor(R.color.gs_heat_fg)
        val onColor = if (r.isGeyser) getColor(R.color.gs_on_track) else MaterialColors.getColor(v, androidx.appcompat.R.attr.colorPrimary)
        v.findViewById<DeviceTimelineView>(R.id.ddTimeline).set(t?.segments(false, nowMin).orEmpty(),
            if (r.isGeyser) t?.segments(true, nowMin).orEmpty() else emptyList(), nowMin, onColor, heatColor)
        fun legend(box: LinearLayout, items: List<Pair<Int, String>>) {
            items.forEach { (c, label) ->
                box.addView(TextView(this).apply {
                    text = label
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                    setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
                    compoundDrawablePadding = (6 * dp).toInt()
                    setCompoundDrawablesRelative(android.graphics.drawable.GradientDrawable().apply { setColor(c); cornerRadius = 3 * dp
                        setBounds(0, 0, (10 * dp).toInt(), (10 * dp).toInt()) }, null, null, null)
                    setPadding(0, 0, (16 * dp).toInt(), 0)
                })
            }
        }
        legend(v.findViewById(R.id.ddTodayLegend), if (r.isGeyser) listOf(heatColor to "Heating", onColor to "On, already hot") else listOf(onColor to "On"))
        v.findViewById<TextView>(R.id.ddTodayNote).text = when {
            t == null || onMin < 0.5 && st?.isOn != true -> if (r.isGeyser) "Not heated yet today" else "Not on yet today"
            !r.isGeyser -> HomeRules.todayText(st) ?: ""
            else -> listOfNotNull(t.hotAt.takeIf { it > 0 }?.let { "Hot at ${DeviceTracks.hm(it)}" },
                if (t.heating && t.heatStart >= 0 && t.hotAt > 0) "heating again since ${HomeTimer.hm(t.heatStart)}" else null,
                if (t.hotAt == 0L && t.heating) "Heating, not hot yet" else null).joinToString(" · ")
        }

        // The last 7 days.
        val week = DeviceTracks.week(this, id)
        val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        // Days before tracking began show as "not tracked yet" rather than "didn't run".
        val firstTracked = week.indexOfFirst { it.second != null }
        val days = week.mapIndexed { i, (d, s) ->
            val today = i == week.lastIndex
            WeekDay(if (today) "Today" else names[d.dayOfWeek.value - 1],
                (if (today) "Today" else names[d.dayOfWeek.value - 1]) + ", ${d.dayOfMonth} ${months[d.monthValue - 1]}",
                ((if (r.isGeyser) s?.heatMin else s?.onMin) ?: 0).toDouble(), (s?.wh ?: 0).toDouble(), (s?.solarWh ?: 0).toDouble(),
                s != null || (firstTracked in 0..i))
        }
        val readout = v.findViewById<TextView>(R.id.ddWeekReadout)
        val readoutHint = readout.text
        v.findViewById<DeviceWeekView>(R.id.ddWeek).apply {
            set(days, getColor(R.color.chart_solar), getColor(R.color.chart_grid), if (r.isGeyser) "Heated" else "On for")
            onReadout = { text ->
                if (text == null) {
                    readout.text = readoutHint; readout.background = null
                    readout.setTextColor(MaterialColors.getColor(readout, com.google.android.material.R.attr.colorOnSurfaceVariant))
                } else {
                    readout.text = text
                    readout.background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(MaterialColors.getColor(readout, com.google.android.material.R.attr.colorSurfaceInverse)); cornerRadius = 12 * dp }
                    readout.setTextColor(MaterialColors.getColor(readout, com.google.android.material.R.attr.colorOnSurfaceInverse))
                }
            }
        }
        legend(v.findViewById(R.id.ddWeekLegend), listOf(getColor(R.color.chart_solar) to "Solar", getColor(R.color.chart_grid) to "Battery or grid"))
        val totalMin = days.sumOf { it.minutes }
        val totalWh = week.sumOf { it.second?.wh ?: 0 }
        val solarWh = week.sumOf { it.second?.solarWh ?: 0 }
        v.findViewById<TextView>(R.id.ddWeekSum).text = when {
            week.count { it.second != null } <= 1 -> "Fills in day by day"
            else -> listOfNotNull("%.1f h %s".format(totalMin / 60, if (r.isGeyser) "heating" else "on"),
                if (totalWh > 0) "${(solarWh * 100.0 / totalWh).roundToInt()}% solar" else null).joinToString(" · ")
        }

        val d = panel(v)
        v.findViewById<View>(R.id.ddClose).setOnClickListener { d.dismiss() }
        v.findViewById<View>(R.id.ddRules).setOnClickListener { d.dismiss(); openDeviceRules(id) }
        v.findViewById<View>(R.id.ddTimers).setOnClickListener { d.dismiss(); openTimers(id) }
        d.show()
    }

    /** "next timer 05:00 Mon", or null without timers. */
    private fun nextTimerText(timers: List<HomeTimer>): String? {
        val now = java.time.LocalDateTime.now()
        val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        var best: java.time.LocalDateTime? = null
        for (tm in timers.filter { it.enabled }) for (back in 0..7) {
            val day = now.toLocalDate().plusDays(back.toLong())
            if (tm.days and (1 shl (day.dayOfWeek.value - 1)) == 0) continue
            val at = day.atTime(tm.onMin / 60 % 24, tm.onMin % 60)
            if (at.isAfter(now)) { if (best == null || at.isBefore(best)) best = at; break }
        }
        return best?.let { "next timer ${HomeTimer.hm(it.hour * 60 + it.minute)}${if (it.toLocalDate() == now.toLocalDate()) "" else " " + names[it.dayOfWeek.value - 1]}" }
    }

    /** A device's timers: each with its own switch; tap one to change it. */
    private fun openTimers(id: String) {
        val r = HomeRules.rules(this).firstOrNull { it.id == id } ?: return
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_timers, null)
        v.findViewById<TextView>(R.id.tmDevice).text = r.name
        val list = v.findViewById<LinearLayout>(R.id.tmList)
        val err = v.findViewById<TextView>(R.id.tmError)
        fun showError(m: String?) { err.text = m; err.visibility = if (m == null) View.GONE else View.VISIBLE }
        lateinit var fill: () -> Unit
        fill = {
            list.removeAllViews()
            val timers = HomeTimers.forDevice(this, id)
            v.findViewById<View>(R.id.tmCard).visibility = if (timers.isEmpty()) View.GONE else View.VISIBLE
            v.findViewById<View>(R.id.tmEmpty).visibility = if (timers.isEmpty()) View.VISIBLE else View.GONE
            timers.forEachIndexed { i, tm ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding((16 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
                    background = androidx.core.content.ContextCompat.getDrawable(context, android.util.TypedValue().also {
                        theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
                }
                // A sun for morning timers, a moon for evening ones.
                val morning = tm.onMin in 4 * 60 until 15 * 60
                row.addView(Tiles.icon(this, if (morning) Tint.SOLAR else Tint.VIOLET, if (morning) R.drawable.ic_sun else R.drawable.ic_moon, 36, list).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = (12 * dp).toInt() })
                val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                col.addView(tv(tm.times, com.google.android.material.R.style.TextAppearance_Material3_TitleLarge))
                col.addView(tv(tm.daysText, com.google.android.material.R.style.TextAppearance_Material3_BodyMedium,
                    com.google.android.material.R.attr.colorOnSurfaceVariant))
                val sub = when { tm.pausedForOutage -> "Paused: the grid is off"; tm.skipOutage -> "Skips during outages"; else -> null }
                sub?.let { col.addView(TextView(this).apply {
                    text = it
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelMedium)
                    setTextColor(getColor(R.color.ink_red))
                    background = android.graphics.drawable.GradientDrawable().apply { setColor(getColor(R.color.tint_red)); cornerRadius = 10 * dp }
                    setPadding((8 * dp).toInt(), (2 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (4 * dp).toInt() }) }
                row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(com.google.android.material.materialswitch.MaterialSwitch(this).apply {
                    isChecked = tm.enabled
                    contentDescription = "${tm.times} on or off"
                    setOnCheckedChangeListener { b, on ->
                        b.isEnabled = false
                        lifecycleScope.launch {
                            try {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { HomeTimers.setEnabled(this@MainActivity, tm, on) }
                                showError(null)
                            } catch (e: Exception) { showError("Couldn't change it in Google Home: ${e.message ?: "no answer"}") }
                            fill()
                        }
                    }
                })
                row.setOnClickListener { openTimerEdit(id, tm) { fill() } }
                list.addView(row)
                if (i < timers.lastIndex) list.addView(View(this).apply {
                    setBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant))
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * dp).toInt()).apply { marginStart = (16 * dp).toInt() })
            }
        }
        fill()
        val d = panel(v)
        v.findViewById<View>(R.id.tmClose).setOnClickListener { d.dismiss() }
        v.findViewById<View>(R.id.tmAdd).setOnClickListener { openTimerEdit(id, null) { fill() } }
        d.setOnDismissListener { renderHomeDevices() }
        d.show()
    }

    /** A new timer, or a change to one: big times, day buttons, skip during outages. Saved in Google Home. */
    private fun openTimerEdit(deviceId: String, existing: HomeTimer?, done: () -> Unit) {
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_timer_edit, null)
        var tm = existing ?: HomeTimer(java.util.UUID.randomUUID().toString(), deviceId, 5 * 60, 6 * 60)
        v.findViewById<TextView>(R.id.teTitle).text = if (existing == null) "New timer" else "Change timer"
        val onText = v.findViewById<TextView>(R.id.teOnText)
        val offText = v.findViewById<TextView>(R.id.teOffText)
        val err = v.findViewById<TextView>(R.id.teError)
        fun showError(m: String?) { err.text = m; err.visibility = if (m == null) View.GONE else View.VISIBLE }
        fun times() { onText.text = HomeTimer.hm(tm.onMin); offText.text = HomeTimer.hm(tm.offMin) }
        times()
        fun pick(min: Int, set: (Int) -> Unit) {
            val picker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
                .setTimeFormat(com.google.android.material.timepicker.TimeFormat.CLOCK_24H)
                .setHour(min / 60 % 24).setMinute(min % 60)
                .setInputMode(com.google.android.material.timepicker.MaterialTimePicker.INPUT_MODE_CLOCK).build()
            picker.addOnPositiveButtonClickListener { set(picker.hour * 60 + picker.minute); times() }
            picker.show(supportFragmentManager, "timer")
        }
        v.findViewById<View>(R.id.teOn).setOnClickListener { pick(tm.onMin) { m -> tm = tm.copy(onMin = m) } }
        v.findViewById<View>(R.id.teOff).setOnClickListener { pick(tm.offMin) { m -> tm = tm.copy(offMin = m) } }

        // Day buttons: round, filled when chosen.
        val daysBox = v.findViewById<LinearLayout>(R.id.teDays)
        val letters = listOf("M", "T", "W", "T", "F", "S", "S")
        val full = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        fun paintDays() {
            for (i in 0..6) {
                val b = daysBox.getChildAt(i * 2) as TextView
                val on = tm.days and (1 shl i) != 0
                b.background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    if (on) setColor(MaterialColors.getColor(b, androidx.appcompat.R.attr.colorPrimary))
                    else { setColor(Color.TRANSPARENT); setStroke((1 * dp).toInt(), MaterialColors.getColor(b, com.google.android.material.R.attr.colorOutline)) }
                }
                b.setTextColor(MaterialColors.getColor(b, if (on) com.google.android.material.R.attr.colorOnPrimary else com.google.android.material.R.attr.colorOnSurface))
                b.contentDescription = "${full[i]}, ${if (on) "on" else "off"}"
            }
        }
        for (i in 0..6) {
            if (i > 0) daysBox.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            daysBox.addView(TextView(this).apply {
                text = letters[i]; gravity = android.view.Gravity.CENTER
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
                setOnClickListener { tm = tm.copy(days = tm.days xor (1 shl i)); paintDays() }
            }, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()))
        }
        paintDays()
        v.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.teSkip).apply {
            isChecked = tm.skipOutage; setOnCheckedChangeListener { _, on -> tm = tm.copy(skipOutage = on) } }

        val d = panel(v)
        v.findViewById<View>(R.id.teClose).setOnClickListener { d.dismiss() }
        val save = v.findViewById<MaterialButton>(R.id.teSave)
        save.setOnClickListener {
            when {
                tm.days == 0 -> { showError("Choose at least one day."); return@setOnClickListener }
                tm.onMin == tm.offMin -> { showError("The on and off times are the same."); return@setOnClickListener }
            }
            showError(null)
            save.isEnabled = false; save.text = "Saving in Google Home…"
            lifecycleScope.launch {
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { HomeTimers.saveTimer(this@MainActivity, tm.copy(enabled = true)) }
                    d.dismiss(); done()
                } catch (e: Exception) {
                    showError(e.message ?: "Google Home didn't answer. Try again.")
                    save.isEnabled = true; save.text = "Save timer"
                }
            }
        }
        if (existing != null) v.findViewById<View>(R.id.teDelete).apply {
            visibility = View.VISIBLE
            setOnClickListener {
                MaterialAlertDialogBuilder(this@MainActivity).setTitle("Delete this timer?")
                    .setMessage("${existing.times}, ${existing.daysText}. It's removed from Google Home too.")
                    .setPositiveButton("Delete") { _, _ ->
                        lifecycleScope.launch {
                            try {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { HomeTimers.delete(this@MainActivity, existing) }
                                d.dismiss(); done()
                            } catch (e: Exception) { showError("Couldn't delete it in Google Home: ${e.message ?: "no answer"}") }
                        }
                    }.setNegativeButton("Cancel", null).show()
            }
        }
        d.show()
    }

    // ---------------- Spring motion ----------------

    private var ringSpring: androidx.dynamicanimation.animation.SpringAnimation? = null
    private var ringShown = 0f
    private var ringTarget = 0f
    private var ringFirst = true
    private var ringText = ""

    /**
     * The battery ring springs from the last reading to the new one, and the number counts along.
     * When the app opens, the ring fills from empty just after the screen appears; the number stays put,
     * so it never flashes 0%.
     */
    private fun springRing(snap: Snapshot) {
        val bar = findViewById<BatteryBarView>(R.id.homeBattBar)
        ringText = snap.socText
        bar.reserve = prefs.batteryReserve
        if (snap.soc.isNaN()) { ringSpring?.cancel(); bar.level = 0f; bar.text = ringText; return }
        ringTarget = snap.soc.toFloat().coerceIn(0f, 100f)
        val count = !ringFirst
        val start = {
            ringSpring = Motion.value(ringSpring, ringShown, ringTarget, 0.7f, 140f, 0.1f, step = { v ->
                ringShown = v
                bar.level = v.coerceIn(0f, 100f)
                if (count) bar.text = "${v.coerceIn(0f, 100f).roundToInt()}%"
            }, done = { bar.text = ringText })
        }
        if (ringFirst && Motion.on()) {
            ringFirst = false
            bar.level = 0f; bar.text = ringText
            bar.postDelayed({ start() }, 350)
        } else {
            if (ringFirst) bar.text = ringText
            ringFirst = false
            start()
        }
    }

    /** The battery card's colours, heading and flow for what the battery is doing. */
    private fun paintBatteryCard(snap: Snapshot?, card: com.google.android.material.card.MaterialCardView = findViewById(R.id.homeBatteryCard)) {
        val idle = 30.0
        val charging = snap != null && snap.charging && kotlin.math.abs(snap.battW) > idle
        val discharging = snap != null && snap.discharging && kotlin.math.abs(snap.battW) > idle
        val gridOff = prefs.gridUp == false
        val hour = java.time.LocalTime.now().hour
        val night = hour >= 18 || hour < 5
        data class Look(val bg: Int, val fg: Int, val f1: Int, val f2: Int)
        val look = when {
            gridOff -> Look(R.color.bc_red_bg, R.color.bc_red_fg, R.color.bc_red_fill1, R.color.bc_red_fill2)
            discharging -> Look(R.color.bc_amber_bg, R.color.bc_amber_fg, R.color.bc_amber_fill1, R.color.bc_amber_fill2)
            else -> Look(R.color.bc_green_bg, R.color.bc_green_fg, R.color.bc_green_fill1, R.color.bc_green_fill2)
        }
        val fg = getColor(look.fg)
        card.setCardBackgroundColor(getColor(look.bg))
        card.findViewById<BatteryBarView>(R.id.homeBattBar).setColors(getColor(look.f1), getColor(look.f2), fg, getColor(R.color.bc_track), charging || discharging)
        val (icon, state) = when {
            gridOff && discharging -> R.drawable.ic_grid to "Grid off · on battery"
            gridOff -> R.drawable.ic_grid to "Grid off"
            charging && snap!!.pvW > 50 -> R.drawable.ic_sun to "Charging from the sun"
            charging -> R.drawable.ic_bolt to "Charging"
            discharging && night -> R.drawable.ic_moon to "On battery tonight"
            discharging -> R.drawable.ic_battery to "On battery"
            snap != null && !snap.soc.isNaN() && snap.soc >= 99 -> R.drawable.ic_battery to "Full"
            else -> R.drawable.ic_battery to "Battery"
        }
        card.findViewById<ImageView>(R.id.homeBattIcon).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(fg) }
        card.findViewById<TextView>(R.id.homeBattState).apply { text = state; setTextColor(fg) }
        val flowIcon = card.findViewById<ImageView>(R.id.homeBattFlowIcon)
        val flowText = card.findViewById<TextView>(R.id.homeBattFlow)
        if (charging || discharging) {
            flowIcon.visibility = View.VISIBLE
            flowIcon.setImageResource(if (charging) R.drawable.ic_arrow_up else R.drawable.ic_arrow_down)
            flowIcon.imageTintList = ColorStateList.valueOf(fg)
            flowText.text = Snapshot.power(kotlin.math.abs(snap!!.battW))
            flowText.contentDescription = (if (charging) "Charging at " else "Supplying ") + flowText.text
        } else { flowIcon.visibility = View.GONE; flowText.text = "" }
        flowText.setTextColor(fg)
        card.findViewById<ImageView>(R.id.homeEstimateIcon).imageTintList = ColorStateList.valueOf(fg)
        card.findViewById<TextView>(R.id.homeEstimate).setTextColor(fg)
        card.findViewById<TextView>(R.id.homeEstimateSub).setTextColor(fg)
        card.contentDescription = "Battery ${snap?.socText ?: ""}, $state"
    }

    /** The estimate line on a battery card ("25 h left · lasts through the night"). */
    private fun fillBatteryEstimate(snap: Snapshot, card: View) {
        val plan = ChargeForecast.plan(prefs, snap)
        val short = Insights.shortEstimate(snap, prefs.batteryKwh, plan, prefs.batteryReserve)
        val est = short ?: Insights.cardEstimate(snap, prefs.batteryKwh, plan, prefs.batteryReserve)?.substringBefore(" · ") ?: snap.batteryStatus
        card.findViewById<TextView>(R.id.homeEstimate).text = est
        card.findViewById<View>(R.id.homeEstimateRow).visibility = View.VISIBLE
        val detail = if (short != null) Insights.homeDetail(snap, prefs.batteryKwh, plan, prefs.batteryReserve) else null
        card.findViewById<TextView>(R.id.homeEstimateSub).apply { text = detail; visibility = if (detail != null) View.VISIBLE else View.GONE }
    }

    private val sectionOpen = mutableMapOf<String, Boolean>()
    private val sectionSprings = mutableMapOf<String, androidx.dynamicanimation.animation.SpringAnimation?>()

    /** A Settings section springs open to its full height, or closed. Tapping again mid-move turns it round. */
    private fun springSection(key: String, body: View, open: Boolean) {
        val lp = body.layoutParams
        val parent = body.parent as View
        val from = if (body.visibility == View.VISIBLE) body.height.toFloat() else 0f
        val to = if (open) {
            body.measure(View.MeasureSpec.makeMeasureSpec(parent.width - parent.paddingLeft - parent.paddingRight, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            body.measuredHeight.toFloat()
        } else 0f
        if (!Motion.on() || parent.width == 0) {
            body.visibility = if (open) View.VISIBLE else View.GONE
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT; body.layoutParams = lp
            return
        }
        body.visibility = View.VISIBLE
        if (sectionSprings[key]?.isRunning != true) { lp.height = from.toInt(); body.layoutParams = lp }
        sectionSprings[key] = Motion.value(sectionSprings[key], from, to, if (open) 0.78f else 1f, if (open) 450f else 700f,
            step = { v -> lp.height = v.toInt().coerceAtLeast(0); body.layoutParams = lp },
            done = { v ->
                if (v < 1f) body.visibility = View.GONE
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT; body.layoutParams = lp
            })
    }

    // ---------------- Navigation ----------------

    /** Shows one tab's page and highlights it in the bar. */
    private fun showPage(id: Int) {
        signIn.visibility = View.GONE
        nav.visibility = View.VISIBLE
        pages.forEach { (k, v) -> v.visibility = if (k == id) View.VISIBLE else View.GONE }
        styleBar(id)
        if (tabletopOn) setTabletop(true) else findViewById<View>(R.id.tabletop)?.visibility = View.GONE
        updateStatusIcons()
        when (id) {
            R.id.navHistory -> history.onShow()
            R.id.navSettings -> renderSettings()
            R.id.navWidgets -> renderWidgetPreviews()
        }
    }

    /** The open tab grows into a filled pill showing its name; the others shrink to icons. */
    private fun styleBar(id: Int) {
        if (currentTab != 0 && currentTab != id) {
            TransitionManager.beginDelayedTransition(nav, if (Motion.on()) AutoTransition().setDuration(460).setInterpolator(Motion.SpringInterpolator())
                else AutoTransition().setDuration(180))
        }
        val changed = currentTab != 0 && currentTab != id
        currentTab = id
        if (isRail) { styleRail(id, changed); return }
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

    // ---------------- Tablets and foldables ----------------

    /** Window width in dp: phones under 600, unfolded foldables and small tablets 600–839, big tablets 840+. */
    private val screenW get() = resources.configuration.screenWidthDp
    private val isRail get() = screenW >= 600
    private val dp get() = resources.displayMetrics.density

    /** The side rail: the open tab's icon sits in a tinted pill; every tab keeps its name. */
    private fun styleRail(id: Int, changed: Boolean = false) {
        val sc = MaterialColors.getColor(nav, com.google.android.material.R.attr.colorSecondaryContainer)
        val osc = MaterialColors.getColor(nav, com.google.android.material.R.attr.colorOnSecondaryContainer)
        val on = MaterialColors.getColor(nav, com.google.android.material.R.attr.colorOnSurface)
        val muted = MaterialColors.getColor(nav, com.google.android.material.R.attr.colorOnSurfaceVariant)
        listOf(Triple(R.id.navHome, R.id.navHomePill, R.id.navHomeIcon) to R.id.navHomeLabel,
            Triple(R.id.navHistory, R.id.navHistoryPill, R.id.navHistoryIcon) to R.id.navHistoryLabel,
            Triple(R.id.navWidgets, R.id.navWidgetsPill, R.id.navWidgetsIcon) to R.id.navWidgetsLabel,
            Triple(R.id.navSettings, R.id.navSettingsPill, R.id.navSettingsIcon) to R.id.navSettingsLabel
        ).forEach { (ids, labelId) ->
            val sel = ids.first == id
            findViewById<View>(ids.first).isSelected = sel
            val pill = findViewById<View>(ids.second)
            pill.backgroundTintList = ColorStateList.valueOf(if (sel) sc else Color.TRANSPARENT)
            if (sel && changed && Motion.on()) {
                pill.scaleX = 0.4f
                Motion.spring(pill, androidx.dynamicanimation.animation.DynamicAnimation.SCALE_X, 1f, 0.6f, 500f)
            }
            findViewById<ImageView>(ids.third).imageTintList = ColorStateList.valueOf(if (sel) osc else muted)
            findViewById<TextView>(labelId).apply {
                setTextColor(if (sel) on else muted)
                setTypeface(null, if (sel) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
        }
    }

    /** Keeps single-column pages (sign-in, Widgets, Settings on a mid-size screen) at a readable width. */
    private fun fitWideScreens() {
        if (!isRail) return
        fun cap(scrollId: Int, maxDp: Int) {
            val scroll = findViewById<ViewGroup>(scrollId) ?: return
            val child = scroll.getChildAt(0) ?: return
            val baseStart = child.paddingStart; val baseEnd = child.paddingEnd
            scroll.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
                val extra = (((r - l) - maxDp * dp) / 2).toInt().coerceAtLeast(0)
                if (child.paddingStart != baseStart + extra) child.post {
                    child.setPaddingRelative(baseStart + extra, child.paddingTop, baseEnd + extra, child.paddingBottom)
                }
            }
        }
        cap(R.id.pageSignIn, 560)
        cap(R.id.pageWidgets, 760)
        if (screenW < 840) cap(R.id.pageSettings, 720)
    }

    /** Bottom sheet on a phone; on a wide screen, a dialog in the middle sized to its content. */
    private fun panel(v: View): android.app.Dialog {
        if (!isRail) {
            val d = BottomSheetDialog(this)
            d.setContentView(v)
            d.behavior.skipCollapsed = true
            d.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
            d.dismissWithAnimation = true    // closing slides it down rather than just vanishing
            springSheetIn(d)
            return d
        }
        fun hideHandles(g: View) {
            if (g is com.google.android.material.bottomsheet.BottomSheetDragHandleView) g.visibility = View.GONE
            if (g is ViewGroup) for (i in 0 until g.childCount) hideHandles(g.getChildAt(i))
        }
        hideHandles(v)
        if (v.paddingTop < (12 * dp).toInt()) v.setPadding(v.paddingLeft, (20 * dp).toInt(), v.paddingRight, v.paddingBottom)
        val content = if (v is androidx.core.widget.NestedScrollView || v is android.widget.ScrollView) v
            else androidx.core.widget.NestedScrollView(this).apply { addView(v) }
        val d = MaterialAlertDialogBuilder(this).setView(content).create()
        if (Motion.on()) d.window?.setWindowAnimations(R.style.FadeWindow)
        d.setOnShowListener {
            d.window?.setLayout((minOf(640, screenW - 48) * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            val box = d.window?.decorView ?: return@setOnShowListener
            if (Motion.on()) {
                box.scaleX = 0.9f; box.scaleY = 0.9f
                Motion.spring(box, androidx.dynamicanimation.animation.DynamicAnimation.SCALE_X, 1f, 0.7f, 450f)
                Motion.spring(box, androidx.dynamicanimation.animation.DynamicAnimation.SCALE_Y, 1f, 0.7f, 450f)
            }
        }
        return d
    }

    /**
     * The panel rises on a spring. At the top it stretches a touch from the bottom edge and settles,
     * rather than lifting off the bottom of the screen.
     */
    private fun springSheetIn(d: BottomSheetDialog) {
        if (!Motion.on()) return
        val sheet = d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
        d.window?.setWindowAnimations(R.style.FadeWindow)
        sheet.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val h = sheet.height.toFloat()
                if (h <= 0f) return true          // not laid out yet: wait for the next frame
                sheet.viewTreeObserver.removeOnPreDrawListener(this)
                sheet.translationY = h            // start below the screen
                var started = false
                fun rise() {
                    if (started) return
                    started = true
                    Motion.value(null, h, 0f, 0.8f, 380f, step = { v ->
                        if (v >= 0f) { sheet.translationY = v; sheet.scaleY = 1f }
                        else { sheet.translationY = 0f; sheet.pivotY = h; sheet.scaleY = 1f - v / h }
                    }, done = { sheet.translationY = 0f; sheet.scaleY = 1f })
                }
                // Rise once the panel's window is really on screen (it gains focus then), not while it's still being added.
                if (sheet.hasWindowFocus()) rise() else {
                    sheet.viewTreeObserver.addOnWindowFocusChangeListener(object : android.view.ViewTreeObserver.OnWindowFocusChangeListener {
                        override fun onWindowFocusChanged(hasFocus: Boolean) {
                            if (!hasFocus) return
                            sheet.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                            rise()
                        }
                    })
                    sheet.postDelayed({ rise() }, 500)
                }
                return true
            }
        })
    }

    // Table-top: a foldable stood half-open with the hinge across the middle.
    private var tabletopOn = false
    private var forceTabletop = false
    private var hinge: android.graphics.Rect? = null

    private fun watchFold() {
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                androidx.window.layout.WindowInfoTracker.getOrCreate(this@MainActivity)
                    .windowLayoutInfo(this@MainActivity).collect { info ->
                        val fold = info.displayFeatures.filterIsInstance<androidx.window.layout.FoldingFeature>().firstOrNull()
                        val tt = fold != null && fold.state == androidx.window.layout.FoldingFeature.State.HALF_OPENED &&
                            fold.orientation == androidx.window.layout.FoldingFeature.Orientation.HORIZONTAL
                        hinge = if (tt) fold?.bounds else null   // only a hinge across the screen splits it
                        setTabletop(tt || forceTabletop)
                    }
            }
        }
        if (forceTabletop) setTabletop(true)
    }

    private fun setTabletop(on: Boolean) {
        tabletopOn = on
        val v = findViewById<View>(R.id.tabletop) ?: return
        val show = on && currentTab == R.id.navHome && signIn.visibility != View.VISIBLE
        v.visibility = if (show) View.VISIBLE else View.GONE
        if (show) renderTabletop()
    }

    /** Battery and today's chart above the hinge, live numbers below it. */
    private fun renderTabletop() {
        val v = findViewById<View>(R.id.tabletop) ?: return
        if (v.visibility != View.VISIBLE) return
        val s = prefs.snapshot ?: return
        v.findViewById<TextView>(R.id.ttSoc).text = s.socText
        v.findViewById<TextView>(R.id.ttEst).text =
            Insights.cardEstimate(s, prefs.batteryKwh, ChargeForecast.plan(prefs, s), prefs.batteryReserve) ?: s.batteryStatus
        v.findViewById<TextView>(R.id.ttSolar).text = Snapshot.power(s.pvW)
        v.findViewById<TextView>(R.id.ttHome).text = Snapshot.power(s.loadW)
        v.findViewById<TextView>(R.id.ttGrid).text = if (prefs.gridUp == false) "Off" else Snapshot.power(s.gridW)
        v.findViewById<TextView>(R.id.ttToday).text = s.pvTodayKwh?.let { "%.1f kWh".format(it) } ?: "–"
        v.findViewById<LineChartView>(R.id.ttChart).apply { unit = "kW"; showNow = true; setLines(todayLines + listOfNotNull(forecastRestOfToday())) }
        val f = Forecasts.cached(prefs)
        val tomorrow = LocalDate.now().plusDays(1)
        v.findViewById<TextView>(R.id.ttTomorrow).text = if (f != null && f.has(tomorrow)) {
            val t = f.kwh(tomorrow); val today = f.kwh(LocalDate.now())
            val diff = if (today > 0) ((t / today - 1) * 100).toInt() else 0
            "Tomorrow: %.0f kWh".format(t) + when { diff < -2 -> ", ${-diff}% less than today"; diff > 2 -> ", $diff% more than today"; else -> ", about the same" }
        } else "Updated ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(s.fetchedAt))}"
        v.findViewById<View>(R.id.ttRefresh).setOnClickListener { refreshHome() }
        // Split the screen at the hinge when we know where it is.
        val b = hinge
        val top = v.findViewById<LinearLayout>(R.id.ttTop)
        if (b != null) v.post {
            val loc = IntArray(2); v.getLocationInWindow(loc)
            val h = (b.top - loc[1]).coerceIn((160 * dp).toInt(), v.height - (140 * dp).toInt())
            top.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, h)
        }
    }

    private fun showSignIn() {
        pages.values.forEach { it.visibility = View.GONE }
        nav.visibility = View.GONE
        signIn.visibility = View.VISIBLE
    }

    // ---------------- The sky behind Home ----------------

    /** True while the name and sentence sit on a dark sky in the light theme (they turn white). */
    private var skyHeaderDark = false
    private var skyScroll = 0
    private var lightIconsNow: Boolean? = null
    private val skyTicker = Runnable { renderSky(); scheduleSky() }

    /** Every minute while the app is open: the sun moves and "Updated … ago" ticks on. */
    private fun scheduleSky() {
        nav.removeCallbacks(skyTicker)
        nav.postDelayed(skyTicker, 60_000L)
    }

    private fun setUpSky() {
        val sky = findViewById<SkyView>(R.id.homeSky)
        findViewById<androidx.core.widget.NestedScrollView>(R.id.homeScroll).setOnScrollChangeListener(
            androidx.core.widget.NestedScrollView.OnScrollChangeListener { _, _, y, _, _ ->
                skyScroll = y
                // The sky drifts up at a third of the speed, so the cards slide over it.
                sky.translationY = -sky.topInset - y * 0.35f
                sky.scrollFade = (y / (60 * dp)).coerceIn(0f, 1f)
                updateStatusIcons()
            })
    }

    /** Test screenshots only: a set time of day and weather. */
    private fun skyNow(): java.time.ZonedDateTime {
        val h = if (intent.getBooleanExtra("smokeTest", false)) intent.getFloatExtra("skyHour", -1f) else -1f
        return if (h < 0f) java.time.ZonedDateTime.now()
            // In South African time, so the test scenes match the example home in Pretoria.
            else LocalDate.now().atStartOfDay(java.time.ZoneId.of("Africa/Johannesburg")).plusMinutes((h * 60).toLong())
    }
    private fun skyWeatherOverride(): SkyWeather? =
        if (!intent.getBooleanExtra("smokeTest", false)) null
        else intent.getStringExtra("skyWeather")?.let { runCatching { SkyWeather.valueOf(it) }.getOrNull() } ?: if (Repository.example) SkyWeather.CLEAR else null

    private var checklistOpen = false
    /** A storm still to come today (or happening now), for the sentence and the chip. */
    private var skyStorm: Pair<java.time.ZonedDateTime, java.time.ZonedDateTime>? = null
    private val shadowed = ArrayList<com.google.android.material.card.MaterialCardView>()

    private fun renderSky() {
        val sky = findViewById<SkyView>(R.id.homeSky) ?: return
        val space = findViewById<View>(R.id.homeSkySpace)
        renderFresh()
        if (!prefs.homeSky) {
            sky.visibility = View.GONE; space.visibility = View.GONE
            skyStorm = null
            headerInk(false)
            skyShadows(false)
            updateStatusIcons()
            return
        }
        val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val now = skyNow()
        sky.darkTheme = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        sky.surface = MaterialColors.getColor(sky, com.google.android.material.R.attr.colorSurface)
        sky.topInset = findViewById<View>(R.id.rootView).paddingTop
        // A shorter sky with large text or on a short (sideways) screen.
        sky.compact = resources.configuration.fontScale >= 1.2f || resources.configuration.screenHeightDp < 560
        var st = Sky.state(prefs, now, skyWeatherOverride())
        val snap = prefs.snapshot
        val fc = Forecasts.cached(prefs)
        sky.solarTicks = null; sky.pill = null; sky.battMark = null; sky.lastsPast = false
        if (!st.night) {
            // By day: when the panels really start and stop, and today's expected total.
            fc?.solarHours(now.toLocalDate())?.let { (a, b) ->
                // Clamp to the path: the forecast's first period can start just before sunrise.
                val span = (st.endMs - st.startMs).toFloat()
                val ta = ((a - st.startMs) / span).coerceIn(0f, 1f); val tb = ((b - st.startMs) / span).coerceIn(0f, 1f)
                if (span > 0f && tb > ta) {
                    sky.solarTicks = ta to tb
                    val z = now.zone
                    st = st.copy(left = java.time.Instant.ofEpochMilli(a).atZone(z).format(hm), leftWord = "Solar starts",
                        right = java.time.Instant.ofEpochMilli(b).atZone(z).format(hm), rightWord = "Solar ends")
                }
            }
            fc?.kwh(now.toLocalDate())?.takeIf { it > 0f }?.let { sky.pill = "%.0f kWh expected ›".format(it) }
        } else if (snap != null) {
            // By night: where the battery reaches its cut-off, or that it lasts past sunrise.
            val end = if (intent.getBooleanExtra("smokeTest", false) && intent.hasExtra("skyBattEnd"))
                now.toLocalDate().plusDays(if (intent.getFloatExtra("skyBattEnd", 0f) < 12f && now.hour >= 12) 1 else 0)
                    .atStartOfDay(now.zone).plusMinutes((intent.getFloatExtra("skyBattEnd", 0f) * 60).toLong()).toInstant().toEpochMilli()
                else Insights.emptyAt(snap, prefs.batteryKwh, prefs.batteryReserve)
            if (end != null) {
                val t = st.at(end)
                val at = java.time.Instant.ofEpochMilli(end).atZone(now.zone).format(hm)
                if (t != null && t > st.arc) sky.battMark = t to (if (prefs.batteryReserve > 0) "${prefs.batteryReserve}% at $at" else "Empty at $at")
                else if (end > st.endMs) sky.lastsPast = true
            }
        }
        sky.state = st
        skyStorm = stormWindow(now)
        sky.visibility = View.VISIBLE
        sky.translationY = -sky.topInset - skyScroll * 0.35f
        // Room for the sun's path above the name (the column already has 16dp at the top).
        space.visibility = View.VISIBLE
        val spaceH = ((sky.horizonDp + 38 - 16) * dp).toInt()
        if (space.layoutParams.height != spaceH) { space.layoutParams.height = spaceH; space.requestLayout() }
        space.contentDescription = st.describe() + if (fc != null) " Opens the solar forecast." else ""
        headerInk(sky.headerOnDark)
        // Fade into the page just below the sentence (or the storm chip), wherever it ends up.
        val sentence = findViewById<View>(R.id.homeSentence)
        sentence.post {
            sky.topInset = findViewById<View>(R.id.rootView).paddingTop
            sky.translationY = -sky.topInset - skyScroll * 0.35f
            val chip = findViewById<View>(R.id.homeStormChip)
            sky.fadeFrom = (if (chip.visibility == View.VISIBLE) chip.bottom else sentence.bottom) + 24 * dp
            val h = (sky.topInset + sky.fadeFrom + 110 * dp).toInt()
            if (sky.layoutParams.height != h) { sky.layoutParams.height = h; sky.requestLayout() }
            skyShadows(true)
            updateStatusIcons()
        }
        updateStatusIcons()
    }

    /** The storm window from the weather (or a set one in test screenshots). */
    private fun stormWindow(now: java.time.ZonedDateTime): Pair<java.time.ZonedDateTime, java.time.ZonedDateTime>? {
        if (intent.getBooleanExtra("smokeTest", false)) {
            val w = intent.getStringExtra("skyStorm") ?: return null
            val (a, b) = w.split("-").map { it.toLong() }
            val day = now.toLocalDate().atStartOfDay(now.zone)
            return day.plusHours(a) to day.plusHours(b)
        }
        return Sky.stormToday(prefs, now)
    }

    /** The storm line at the start of the sentence, and the chip under it. */
    private fun stormText(snap: Snapshot): Pair<String, String>? {
        val (a, b) = skyStorm ?: return null
        val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val now = skyNow()
        val lead = if (!a.isAfter(now)) "Storms around." else "Storms likely from ${a.format(hm)}."
        val charge = if (!snap.soc.isNaN() && snap.soc < 95) " · worth charging to full" else ""
        return lead to "Storm risk ${a.format(hm)}–${b.format(hm)}$charge"
    }

    /** "Updated 09:30 · just now" under the name: green while fresh, amber once it's been a while. */
    private fun renderFresh() {
        val v = findViewById<TextView>(R.id.homeFresh) ?: return
        val snap = prefs.snapshot
        if (snap == null || snap.fetchedAt <= 0L) { v.visibility = View.GONE; return }
        val mins = ((System.currentTimeMillis() - snap.fetchedAt) / 60_000L).coerceAtLeast(0)
        val at = java.time.Instant.ofEpochMilli(snap.fetchedAt).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        val ago = when { mins < 2 -> "just now"; mins < 60 -> "$mins min ago"; mins < 48 * 60 -> "${mins / 60} h ago"; else -> "${mins / 1440} days ago" }
        v.text = "Updated $at · $ago"
        androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(v,
            ColorStateList.valueOf(if (mins < 20) 0xFF3FB36B.toInt() else 0xFFF2A33A.toInt()))
        v.visibility = View.VISIBLE
    }

    /** A soft shadow under the first cards while they sit over the sky; flat otherwise. */
    private fun skyShadows(on: Boolean) {
        shadowed.forEach { it.cardElevation = 0f }
        shadowed.clear()
        if (!on) return
        val column = findViewById<LinearLayout>(R.id.homeColumn)
        val start = column.indexOfChild(findViewById(R.id.homeStormChip)) + 1
        fun cards(v: View, depth: Int): List<com.google.android.material.card.MaterialCardView> = when {
            v.visibility != View.VISIBLE -> emptyList()
            v is com.google.android.material.card.MaterialCardView -> listOf(v)
            v is ViewGroup && depth > 0 -> (0 until v.childCount).flatMap { cards(v.getChildAt(it), depth - 1) }
            else -> emptyList()
        }
        (start until column.childCount).map { column.getChildAt(it) }.filter { it.visibility == View.VISIBLE }.take(2)
            .flatMap { cards(it, 3) }.forEach { c ->
                c.cardElevation = 4 * dp
                if (Build.VERSION.SDK_INT >= 28) { c.outlineSpotShadowColor = 0x55000000; c.outlineAmbientShadowColor = 0x33000000 }
                shadowed.add(c)
            }
    }

    /** The name, arrow and sentence in white over a dark sky, or the theme's colours. */
    private fun headerInk(onDark: Boolean) {
        val title = findViewById<TextView>(R.id.homeTitle)
        val changed = onDark != skyHeaderDark
        skyHeaderDark = onDark
        val ink = if (onDark) android.graphics.Color.WHITE else MaterialColors.getColor(title, com.google.android.material.R.attr.colorOnSurface)
        title.setTextColor(ink)
        findViewById<TextView>(R.id.homeSentence).setTextColor(ink)
        findViewById<TextView>(R.id.homeFresh).setTextColor(if (onDark) 0xD9FFFFFF.toInt()
            else MaterialColors.getColor(title, com.google.android.material.R.attr.colorOnSurfaceVariant))
        findViewById<ImageView>(R.id.homeChevron).imageTintList = android.content.res.ColorStateList.valueOf(
            if (onDark) android.graphics.Color.WHITE else MaterialColors.getColor(title, com.google.android.material.R.attr.colorOnSurfaceVariant))
        if (changed) findViewById<View>(R.id.homeSentence).invalidate()
    }

    /** Light status-bar icons over a dark sky, dark ones over a light one; the theme's choice elsewhere. */
    private fun updateStatusIcons() {
        val sky = findViewById<SkyView>(R.id.homeSky) ?: return
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val skyBehind = currentTab == R.id.navHome && sky.visibility == View.VISIBLE && !tabletopOn && !isRail &&
            signIn.visibility != View.VISIBLE && skyScroll * 0.35f < 120 * dp
        val light = if (skyBehind) sky.topIsDark else night
        if (light == lightIconsNow) return
        lightIconsNow = light
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !light
    }

    // ---------------- Home ----------------

    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var flow: FlowView

    private fun setUpHome() {
        swipe = findViewById(R.id.homeSwipe)
        setUpSky()
        flow = findViewById(R.id.homeFlow)
        swipe.setOnRefreshListener { refreshHome() }
        findViewById<MaterialButton>(R.id.homeRefresh).setOnClickListener { swipe.isRefreshing = true; refreshHome() }
        findViewById<View>(R.id.homePicker).setOnClickListener { openPicker() }
        flow.onPartTapped = { openDetail(it) }
        findViewById<View>(R.id.homeTodayMore).setOnClickListener { showPage(R.id.navHistory) }
        findViewById<View>(R.id.homeForecastCard).setOnClickListener { openForecast() }
        findViewById<View>(R.id.fcMore).setOnClickListener { openForecast() }
        // Keep the sun glow inside tomorrow's rounded tile.
        (findViewById<View>(R.id.fcGlow).parent as View).clipToOutline = true
        findViewById<View>(R.id.fcHintSetUp).setOnClickListener {
            showPage(R.id.navSettings)
            findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.fcSwitch).isChecked = true
        }
        findViewById<View>(R.id.fcHintClose).setOnClickListener {
            prefs.fcHintDismissed = true
            renderForecast()
        }
        findViewById<LineChartView>(R.id.homeToday).apply { unit = "kW"; showNow = true }
        findViewById<View>(R.id.homeCustomise).setOnClickListener { openCustomise() }
        findViewById<View>(R.id.homeChecklistHide).setOnClickListener {
            prefs.checklistHidden = true
            renderChecklist()
            Toast.makeText(this, "You can finish setting up in Settings any time", Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.homeChecklistHead).setOnClickListener {
            checklistOpen = !checklistOpen
            findViewById<View>(R.id.homeChecklistBody).visibility = if (checklistOpen) View.VISIBLE else View.GONE
            findViewById<View>(R.id.homeChecklistChevron).animate().rotation(if (checklistOpen) 180f else 0f)
                .setDuration(if (Motion.on()) 200L else 0L).start()
        }
        // Tapping the sky opens the forecast (or its settings if there isn't one yet).
        findViewById<View>(R.id.homeSkySpace).setOnClickListener {
            if (Forecasts.cached(prefs) != null) openForecast() else openSection("Forecast")
        }
        arrangeHome()
        findViewById<View>(R.id.homeUpdateButton).setOnClickListener {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(UpdateCheck.DOWNLOAD)))
        }
    }

    /** Shows a card on Home when GitHub has a newer build. */
    private fun checkForUpdate() {
        if (intent.getBooleanExtra("storeShots", false)) return   // test builds aren't numbered like releases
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
                prefs.lastError = e.message ?: "Couldn't reach ${prefs.server.brand}"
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
        renderSky()
        renderChecklist()
        renderHomeDevices()
        if (tabletopOn) renderTabletop()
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
            findViewById<View>(R.id.homeEstimateSub).visibility = View.GONE
            paintBatteryCard(null)
            return
        }
        renderCompactFlow(snap)
        // "the battery" in the same colour as the card: amber while it runs the house, green while it charges.
        val out = snap.discharging && kotlin.math.abs(snap.battW) > 50
        sentence.text = if (skyHeaderDark)
            // Over a night or storm sky: lighter versions of the same colours.
            Insights.sentence(snap, prefs.gridUp, 0xFFFFE08A.toInt(), if (out) 0xFFFFD38A.toInt() else 0xFF9BE3AE.toInt(), 0xFFD9C7FF.toInt())
        else Insights.sentence(snap, prefs.gridUp, getColor(R.color.text_solar),
            if (out) getColor(R.color.text_battery_out) else getColor(R.color.chart_battery), getColor(R.color.chart_grid))
        // A storm later today leads the sentence, with the window in a chip underneath.
        val storm = stormText(snap)
        if (storm != null) {
            val lead = android.text.SpannableString(storm.first + " ")
            lead.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, storm.first.length, 0)
            lead.setSpan(android.text.style.ForegroundColorSpan(if (skyHeaderDark) 0xFFFFE08A.toInt() else getColor(R.color.text_solar)), 0, storm.first.length, 0)
            sentence.text = android.text.SpannableStringBuilder(lead).append(sentence.text)
        }
        findViewById<TextView>(R.id.homeStormChip).apply {
            visibility = if (storm != null) View.VISIBLE else View.GONE
            text = storm?.second
        }
        paintBatteryCard(snap)
        springRing(snap)
        // The estimate ("25 h left", "Full by 13:50"), with a short detail beside it.
        fillBatteryEstimate(snap, findViewById(R.id.homeBatteryCard))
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
            if (legend.isNotEmpty()) legend.append(" ")
            val start = legend.length
            legend.append((if (l.dashed) "┄ " else "● ") + l.title)
            val chipBg = when (l.color) { getColor(R.color.chart_solar) -> getColor(R.color.tint_solar); getColor(R.color.chart_home) -> getColor(R.color.tint_home)
                else -> MaterialColors.getColor(findViewById(R.id.homeTodayLegend), com.google.android.material.R.attr.colorSurfaceContainerHighest) }
            legend.setSpan(ChipSpan(chipBg, l.color, 10 * dp, 7 * dp), start, legend.length, 0)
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
        val sunDone = soFar != null && f.remainingToday() < 0.05f && java.time.LocalTime.now().hour >= 12
        if (sunDone && soFar != null) {
            // After sunset: what it actually made, with the forecast for comparison.
            todayV.text = "%.1f kWh".format(soFar)
            bar.visibility = View.VISIBLE; bar.progress = 100
            findViewById<TextView>(R.id.fcTodaySub).text = "Done · forecast %.0f".format(f.kwh(today))
        } else if (soFar != null && expected > 0f) {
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
        // Sunnier tomorrow and a device with a grid backup today: offer to let it wait for the sun.
        val action = findViewById<MaterialButton>(R.id.fcTipAction)
        val backups = if (GoogleHome.supported() && ghConnected) HomeRules.rules(this).filter { it.enabled && it.backup } else emptyList()
        val sunnier = tk != null && tk > expected * 1.25f
        if (sunnier && backups.isNotEmpty()) {
            action.visibility = View.VISIBLE
            val skipped = HomeRules.backupSkippedToday(this)
            val who = if (backups.size == 1) backups[0].name.lowercase() else "devices"
            action.text = if (skipped) "Today's $who top-up is skipped · undo" else "Skip today's $who top-up from the grid"
            action.setOnClickListener { HomeRules.skipBackupToday(this, !skipped); renderForecast() }
        } else action.visibility = View.GONE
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
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_forecast, null)
        v.findViewById<View>(R.id.fcsHero).clipToOutline = true
        val dialog = panel(v)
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
            f.bestWindow(d)?.let { (a, b) -> Tiles.add(tiles, "Best hours", "${hhmm(a)}–${hhmm(b)}", Tint.SUN, R.drawable.ic_clock, keepBarSpace = false) }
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
                Tiles.add(tiles, batteryTile.first, batteryTile.second, Tint.BATT, R.drawable.ic_battery, batteryTile.third, keepBarSpace = false)
            } else f.peak(d)?.let { p ->
                val at = java.time.Instant.ofEpochMilli(p.t).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                Tiles.add(tiles, "Peak", "%.1f kW".format(p.kw), Tint.SOLAR, R.drawable.ic_bolt, "around ${hhmm(at)}", keepBarSpace = false)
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
                c.setCardBackgroundColor(getColor(if (on) R.color.tint_solar else R.color.tint_solar_soft))
                c.strokeWidth = if (on) (2 * dp).toInt() else 0
            }
            show(d)
        }
        days.forEachIndexed { i, d ->
            val card = MaterialCardView(this).apply {
                radius = 16 * dp
                cardElevation = 0f
                strokeColor = getColor(R.color.chart_solar)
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
        // Large text: two tiles per row so the numbers aren't squeezed.
        val perRow = if (largeText) 2 else 3
        box.orientation = LinearLayout.VERTICAL
        var row: LinearLayout? = null
        fun next(): LinearLayout {
            val r = row
            if (r != null && r.childCount < perRow) return r
            return LinearLayout(this).also {
                it.orientation = LinearLayout.HORIZONTAL
                it.isBaselineAligned = false
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                if (box.childCount > 0) lp.topMargin = (8 * resources.displayMetrics.density).toInt()
                box.addView(it, lp); row = it
            }
        }
        if (j.has("solar")) stat(next(), "Solar today", "%.1f kWh".format(j.optDouble("solar")), null, R.color.tint_solar, R.color.ink_solar, R.drawable.ic_sun, R.color.chart_solar)
        if (j.has("home")) stat(next(), "Home today", "%.1f kWh".format(j.optDouble("home")), null, R.color.tint_home, R.color.chart_home, R.drawable.ic_home, R.color.chart_home)
        if (j.has("sun")) stat(next(), "From the sun", "${j.optInt("sun")}%", j.optInt("sun"), R.color.tint_sun_share, R.color.ink_sun_share, R.drawable.ic_sun, R.color.ink_sun_share)
        // Keep an odd tile the same width as the others.
        row?.let { r -> while (r.childCount in 1 until perRow) r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply {
            marginStart = (8 * resources.displayMetrics.density).toInt() }) }
        for (i in 0 until box.childCount) equalHeights(box.getChildAt(i) as LinearLayout)
    }

    /** Text size set to large in Android settings. */
    private val largeText get() = resources.configuration.fontScale >= 1.3f

    private fun stat(box: LinearLayout, label: String, value: String, bar: Int? = null,
                     tint: Int? = null, ink: Int? = null, icon: Int? = null, iconColor: Int? = null) {
        val v = LayoutInflater.from(this).inflate(R.layout.item_stat, box, false)
        v.findViewById<TextView>(R.id.statLabel).apply {
            text = label; if (largeText) maxLines = 2
            if (icon != null) {
                compoundDrawablePadding = (5 * dp).toInt()
                setCompoundDrawablesRelative(androidx.core.content.ContextCompat.getDrawable(context, icon)?.mutate()?.apply {
                    setBounds(0, 0, (14 * dp).toInt(), (14 * dp).toInt()); iconColor?.let { setTint(getColor(it)) } }, null, null, null)
            }
        }
        v.findViewById<TextView>(R.id.statValue).apply { text = value
            if (ink != null) { setTextColor(getColor(ink)); setTypeface(typeface, android.graphics.Typeface.BOLD) } }
        if (tint != null) (v as com.google.android.material.card.MaterialCardView).apply { setCardBackgroundColor(getColor(tint)); radius = 20 * dp }
        v.contentDescription = "$label: $value"
        // Every tile keeps the bar's space (hidden when it has no bar), so all three are the same height.
        v.findViewById<com.google.android.material.progressindicator.LinearProgressIndicator>(R.id.statBar).apply {
            if (bar != null) { progress = bar.coerceIn(0, 100); visibility = View.VISIBLE } else visibility = View.INVISIBLE
        }
        val lp = v.layoutParams as LinearLayout.LayoutParams
        if (box.childCount > 0) lp.marginStart = (8 * resources.displayMetrics.density).toInt()
        box.addView(v, lp)
    }

    /** Bottom sheet with more about solar, battery, grid or home. */
    private fun openDetail(part: Part) {
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_detail, null)
        val dialog = panel(v)
        v.findViewById<View>(R.id.detClose).setOnClickListener { dialog.dismiss() }

        // Each part in its own colour, as on Home.
        val snapNow = prefs.snapshot
        val tint = when (part) {
            Part.SOLAR -> Tint.SOLAR; Part.GRID -> Tint.GRID; Part.HOME -> Tint.HOME
            Part.BATTERY -> if (snapNow != null && snapNow.discharging && kotlin.math.abs(snapNow.battW) > 50) Tint.BATT_OUT else Tint.BATT
        }
        val icon = when (part) { Part.SOLAR -> R.drawable.ic_sun; Part.BATTERY -> R.drawable.ic_battery; Part.GRID -> R.drawable.ic_grid; Part.HOME -> R.drawable.ic_home }
        v.findViewById<View>(R.id.detIconBg).backgroundTintList = ColorStateList.valueOf(tint.bg(v))
        v.findViewById<ImageView>(R.id.detIcon).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(tint.icon(v))
        }
        // Battery: the same state-coloured card as on Home.
        if (part == Part.BATTERY && snapNow != null) {
            val bc = v.findViewById<com.google.android.material.card.MaterialCardView>(R.id.detBatteryCard)
            bc.visibility = View.VISIBLE
            paintBatteryCard(snapNow, bc)
            bc.findViewById<BatteryBarView>(R.id.homeBattBar).apply {
                reserve = prefs.batteryReserve; text = snapNow.socText
                level = if (snapNow.soc.isNaN()) 0f else snapNow.soc.toFloat()
            }
            fillBatteryEstimate(snapNow, bc)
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
                // The time left is on the battery card below.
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
                !cloud.supportsGridStatus -> "Grid on/off status isn't available from ${prefs.server.brand}."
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
                    (t as com.google.android.material.card.MaterialCardView).apply { setCardBackgroundColor(tint.bg(v)); radius = 20 * dp }
                    t.findViewById<TextView>(R.id.statLabel).text = r.label
                    t.findViewById<TextView>(R.id.statValue).apply { text = r.value; setTextColor(tint.ink(v)); setTypeface(typeface, android.graphics.Typeface.BOLD) }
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
                        getColor(R.color.chart_battery),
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
        val sheet = LayoutInflater.from(this).inflate(R.layout.sheet_systems, null) as LinearLayout
        val hint = sheet.findViewById<TextView>(R.id.sheetHint)
        val dialog = panel(sheet)
        dialog.show()
        hint.text = "Loading your systems…"
        lifecycleScope.launch {
            try {
                val plants = repo.plants()
                hint.text = "From your ${prefs.server.brand} account. The widgets show the system you pick here."
                for (p in plants) {
                    val row = LayoutInflater.from(this@MainActivity).inflate(R.layout.item_system, sheet, false) as MaterialCardView
                    val selected = p.id == prefs.plantId
                    row.findViewById<TextView>(R.id.sysName).text = p.name
                    row.findViewById<TextView>(R.id.sysInfo).text = p.info.ifBlank { "${prefs.server.brand} system" }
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
        val emailBox = findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.signEmailBox)
        val passBox = findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.signPasswordBox)
        val server = findViewById<com.google.android.material.chip.ChipGroup>(R.id.signServer)
        val hint = findViewById<TextView>(R.id.signServerHint)
        val button = findViewById<MaterialButton>(R.id.signIn)
        val status = findViewById<TextView>(R.id.signStatus)
        val deyeBox = findViewById<View>(R.id.signDeyeBox)
        val victronBox = findViewById<View>(R.id.signVictronBox)
        val region = findViewById<MaterialButtonToggleGroup>(R.id.signRegion)
        val appId = findViewById<TextInputEditText>(R.id.signAppId)
        val appSecret = findViewById<TextInputEditText>(R.id.signAppSecret)
        val chipFor = mapOf(Server.SUNSYNK to R.id.signSunsynk, Server.INTELESS to R.id.signInteless, Server.DEYE to R.id.signDeye,
            Server.VICTRON to R.id.signVictron, Server.GROWATT to R.id.signGrowatt)
        fun selectedServer() = chipFor.entries.firstOrNull { it.value == server.checkedChipId }?.key ?: Server.SUNSYNK

        /** Shows the fields each system needs. */
        fun show(s: Server) {
            deyeBox.visibility = if (s == Server.DEYE) View.VISIBLE else View.GONE
            victronBox.visibility = if (s == Server.VICTRON) View.VISIBLE else View.GONE
            emailBox.visibility = if (s == Server.VICTRON) View.GONE else View.VISIBLE
            passBox.hint = if (s == Server.VICTRON) "VRM access token" else "Password"
            emailBox.hint = if (s == Server.GROWATT) "Growatt username" else "Email or username"
            hint.text = when (s) {
                Server.SUNSYNK -> "The Sunsynk Connect or Sunsynk Saver app."
                Server.INTELESS -> "If you sign in at pv.inteless.com."
                Server.DEYE -> "The Deye Cloud app. Deye needs a free App ID too (below)."
                Server.VICTRON -> "Victron systems with a GX device (Cerbo, Venus) on the VRM portal."
                Server.GROWATT -> "The ShinePhone app or server.growatt.com. Battery inverters (SPF, SPH, MIN/MOD) show the most."
            }
        }
        email.setText(if (prefs.server == Server.VICTRON) "" else prefs.username)
        appId.setText(prefs.deyeAppId)
        server.check(chipFor.getValue(prefs.server))
        region.check(when (prefs.deyeRegion) { DeyeRegion.US -> R.id.regionUs; DeyeRegion.APAC -> R.id.regionApac; else -> R.id.regionEu })
        show(prefs.server)
        server.setOnCheckedStateChangeListener { _, _ ->
            show(selectedServer()); status.visibility = View.GONE
            pass.setText("")   // a password for one system is never right for another
        }
        findViewById<View>(R.id.signDeyeSite).setOnClickListener {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://developer.deyecloud.com/app")))
        }
        findViewById<View>(R.id.signVictronSite).setOnClickListener {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://vrm.victronenergy.com/access-tokens")))
        }

        button.setOnClickListener {
            val chosen = selectedServer()
            val user = if (chosen == Server.VICTRON) "Victron VRM" else email.text?.toString()?.trim().orEmpty()
            val pw = pass.text?.toString()?.trim().orEmpty()
            if (user.isBlank() || pw.isBlank()) {
                status.text = when (chosen) {
                    Server.VICTRON -> "Paste your VRM access token. The box above explains where to make one."
                    Server.GROWATT -> "Enter your Growatt username and password."
                    else -> "Enter your ${chosen.brand} email and password."
                }
                status.visibility = View.VISIBLE
                return@setOnClickListener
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
                    status.text = if (e is AuthException) "Sign-in failed: ${e.message}" else (e.message ?: "Couldn't reach ${chosen.brand}")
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
            Triple(WidgetKind.ADAPTIVE, "Resizable", "2 × 1 to 4 × 3"),
            Triple(WidgetKind.CLASSIC, "Classic", "4 × 2"),
            Triple(WidgetKind.RING, "Battery ring", "4 × 2"),
            Triple(WidgetKind.FLOW, "Energy flow", "4 × 3"),
            Triple(WidgetKind.BIG, "Big battery", "2 × 2"),
            Triple(WidgetKind.STRIP, "Strip", "2 × 1"),
            Triple(WidgetKind.DOT, "Battery dot", "1 × 1")
        )
        val manager = AppWidgetManager.getInstance(this)

        // Colour choice, shared with Settings: a full-width button group like Appearance.
        val group = findViewById<MaterialButtonToggleGroup>(R.id.widgetsTheme)
        // Four buttons share one row, so "Match phone" is just "Phone" here.
        val themes = listOf(WidgetTheme.DYNAMIC to "Dynamic", WidgetTheme.AUTO to "Phone",
            WidgetTheme.LIGHT to "Light", WidgetTheme.DARK to "Dark")
        for ((theme, label) in themes) {
            if (theme == WidgetTheme.DYNAMIC && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) continue
            val b = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = View.generateViewId()
                text = label
                tag = theme
                minWidth = 0; minimumWidth = 0
                setPadding((4 * dp).toInt(), paddingTop, (4 * dp).toInt(), paddingBottom)
                isSingleLine = true
            }
            // "Match phone" is the longest label, so it gets a little more room.
            group.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT,
                if (theme == WidgetTheme.DYNAMIC) 1.3f else 1f))
        }
        group.addOnButtonCheckedListener { g, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val theme = g.findViewById<View>(id)?.tag as? WidgetTheme ?: return@addOnButtonCheckedListener
            if (prefs.widgetTheme != theme) {
                prefs.widgetTheme = theme
                Widgets.updateAll(this@MainActivity)
                renderWidgetPreviews()
            }
        }

        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.widgetsTint).apply {
            isChecked = prefs.widgetTintStatus
            setOnCheckedChangeListener { _, on -> prefs.widgetTintStatus = on; Widgets.updateAll(this@MainActivity); renderWidgetPreviews() }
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
                    Toast.makeText(this, "Long-press your home screen, then Widgets → Solar Glance", Toast.LENGTH_LONG).show()
                }
            }
            list.addView(v)
        }
        // The sky widget
        list.addView(LayoutInflater.from(this).inflate(R.layout.item_widget, list, false).apply {
            tag = "sky"
            findViewById<TextView>(R.id.wName).text = "Sky"
            findViewById<TextView>(R.id.wDesc).apply { text = "4 × 2 · resizable to 2 × 2"
                backgroundTintList = ColorStateList.valueOf(getColor(R.color.tint_solar)); setTextColor(getColor(R.color.ink_solar)) }
            findViewById<MaterialButton>(R.id.wAdd).setOnClickListener {
                if (manager.isRequestPinAppWidgetSupported) manager.requestPinAppWidget(ComponentName(this@MainActivity, SkyWidget::class.java), null, null)
                else Toast.makeText(this@MainActivity, "Long-press your home screen, then Widgets → Solar Glance", Toast.LENGTH_LONG).show()
            }
        })
        // The geyser widget, offered once Google Home is connected.
        list.addView(LayoutInflater.from(this).inflate(R.layout.item_widget, list, false).apply {
            tag = "geyser"
            findViewById<TextView>(R.id.wName).text = "Geyser"
            findViewById<TextView>(R.id.wDesc).apply { text = "2 × 2 · Google Home"
                backgroundTintList = ColorStateList.valueOf(getColor(R.color.tint_geyser)); setTextColor(getColor(R.color.ink_geyser)) }
            findViewById<MaterialButton>(R.id.wAdd).setOnClickListener {
                if (manager.isRequestPinAppWidgetSupported) manager.requestPinAppWidget(ComponentName(this@MainActivity, GeyserWidget::class.java), null, null)
                else Toast.makeText(this@MainActivity, "Long-press your home screen, then Widgets → Solar Glance", Toast.LENGTH_LONG).show()
            }
        })
        renderWidgetPreviews()
    }

    /** Natural size of each widget in dp, used to scale its preview to fit the card. */
    private val previewSize = mapOf(
        WidgetKind.CLASSIC to (320 to 150), WidgetKind.RING to (320 to 150), WidgetKind.FLOW to (300 to 224),
        WidgetKind.BIG to (160 to 160), WidgetKind.STRIP to (190 to 66), WidgetKind.DOT to (72 to 72),
        WidgetKind.ADAPTIVE to (366 to 160)
    )

    /** Draws every widget preview with the real widget layout, current readings and colours. */
    private fun renderWidgetPreviews() {
        val list = findViewById<LinearLayout>(R.id.widgetsList) ?: return
        val group = findViewById<MaterialButtonToggleGroup>(R.id.widgetsTheme)
        for (i in 0 until group.childCount) {
            val b = group.getChildAt(i)
            if (b.tag == prefs.widgetTheme && group.checkedButtonId != b.id) group.check(b.id)
        }
        val manager = AppWidgetManager.getInstance(this)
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
            if (card.tag == "sky") {
                val area = card.findViewById<android.widget.FrameLayout>(R.id.wPreview)
                area.removeAllViews()
                area.background = wall.constantState?.newDrawable()?.mutate()
                val holder = android.widget.FrameLayout(this)
                runCatching { holder.addView(SkyWidget.build(this, 260, 130).apply(applicationContext, holder)) }
                holder.addView(View(this).apply { isClickable = true }, android.widget.FrameLayout.LayoutParams(-1, -1))
                area.addView(holder, android.widget.FrameLayout.LayoutParams((260 * d).toInt(), (130 * d).toInt(), android.view.Gravity.CENTER))
                continue
            }
            if (card.tag == "geyser") {
                val show = GoogleHome.available && ghConnected && HomeRules.rules(this).isNotEmpty()
                card.visibility = if (show) View.VISIBLE else View.GONE
                if (!show) continue
                val area = card.findViewById<android.widget.FrameLayout>(R.id.wPreview)
                area.removeAllViews()
                area.background = wall.constantState?.newDrawable()?.mutate()
                val holder = android.widget.FrameLayout(this)
                runCatching { holder.addView(GeyserWidget.build(this).apply(applicationContext, holder)) }
                holder.addView(View(this).apply { isClickable = true }, android.widget.FrameLayout.LayoutParams(-1, -1))
                area.addView(holder, android.widget.FrameLayout.LayoutParams((150 * d).toInt(), (130 * d).toInt(), android.view.Gravity.CENTER))
                continue
            }
            val kind = card.tag as? WidgetKind ?: continue
            // Say which ones are already on the home screen.
            val placed = runCatching { manager.getAppWidgetIds(ComponentName(this, kind.provider)).size }.getOrDefault(0)
            val size = card.findViewById<TextView>(R.id.wDesc)
            val base = (size.getTag(R.id.widget_size_text) as? String) ?: size.text.toString().also { size.setTag(R.id.widget_size_text, it) }
            size.text = if (placed > 0) "$base · on your home screen" else base
            val area = card.findViewById<android.widget.FrameLayout>(R.id.wPreview)
            area.removeAllViews()
            area.background = wall.constantState?.newDrawable()?.mutate()
            val (w, h) = previewSize.getValue(kind)
            val k = minOf(1f, areaW / w, areaH.toFloat() / h)
            val holder = android.widget.FrameLayout(this)
            try {
                // The application context inflates plain views, as a launcher would (the activity
                // would swap in AppCompat views, which refuse some widget calls).
                if (kind == WidgetKind.ADAPTIVE) {
                    // The resizable one, shown small and medium, so it doesn't look like the battery ring.
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
                    for ((k, sz) in listOf(WidgetKind.STRIP to (190 to 66), WidgetKind.BIG to (160 to 160))) {
                        val cell = android.widget.FrameLayout(this)
                        cell.addView(Widgets.build(this, k).apply(applicationContext, cell))
                        row.addView(cell, LinearLayout.LayoutParams((sz.first * d).toInt(), (sz.second * d).toInt()).apply {
                            if (row.childCount > 0) marginStart = (16 * d).toInt() })
                    }
                    holder.addView(row)
                } else holder.addView(Widgets.build(this, kind).apply(applicationContext, holder))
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
            Toast.makeText(this, "Allow notifications for Solar Glance to get alerts", Toast.LENGTH_LONG).show()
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
        findViewById<MaterialButtonToggleGroup>(R.id.setAppTheme).addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val theme = when (id) { R.id.themeLight -> "light"; R.id.themeDark -> "dark"; else -> "phone" }
            if (theme != prefs.appTheme) {
                prefs.appTheme = theme
                SolarApp.applyTheme(theme)    // redraws the app in the new look, staying on this section
            }
        }
        findViewById<MaterialButtonToggleGroup>(R.id.setHomeSky).addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val on = id == R.id.skyOn
            if (on == prefs.homeSky) return@addOnButtonCheckedListener
            prefs.homeSky = on
            renderHome()
            scheduleSky()
            if (on && Sky.weatherStale(prefs) && !Repository.example)
                lifecycleScope.launch { Sky.refreshWeather(this@MainActivity); renderHome() }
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
        setUpSections()
        findViewById<TextView>(R.id.setAbout).text =
            "Version $version · Unofficial app, not affiliated with Sunsynk, Deye, Victron or Growatt. " +
                "Your password (or access token) is stored encrypted on this phone and only sent to ${prefs.server.brand}."
    }

    private fun renderSettings() {
        binding = true
        renderGHome()
        findViewById<TextView>(R.id.setEmail).text = prefs.username
        findViewById<TextView>(R.id.setServer).text = prefs.server.label
        findViewById<MaterialButtonToggleGroup>(R.id.setAppTheme).check(
            when (prefs.appTheme) { "light" -> R.id.themeLight; "dark" -> R.id.themeDark; else -> R.id.themePhone })
        findViewById<MaterialButtonToggleGroup>(R.id.setHomeSky).check(if (prefs.homeSky) R.id.skyOn else R.id.skyOff)
        findViewById<TextView>(R.id.setHomeSkyNote).text = if (prefs.fcLat.isNaN())
            "The sun's path across the top of Home. Add your location under Solar forecast for your real sunrise, sunset and weather."
            else "The sun's path across the top of Home, with the sky, cloud and rain for ${prefs.fcPlace.ifBlank { "your location" }}. Weather from Open-Meteo."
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
        findViewById<TextView>(R.id.aGridNote).apply {
            visibility = if (canGrid) View.GONE else View.VISIBLE
            text = "Grid off and grid back alerts aren't available with ${prefs.server.brand}, because it doesn't report grid status."
        }
        findViewById<Slider>(R.id.aLowLevel).value = prefs.alertLowLevel.toFloat().coerceIn(10f, 60f)
        findViewById<TextView>(R.id.aLowLevelText).text = "${prefs.alertLowLevel}%"
        val battery = findViewById<TextInputEditText>(R.id.setBattery)
        if (!battery.hasFocus()) battery.setText(if (prefs.batteryKwhManual > 0) "%.1f".format(prefs.batteryKwhManual) else "")
        findViewById<TextInputLayout>(R.id.setBatteryLayout).helperText = when {
            prefs.batteryKwhManual > 0 -> "All batteries together, for example 2 × 5.1 = 10.2"
            prefs.batteryKwhAuto > 0 -> "Blank uses ${prefs.server.brand}'s figure: %.1f kWh".format(prefs.batteryKwhAuto)
            prefs.server in setOf(Server.DEYE, Server.VICTRON, Server.GROWATT) -> "${prefs.server.brand} doesn't report battery size; enter yours for time estimates"
            else -> "${prefs.server.brand} didn't report one; enter yours for time estimates"
        }
        findViewById<Slider>(R.id.setReserve).value = (prefs.batteryReserve / 5 * 5).toFloat().coerceIn(0f, 60f)
        findViewById<TextView>(R.id.setReserveText).text = "${prefs.batteryReserve}%"
        renderForecastSettings()
        renderSummaries()
        binding = false
    }

    // ---------------- Customise Home ----------------

    /** The cards on Home that can be moved or hidden, in their usual order. */
    private val homeCards = linkedMapOf(
        "battery" to ("Battery" to "Level and time left"),
        *(if (GoogleHome.available) arrayOf("devices" to ("Your home" to "Google Home devices, when connected")) else arrayOf<Pair<String, Pair<String, String>>>()),
        "live" to ("Live" to "Where power is going now"),
        "totals" to ("Today's totals" to "Solar, home and share from the sun"),
        "today" to ("Today chart" to "Solar and home through the day"),
        "forecast" to ("Solar forecast" to "Today and tomorrow")
    )
    private val homeSlots = HashMap<String, LinearLayout>()
    private val homeRows = ArrayList<LinearLayout>()

    /** Puts the Home cards in the saved order and hides the ones switched off. */
    private fun arrangeHome() {
        val column = findViewById<LinearLayout>(R.id.homeColumn)
        if (homeSlots.isEmpty()) {
            val members = mapOf(
                "battery" to listOf(R.id.homeBatteryCard), "live" to listOf(R.id.homeLiveCard),
                "totals" to listOf(R.id.homeStats), "today" to listOf(R.id.homeTodayCard),
                "forecast" to listOf(R.id.homeForecastCard, R.id.fcHintCard), "devices" to listOf(R.id.homeDevicesCard))
                .filterKeys { it in homeCards }
            for ((key, ids) in members) {
                val views = ids.map { findViewById<View>(it) }
                val at = column.indexOfChild(views.first())
                val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                views.forEach { column.removeView(it); slot.addView(it) }
                column.addView(slot, at, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                homeSlots[key] = slot
            }
        }
        val order = (prefs.homeOrder.filter { it in homeCards } + homeCards.keys).distinct()
        val hidden = prefs.homeHidden
        // Take every card (and any earlier column layout) out, then put them back for this screen width.
        homeSlots.values.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        homeRows.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        homeRows.clear()
        homeSlots.values.forEach { it.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT) }
        order.forEach { homeSlots.getValue(it).visibility = if (it in hidden) View.GONE else View.VISIBLE }
        val checklist = findViewById<View>(R.id.homeChecklist)
        column.removeView(checklist)
        var at = column.indexOfChild(findViewById(R.id.homeStormChip)) + 1
        val firstAt = at
        fun row(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }.also { homeRows.add(it) }
        fun weighted(v: View, w: Float, start: Int = 0) = v.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w).apply { marginStart = start }
        }
        when {
            screenW >= 840 -> {
                // Big tablet: battery and Live on the left, the day and the forecast on the right.
                val r = row()
                val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                order.forEach { k -> (if (k == "battery" || k == "live") left else right).addView(homeSlots.getValue(k)) }
                r.addView(weighted(left, 4f)); r.addView(weighted(right, 6f, (18 * dp).toInt()))
                column.addView(r, at, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            screenW >= 600 -> {
                // Unfolded foldable or small tablet: battery and Live side by side, the rest full width.
                val pair = order.filter { (it == "battery" || it == "live") && it !in hidden }
                var paired = false
                for (k in order) {
                    if (k in pair && pair.size == 2) {
                        if (paired) continue
                        val r = row()
                        r.addView(weighted(homeSlots.getValue(pair[0]), 1f))
                        r.addView(weighted(homeSlots.getValue(pair[1]), 1f, (14 * dp).toInt()))
                        column.addView(r, at++, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                        paired = true
                    } else column.addView(homeSlots.getValue(k), at++)
                }
            }
            else -> order.forEach { column.addView(homeSlots.getValue(it), at++) }
        }
        // The setup card sits under the first card rather than first on the sky (at the top on big tablets).
        if (screenW >= 840) column.addView(checklist, firstAt)
        else {
            val firstShown = (firstAt until column.childCount).firstOrNull { column.getChildAt(it).visibility == View.VISIBLE } ?: firstAt
            column.addView(checklist, (firstShown + 1).coerceAtMost(column.childCount))
        }
        val compact = prefs.liveCompact || largeText
        flow.visibility = if (compact) View.GONE else View.VISIBLE
        findViewById<View>(R.id.homeFlowCompact).visibility = if (compact) View.VISIBLE else View.GONE
        prefs.snapshot?.let { renderCompactFlow(it) }
    }

    private fun openCustomise() {
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_customise, null)
        val dialog = panel(v)
        val order = (prefs.homeOrder.filter { it in homeCards } + homeCards.keys).distinct().toMutableList()
        val hidden = prefs.homeHidden.toMutableSet()
        fun save() { prefs.homeOrder = order; prefs.homeHidden = hidden; arrangeHome() }

        val list = v.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.csList)
        list.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        lateinit var touch: androidx.recyclerview.widget.ItemTouchHelper
        class Holder(val view: View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view)
        val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<Holder>() {
            override fun getItemCount() = order.size
            override fun onCreateViewHolder(parent: android.view.ViewGroup, type: Int) =
                Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_home_card, parent, false))
            @android.annotation.SuppressLint("ClickableViewAccessibility")
            override fun onBindViewHolder(h: Holder, pos: Int) {
                val key = order[pos]
                val (title, sub) = homeCards.getValue(key)
                h.view.findViewById<TextView>(R.id.hcTitle).text = title
                val (icn, tint) = when (key) {
                    "battery" -> R.drawable.ic_battery to Tint.BATT; "devices" -> R.drawable.ic_home to Tint.HOME
                    "live" -> R.drawable.ic_bolt to Tint.BATT; "totals" -> R.drawable.ic_sun to Tint.SUN
                    "today" -> R.drawable.ic_nav_history to Tint.PRIMARY; else -> R.drawable.ic_sun to Tint.SOLAR
                }
                h.view.findViewById<ImageView>(R.id.hcIcon).apply { setImageResource(icn); Tiles.paint(this, tint) }
                h.view.findViewById<TextView>(R.id.hcSub).text = sub
                val sw = h.view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.hcShow)
                sw.setOnCheckedChangeListener(null)
                sw.isChecked = key !in hidden
                sw.contentDescription = "Show $title"
                sw.setOnCheckedChangeListener { _, on -> if (on) hidden.remove(key) else hidden.add(key); save() }
                h.view.findViewById<View>(R.id.hcHandle).setOnTouchListener { _, e ->
                    if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) touch.startDrag(h)
                    false
                }
                // Without dragging (TalkBack, switch access): move up or down from the actions menu.
                @Suppress("UNCHECKED_CAST")
                (h.view.tag as? List<Int>)?.forEach { androidx.core.view.ViewCompat.removeAccessibilityAction(h.view, it) }
                val ids = ArrayList<Int>()
                if (pos > 0) ids += androidx.core.view.ViewCompat.addAccessibilityAction(h.view, "Move $title up") { _, _ ->
                    java.util.Collections.swap(order, pos, pos - 1); notifyDataSetChanged(); save(); true }
                if (pos < order.size - 1) ids += androidx.core.view.ViewCompat.addAccessibilityAction(h.view, "Move $title down") { _, _ ->
                    java.util.Collections.swap(order, pos, pos + 1); notifyDataSetChanged(); save(); true }
                h.view.tag = ids
            }
        }
        touch = androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN, 0) {
            override fun onMove(rv: androidx.recyclerview.widget.RecyclerView, a: androidx.recyclerview.widget.RecyclerView.ViewHolder,
                                b: androidx.recyclerview.widget.RecyclerView.ViewHolder): Boolean {
                val from = a.bindingAdapterPosition; val to = b.bindingAdapterPosition
                java.util.Collections.swap(order, from, to)
                adapter.notifyItemMoved(from, to)
                return true
            }
            override fun onSwiped(vh: androidx.recyclerview.widget.RecyclerView.ViewHolder, dir: Int) {}
            override fun isLongPressDragEnabled() = true
            override fun clearView(rv: androidx.recyclerview.widget.RecyclerView, vh: androidx.recyclerview.widget.RecyclerView.ViewHolder) {
                super.clearView(rv, vh); vh.itemView.elevation = 0f; save(); adapter.notifyDataSetChanged()
            }
            override fun onSelectedChanged(vh: androidx.recyclerview.widget.RecyclerView.ViewHolder?, state: Int) {
                super.onSelectedChanged(vh, state)
                if (state == androidx.recyclerview.widget.ItemTouchHelper.ACTION_STATE_DRAG) vh?.itemView?.elevation = 8 * resources.displayMetrics.density
            }
        })
        list.adapter = adapter
        touch.attachToRecyclerView(list)
        list.addItemDecoration(object : androidx.recyclerview.widget.RecyclerView.ItemDecoration() {
            override fun getItemOffsets(out: android.graphics.Rect, view: View, parent: androidx.recyclerview.widget.RecyclerView,
                                        state: androidx.recyclerview.widget.RecyclerView.State) { out.bottom = (2 * resources.displayMetrics.density).toInt() }
        })
        list.clipToOutline = true
        list.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, o: android.graphics.Outline) =
                o.setRoundRect(0, 0, view.width, view.height, 16 * resources.displayMetrics.density)
        }

        val live = v.findViewById<MaterialButtonToggleGroup>(R.id.csLive)
        live.check(if (prefs.liveCompact) R.id.csLiveCompact else R.id.csLiveFull)
        live.addOnButtonCheckedListener { _, id, checked -> if (checked) { prefs.liveCompact = id == R.id.csLiveCompact; arrangeHome() } }
        v.findViewById<View>(R.id.csReset).setOnClickListener {
            order.clear(); order.addAll(homeCards.keys); hidden.clear()
            prefs.liveCompact = false; live.check(R.id.csLiveFull)
            adapter.notifyDataSetChanged(); save()
        }
        dialog.show()
    }

    /** The Live diagram as one row of four (or a list, with large text). Each part opens its details. */
    private fun renderCompactFlow(s: Snapshot) {
        val box = findViewById<LinearLayout>(R.id.homeFlowCompact)
        if (box.visibility != View.VISIBLE) return
        box.removeAllViews()
        val list = largeText
        box.orientation = if (list) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val gridUp = prefs.gridUp
        data class Cell(val part: Part, val icon: Int, val color: Int, val value: String, val label: String)
        val cells = listOf(
            Cell(Part.SOLAR, R.drawable.ic_sun, R.color.chart_solar, Snapshot.power(s.pvW), "Solar"),
            Cell(Part.BATTERY, R.drawable.ic_battery, R.color.chart_battery, s.socText,
                when { s.charging -> "Charging ${Snapshot.power(kotlin.math.abs(s.battW))}"; s.discharging -> "Using ${Snapshot.power(kotlin.math.abs(s.battW))}"; else -> "Battery idle" }),
            Cell(Part.GRID, if (gridUp == false) R.drawable.ic_plug_off else R.drawable.ic_grid, R.color.chart_grid,
                if (gridUp == false) "Off" else Snapshot.power(kotlin.math.abs(s.gridW)),
                when { gridUp == false -> "Grid is off"; s.exporting -> "Selling"; s.importing -> "Buying"; else -> "Grid" }),
            Cell(Part.HOME, R.drawable.ic_home, R.color.chart_home, Snapshot.power(s.loadW), "Home using"))
        val dp = resources.displayMetrics.density
        for (c in cells) {
            val v = LayoutInflater.from(this).inflate(R.layout.item_flow_cell, box, false) as LinearLayout
            val color = getColor(c.color)
            v.findViewById<View>(R.id.fcellDot).backgroundTintList = ColorStateList.valueOf((color and 0x00FFFFFF) or (0x33 shl 24))
            v.findViewById<android.widget.ImageView>(R.id.fcellIcon).apply { setImageResource(c.icon); imageTintList = ColorStateList.valueOf(color) }
            v.findViewById<TextView>(R.id.fcellValue).text = c.value
            v.findViewById<TextView>(R.id.fcellLabel).text = c.label
            v.contentDescription = "${c.part.title}: ${c.value}, ${c.label}. Opens details"
            v.setOnClickListener { openDetail(c.part) }
            Motion.press(v)
            if (list) {
                v.orientation = LinearLayout.HORIZONTAL
                v.gravity = android.view.Gravity.CENTER_VERTICAL
                v.setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
                val t = v.findViewById<LinearLayout>(R.id.fcellText)
                t.gravity = android.view.Gravity.START
                (t.layoutParams as LinearLayout.LayoutParams).apply { marginStart = (14 * dp).toInt(); width = 0; weight = 1f }
                box.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            } else box.addView(v)
        }
    }

    // ---------------- First-run checklist ----------------

    private fun renderChecklist() {
        val card = findViewById<View>(R.id.homeChecklist)
        val signedIn = prefs.isSignedIn || Repository.example
        data class Step(val title: String, val sub: String, val done: Boolean, val action: String, val go: () -> Unit)
        val anyAlert = prefs.alertLow || prefs.alertGridOff || prefs.alertGridBack || prefs.alertOffline || prefs.alertSummary
        val steps = listOf(
            Step("Sign in", "Your inverter's monitoring account", signedIn, "Sign in") { showSignIn() },
            Step("Battery size", if (prefs.batteryKwh > 0) "%.1f kWh".format(prefs.batteryKwh) else "For time-left estimates",
                prefs.batteryKwh > 0, "Set") { openSection("Battery") },
            Step("Battery stops at", "Your inverter's lowest level", prefs.reserveSet, "Set") { openSection("Battery") },
            Step("Solar forecast", "Charge estimates use it", Forecasts.isSetUp(prefs), "Set up") { openSection("Forecast") },
            Step("Add a widget", "Battery on your home screen", Widgets.anyPlaced(this), "Add") { pinWidget() },
            Step("Alerts", "Battery low, grid off", anyAlert, "Choose") { openSection("Alerts") })
        val done = steps.count { it.done }
        if (prefs.checklistHidden || done == steps.size || !signedIn) { card.visibility = View.GONE; return }
        card.visibility = View.VISIBLE
        findViewById<TextView>(R.id.homeChecklistCount).text = "$done/${steps.size}"
        findViewById<com.google.android.material.progressindicator.CircularProgressIndicator>(R.id.homeChecklistBar)
            .apply { max = steps.size; setProgressCompat(done, false) }
        // What's left, in a few words: "Battery cut-off, a widget and alerts to go".
        val short = mapOf("Sign in" to "signing in", "Battery size" to "battery size", "Battery stops at" to "battery cut-off",
            "Solar forecast" to "solar forecast", "Add a widget" to "a widget", "Alerts" to "alerts")
        val left = steps.filter { !it.done }.map { short[it.title] ?: it.title.lowercase() }
        val words = if (left.size > 1) left.dropLast(1).joinToString(", ") + " and " + left.last() else left.firstOrNull().orEmpty()
        findViewById<TextView>(R.id.homeChecklistLeft).text = words.replaceFirstChar { it.uppercase() } + " to go"
        findViewById<View>(R.id.homeChecklistHead).contentDescription = "Finish setting up: $done of ${steps.size} done. $words to go."
        findViewById<View>(R.id.homeChecklistBody).visibility = if (checklistOpen) View.VISIBLE else View.GONE
        val box = findViewById<LinearLayout>(R.id.homeChecklistSteps)
        box.removeAllViews()
        val dp = resources.displayMetrics.density
        // Finished steps share one line; the ones left each get a row with a button.
        steps.filter { it.done }.takeIf { it.isNotEmpty() }?.let { finished ->
            box.addView(TextView(this).apply {
                text = "✓  " + finished.joinToString(" · ") { it.title }
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setTextColor(getColor(R.color.chart_battery))
                setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
                contentDescription = "Done: " + finished.joinToString(", ") { it.title }
            })
        }
        for (st in steps.filter { !it.done }) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = (48 * dp).toInt()
            }
            val icon = android.widget.ImageView(this).apply {
                setImageResource(if (st.done) R.drawable.ic_check else R.drawable.circle)
                imageTintList = ColorStateList.valueOf(if (st.done) getColor(R.color.chart_battery)
                    else MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(icon, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()))
            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            text.addView(TextView(this).apply {
                this.text = st.title
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                if (st.done) { alpha = 0.6f; paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG }
            })
            if (!st.done) text.addView(TextView(this).apply {
                this.text = st.sub
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            })
            row.addView(text, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (14 * dp).toInt() })
            if (!st.done) row.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                this.text = st.action
                minWidth = 0; minimumWidth = 0
                contentDescription = "${st.action}: ${st.title}"
                setOnClickListener { st.go() }
            })
            row.contentDescription = if (st.done) "${st.title}: done" else null
            box.addView(row)
        }
    }

    /** Asks the launcher to add the battery ring widget; falls back to the Widgets tab. */
    private fun pinWidget() {
        val m = android.appwidget.AppWidgetManager.getInstance(this)
        if (m.isRequestPinAppWidgetSupported) {
            m.requestPinAppWidget(android.content.ComponentName(this, RingWidget::class.java), null, null)
        } else {
            showPage(R.id.navWidgets)
            Toast.makeText(this, "Touch and hold your home screen, then choose Widgets", Toast.LENGTH_LONG).show()
        }
    }

    // ---------------- Settings sections ----------------

    private val sectionKeys = listOf("System", "Battery", "Forecast", "GHome", "Appearance", "Widgets", "Alerts", "Watch", "About")
        .filter { it != "GHome" || GoogleHome.available }
    private fun secView(key: String, suffix: String = ""): View =
        findViewById(resources.getIdentifier("sec$key$suffix", "id", packageName))

    private val saveBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(Backup.export(this).toByteArray()) }
            Toast.makeText(this, "Settings saved. Passwords aren't included.", Toast.LENGTH_LONG).show()
        } catch (e: Exception) { Toast.makeText(this, "Couldn't save: ${e.message}", Toast.LENGTH_LONG).show() }
    }
    private val loadBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: return@registerForActivityResult
            val n = Backup.restore(this, text)
            Toast.makeText(this, "Restored $n settings", Toast.LENGTH_LONG).show()
            renderSettings(); renderHome(); arrangeHome()
            Scheduler.schedulePeriodic(this); Widgets.updateAll(this)
            SolarApp.applyTheme(prefs.appTheme)
        } catch (e: Exception) { Toast.makeText(this, "Couldn't restore: ${e.message}", Toast.LENGTH_LONG).show() }
    }

    /** Each section opens and closes when its row is tapped; the row shows a one-line summary. */
    private fun setUpSections() {
        // A build without Google's Home APIs SDK doesn't offer Google Home at all.
        if (!GoogleHome.available) listOf(secView("GHome"), secView("GHome", "Body")).forEach { (it.parent as? ViewGroup)?.removeView(it) }
        for (key in sectionKeys) {
            val head = secView(key); val body = secView(key, "Body"); val chev = secView(key, "Chev")
            head.setOnClickListener {
                val open = sectionOpen[key] != true
                sectionOpen[key] = open
                springSection(key, body, open)
                Motion.spring(chev, androidx.dynamicanimation.animation.DynamicAnimation.ROTATION, if (open) 180f else 0f, 0.6f, 600f)
                shapeHead(key, open)
                androidx.core.view.ViewCompat.setStateDescription(head, if (open) "expanded" else "collapsed")
                if (open && key == "Watch") findWatch()
            }
            androidx.core.view.ViewCompat.setStateDescription(head, "collapsed")
        }
        findViewById<View>(R.id.helpBattery).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("What should I enter?")
                .setMessage("Add up the size of all your batteries, as printed on them or in their manual.\n\n" +
                    "For example, two 5.1 kWh batteries: 2 × 5.1 = 10.2 kWh.\n\n" +
                    "Enter the full size, not the usable part. If your inverter stops the battery at, say, 25%, set that " +
                    "under \"Battery stops at\" instead, and the time left counts down to that level.\n\n" +
                    "Leave it blank to use the size your monitoring service reports, if it reports one.")
                .setPositiveButton("OK", null).show()
        }
        findViewById<View>(R.id.helpReserve).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Battery stops at")
                .setMessage("Inverters keep some charge back so the battery isn't run flat. It's often called the shutdown, " +
                    "low battery or \"battery capacity\" setting in the inverter's System Mode, and is usually between 10% and 30%.\n\n" +
                    "Set the same level here, and \"time left\" counts down to it instead of 0%.")
                .setPositiveButton("OK", null).show()
        }
        findViewById<View>(R.id.setCheckUpdate).setOnClickListener { b ->
            (b as MaterialButton).text = "Checking…"
            lifecycleScope.launch {
                val newer = UpdateCheck.newerBuild(this@MainActivity)
                b.text = "Check for updates"
                if (newer == null) Toast.makeText(this@MainActivity, "You have the latest version", Toast.LENGTH_SHORT).show()
                else {
                    findViewById<TextView>(R.id.homeUpdateText).text = "Update available: build $newer"
                    findViewById<View>(R.id.homeUpdateCard).visibility = View.VISIBLE
                    MaterialAlertDialogBuilder(this@MainActivity).setTitle("Update available")
                        .setMessage("Build $newer is ready on GitHub.")
                        .setPositiveButton("Get it") { _, _ -> findViewById<View>(R.id.homeUpdateButton).performClick() }
                        .setNegativeButton("Later", null).show()
                }
            }
        }
        findViewById<View>(R.id.setBackupSave).setOnClickListener { saveBackup.launch("solar-widget-settings.json") }
        findViewById<View>(R.id.setBackupLoad).setOnClickListener { loadBackup.launch(arrayOf("application/json", "text/plain", "*/*")) }
        findViewById<View>(R.id.setWatchHow).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/LloydMiller1469/solar-widget#wear-os-watch")))
        }
        if (screenW >= 840) twoPaneSettings() else groupSettings()
    }

    /** The sections in three groups, like Android's own Settings. */
    private val settingGroups = listOf(
        "Your system" to listOf("System", "Battery", "Forecast"),
        "Your home" to listOf("GHome"),
        "On your phone and watch" to listOf("Appearance", "Widgets", "Alerts", "Watch"),
        "More" to listOf("About"))
        .map { (title, keys) -> title to keys.filter { it in sectionKeys } }.filter { it.second.isNotEmpty() }
    private val groupCorners = mutableMapOf<String, Pair<Float, Float>>()

    private fun groupLabel(text: String, top: Int) = TextView(this).apply {
        this.text = text
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
        setTextColor(MaterialColors.getColor(this@MainActivity, androidx.appcompat.R.attr.colorPrimary, Color.BLACK))
        setPaddingRelative((16 * dp).toInt(), top, (16 * dp).toInt(), (8 * dp).toInt())
        androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
    }

    private fun corners(top: Float, bottom: Float) = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)

    /** Phones: each group is a stack of rounded blocks, big corners at the ends and small ones between. */
    private fun groupSettings() {
        val column = secView("System").parent as LinearLayout
        val container = MaterialColors.getColor(column, com.google.android.material.R.attr.colorSurfaceContainer)
        val surface = MaterialColors.getColor(column, com.google.android.material.R.attr.colorSurface)
        // The blocks replace the lines between sections.
        for (i in column.childCount - 1 downTo 0) if (column.getChildAt(i).javaClass == View::class.java) column.removeViewAt(i)
        var at = column.indexOfChild(secView("System"))
        val big = 24 * dp; val small = 4 * dp
        settingGroups.forEachIndexed { g, (title, keys) ->
            column.addView(groupLabel(title, ((if (g == 0) 4 else 20) * dp).toInt()), at++)
            keys.forEachIndexed { i, key ->
                val head = secView(key); val body = secView(key, "Body")
                column.removeView(head); column.removeView(body)
                val top = if (i == 0) big else small
                val bottom = if (i == keys.lastIndex) big else small
                groupCorners[key] = top to bottom
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = android.graphics.drawable.GradientDrawable().apply { setColor(container); cornerRadii = corners(top, bottom) }
                    clipToOutline = true
                }
                head.setPaddingRelative((16 * dp).toInt(), head.paddingTop, (12 * dp).toInt(), head.paddingBottom)
                body.setPaddingRelative((12 * dp).toInt(), body.paddingTop, (12 * dp).toInt(), body.paddingBottom)
                box.addView(head); box.addView(body)
                column.addView(box, at++, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = if (i == 0) 0 else (2 * dp).toInt() })
                // Cards inside a block would vanish into it, so they take the page colour instead.
                fun recolour(v: View) {
                    if (v is MaterialCardView && v.cardBackgroundColor.defaultColor == container) v.setCardBackgroundColor(surface)
                    if (v is ViewGroup) for (c in 0 until v.childCount) recolour(v.getChildAt(c))
                }
                recolour(body)
                shapeHead(key, false)
            }
        }
    }

    /** The press ripple follows the block's corners (older Android can't clip it to them). */
    private fun shapeHead(key: String, open: Boolean) {
        val (top, bottom) = groupCorners[key] ?: return
        val highlight = MaterialColors.getColor(secView(key), androidx.appcompat.R.attr.colorControlHighlight)
        val mask = android.graphics.drawable.GradientDrawable().apply { setColor(Color.WHITE); cornerRadii = corners(top, if (open) 0f else bottom) }
        secView(key).background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(highlight), null, mask)
    }

    private val sectionTitles = mapOf("System" to "System", "Battery" to "Battery", "Forecast" to "Solar forecast", "GHome" to "Google Home", "Appearance" to "Appearance", "Widgets" to "Widgets",
        "Alerts" to "Alerts", "Watch" to "Watch", "About" to "About and updates")
    private var twoPane = false

    /** Big screens: the sections in a list on the left, the open one on the right. */
    private fun twoPaneSettings() {
        val column = secView("System").parent as LinearLayout
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPaddingRelative((28 * dp).toInt(), (6 * dp).toInt(), 0, 0) }
        val paneTitle = TextView(this).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
            setPadding(0, 0, 0, (10 * dp).toInt())
        }
        pane.addView(paneTitle)
        val at = column.indexOfChild(secView("System"))
        val sc = MaterialColors.getColor(column, com.google.android.material.R.attr.colorSecondaryContainer)
        for (key in sectionKeys) {
            val head = secView(key); val body = secView(key, "Body")
            secView(key, "Chev").visibility = View.GONE        // (look it up while it's still on screen)
            val divider = column.getChildAt(column.indexOfChild(body) + 1)
            if (divider != null && divider !is LinearLayout) column.removeView(divider)
            column.removeView(head); column.removeView(body)
            head.background = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.pill)?.mutate()
            head.foreground = androidx.core.content.ContextCompat.getDrawable(this,
                android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
            (head.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = (2 * dp).toInt()
            settingGroups.indexOfFirst { it.second.first() == key }.takeIf { it >= 0 }?.let { g ->
                list.addView(groupLabel(settingGroups[g].first, ((if (g == 0) 4 else 18) * dp).toInt()))
            }
            list.addView(head)
            body.visibility = View.GONE
            pane.addView(body)
        }
        row.addView(list, LinearLayout.LayoutParams((360 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
        // A thin line between the panes.
        row.addView(View(this).apply { setBackgroundColor(MaterialColors.getColor(column, com.google.android.material.R.attr.colorOutlineVariant)) },
            LinearLayout.LayoutParams((1 * dp).toInt(), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginStart = (12 * dp).toInt() })
        row.addView(pane, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(row, at)
        twoPane = true
        fun select(key: String) {
            for (k in sectionKeys) {
                secView(k).backgroundTintList = ColorStateList.valueOf(if (k == key) sc else Color.TRANSPARENT)
                secView(k, "Body").visibility = if (k == key) View.VISIBLE else View.GONE
                androidx.core.view.ViewCompat.setStateDescription(secView(k), if (k == key) "selected" else "")
            }
            paneTitle.text = sectionTitles[key]
            if (key == "Watch") findWatch()
        }
        for (key in sectionKeys) secView(key).setOnClickListener { select(key) }
        select("System")
    }

    /** Opens one section, for shortcuts from the setup checklist. */
    private fun openSection(key: String) {
        showPage(R.id.navSettings)
        if (twoPane) { secView(key).performClick(); return }
        if (sectionOpen[key] != true) secView(key).performClick()
        secView(key).post {
            val scroll = pages.getValue(R.id.navSettings) as? androidx.core.widget.NestedScrollView ?: return@post
            val r = android.graphics.Rect(); secView(key).getDrawingRect(r)
            scroll.offsetDescendantRectToMyCoords(secView(key), r)
            scroll.smoothScrollTo(0, (r.top - 12 * dp).toInt().coerceAtLeast(0))
        }
    }

    private fun findWatch() {
        val status = findViewById<TextView>(R.id.setWatchStatus)
        try {
            com.google.android.gms.wearable.Wearable.getNodeClient(this).connectedNodes
                .addOnSuccessListener { nodes ->
                    watchName = nodes.firstOrNull()?.displayName
                    status.text = watchName?.let { "$it is connected" } ?: "No watch connected"
                    renderSummaries()
                }
                .addOnFailureListener { status.text = "Watches need Google Play services"; watchName = null; renderSummaries() }
        } catch (e: Exception) { status.text = "Watches need Google Play services" }
    }
    private var watchName: String? = null

    private fun renderSummaries() {
        fun sum(key: String, text: String) { (secView(key, "Sum") as TextView).text = text }
        // The system card at the top: plant, battery and panels, and whether readings are arriving.
        findViewById<View>(R.id.setStatusCard)?.let { card ->
            card.visibility = if (prefs.isSignedIn) View.VISIBLE else View.GONE
            findViewById<TextView>(R.id.setStatusName).text = prefs.plantName.ifBlank { "My home" }
            findViewById<TextView>(R.id.setStatusSub).text = listOfNotNull(prefs.server.brand,
                prefs.batteryKwh.takeIf { it > 0 }?.let { "%.1f kWh battery".format(it) },
                prefs.fcKwp.takeIf { it > 0 }?.let { "%.1f kWp".format(it) }).joinToString(" · ")
            val age = prefs.snapshot?.let { System.currentTimeMillis() - it.fetchedAt }
            findViewById<TextView>(R.id.setStatusChip).apply {
                val online = age != null && age < 40 * 60_000L
                text = if (online) "Online" else if (age == null) "No readings yet" else "No new readings"
                setTextColor(getColor(if (online) R.color.ink_batt else R.color.ink_red))
            }
        }
        val every = when (prefs.intervalMinutes) { 60 -> "every hour"; else -> "every ${prefs.intervalMinutes} min" }
        sum("System", if (!prefs.isSignedIn) "Not signed in" else "${prefs.server.brand} · $every")
        val kwh = prefs.batteryKwh
        sum("Battery", (if (kwh > 0) "%.1f kWh".format(kwh) else "Size not set") + " · stops at ${prefs.batteryReserve}%")
        sum("Forecast", if (!prefs.fcEnabled) "Off" else when (prefs.fcSource) {
            FcSource.SOLCAST -> "Solcast"
            else -> (if (prefs.fcKwp > 0) "%.1f kWp · ".format(prefs.fcKwp) else "") + "Forecast.Solar"
        })
        if (GoogleHome.available) sum("GHome", ghSummary())
        sum("Appearance", when (prefs.appTheme) { "light" -> "Light"; "dark" -> "Dark"; else -> "Match phone" })
        val placed = WidgetKind.entries.sumOf { android.appwidget.AppWidgetManager.getInstance(this)
            .getAppWidgetIds(android.content.ComponentName(this, it.provider)).size }
        val theme = when (prefs.widgetTheme) { WidgetTheme.DYNAMIC -> "Dynamic"; WidgetTheme.LIGHT -> "Light"; WidgetTheme.DARK -> "Dark"; else -> "Match phone" }
        sum("Widgets", (if (placed == 0) "None placed" else "$placed placed") + " · $theme")
        val on = listOfNotNull(
            "battery low".takeIf { prefs.alertLow }, "grid off".takeIf { prefs.alertGridOff },
            "grid back".takeIf { prefs.alertGridBack }, "countdown".takeIf { prefs.outageCountdown },
            "offline".takeIf { prefs.alertOffline }, "summary".takeIf { prefs.alertSummary })
        sum("Alerts", if (on.isEmpty()) "All off" else "${on.size} on")
        sum("Watch", watchName?.let { "$it connected" } ?: "Wear OS tiles")
        sum("About", "Version " + packageManager.getPackageInfo(packageName, 0).versionName)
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
