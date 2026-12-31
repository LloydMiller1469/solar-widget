package com.solarwidget.sunsynk

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.LocalDate

/** The History tab: day power curves and battery level, or month/year/total energy bars. */
class HistoryPage(private val activity: AppCompatActivity, private val root: View) {
    private val repo = Repository(activity)
    private val dateText: TextView = root.findViewById(R.id.histDate)
    private val prev: MaterialButton = root.findViewById(R.id.histPrev)
    private val next: MaterialButton = root.findViewById(R.id.histNext)
    private val periodGroup: MaterialButtonToggleGroup = root.findViewById(R.id.histPeriod)
    private val chartTitle: TextView = root.findViewById(R.id.histChartTitle)
    private val legend: ChipGroup = root.findViewById(R.id.histLegend)
    private val line: LineChartView = root.findViewById(R.id.histLine)
    private val bar: BarChartView = root.findViewById(R.id.histBar)
    private val loading: View = root.findViewById(R.id.histLoading)
    private val socCard: View = root.findViewById(R.id.histSocCard)
    private val socNow: TextView = root.findViewById(R.id.histSocNow)
    private val soc: LineChartView = root.findViewById(R.id.histSoc)
    private val socEst: TextView = root.findViewById(R.id.histSocEst)
    private val totals: LinearLayout = root.findViewById(R.id.histTotals)
    private val error: TextView = root.findViewById(R.id.histError)
    private val compare: com.google.android.material.materialswitch.MaterialSwitch = root.findViewById(R.id.histCompare)
    private val compareNote: TextView = root.findViewById(R.id.histCompareNote)
    private val swipeHint: TextView = root.findViewById(R.id.histSwipeHint)
    private val chartIcon: android.widget.ImageView = root.findViewById(R.id.histChartIcon)
    private val extra: LinearLayout = root.findViewById(R.id.histExtra)
    /** The day before, for the "vs yesterday" comparison. */
    private var prevData: List<HistSeries> = emptyList()

    private var date = HistoryDate(Period.DAY, LocalDate.now())
    private var data: List<HistSeries> = emptyList()
    private val prefs = Prefs(activity)
    // Lines the user has switched off; remembered between visits.
    private val hidden = HashSet<String>(prefs.hiddenSeries)
    private var job: Job? = null
    private var loadedOnce = false

    init {
        line.unit = "kW"
        bar.unit = "kWh"
        soc.percent = true
        prev.setOnClickListener { date = date.previous(); load() }
        next.setOnClickListener { if (date.hasNext()) { date = date.next(); load() } }
        compare.isChecked = prefs.compareYesterday
        compare.setOnCheckedChangeListener { _, on -> prefs.compareYesterday = on; load() }


        periodGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val p = when (id) {
                R.id.pMonth -> Period.MONTH
                R.id.pYear -> Period.YEAR
                R.id.pTotal -> Period.TOTAL
                else -> Period.DAY
            }
            if (p != date.period) { date = HistoryDate(p, LocalDate.now()); load() }
        }
    }

    // Swipe left or right anywhere except on a chart (where a finger reads values) for the next or previous day.
    private val swipe = android.view.GestureDetector(activity, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
            if (e1 == null || date.period == Period.TOTAL) return false
            if (kotlin.math.abs(vx) < 600 || kotlin.math.abs(e2.x - e1.x) < 2 * kotlin.math.abs(e2.y - e1.y)) return false
            if (listOf(line, bar, soc, legend.parent as View).any { it.isShown && inside(it, e1) }) return false
            if (vx < 0) { if (date.hasNext()) { date = date.next(); load() } } else { date = date.previous(); load() }
            // Once someone has swiped a few times, the hint has done its job.
            val sp = activity.getSharedPreferences("solarwidget", android.content.Context.MODE_PRIVATE)
            sp.edit().putInt("historySwipes", sp.getInt("historySwipes", 0) + 1).apply()
            return true
        }
    })
    private fun inside(v: View, e: android.view.MotionEvent): Boolean {
        val r = android.graphics.Rect(); v.getGlobalVisibleRect(r)
        return r.contains(e.rawX.toInt(), e.rawY.toInt())
    }
    /** Every touch on the History tab passes through here (from the activity). */
    fun onTouch(ev: android.view.MotionEvent) { swipe.onTouchEvent(ev) }

    /** Called when the tab is shown. */
    fun onShow() {
        if (compare.isChecked != prefs.compareYesterday) compare.isChecked = prefs.compareYesterday  // reloads
        if (!loadedOnce) load()
    }

    fun reset() { loadedOnce = false; data = emptyList(); date = HistoryDate(Period.DAY, LocalDate.now()) }

    fun load() {
        loadedOnce = true
        updateHeader()
        job?.cancel()
        loading.visibility = View.VISIBLE
        error.visibility = View.GONE
        job = activity.lifecycleScope.launch {
            try {
                data = Energy.sorted(repo.history(date))
                prevData = if (date.period == Period.DAY && prefs.compareYesterday)
                    runCatching { Energy.sorted(repo.history(date.previous())) }.getOrDefault(emptyList()) else emptyList()
                render()
            } catch (e: Exception) {
                data = emptyList()
                render()
                error.text = "Couldn't load history: ${e.message ?: "no connection"}"
                error.visibility = View.VISIBLE
            } finally {
                loading.visibility = View.GONE
            }
        }
    }

    private fun updateHeader() {
        dateText.text = date.title()
        val nav = date.period != Period.TOTAL
        prev.visibility = if (nav) View.VISIBLE else View.INVISIBLE
        next.visibility = if (nav) View.VISIBLE else View.INVISIBLE
        next.isEnabled = date.hasNext()
        next.alpha = if (date.hasNext()) 1f else 0.35f
        compare.visibility = if (date.period == Period.DAY) View.VISIBLE else View.GONE
        val swiped = activity.getSharedPreferences("solarwidget", android.content.Context.MODE_PRIVATE).getInt("historySwipes", 0) >= 3
        swipeHint.visibility = if (nav && !swiped) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.histSignNote)?.visibility = if (date.period == Period.DAY) View.VISIBLE else View.GONE
        swipeHint.text = when (date.period) {
            Period.MONTH -> "Swipe left or right for other months"
            Period.YEAR -> "Swipe left or right for other years"
            else -> "Swipe left or right for other days"
        }
    }

    private fun render() {
        val isDay = date.period == Period.DAY
        chartTitle.text = if (isDay) "Power (kW)" else "Energy (kWh)"
        chartIcon.setImageResource(if (isDay) R.drawable.ic_bolt else R.drawable.ic_sun)
        extra.removeAllViews(); extra.visibility = View.GONE
        line.visibility = if (isDay) View.VISIBLE else View.GONE
        bar.visibility = if (isDay) View.GONE else View.VISIBLE
        val main = data.filter { it.role != Role.SOC }
        buildLegend(main)
        totals.removeAllViews()
        if (isDay) renderDay(main) else renderBars(main)
    }

    private fun renderDay(main: List<HistSeries>) {
        val today = date.day == LocalDate.now()
        line.showNow = today
        line.emptyText = if (today) "No readings yet today" else "No readings for this day"
        val pts = main.associateWith { Energy.dayPoints(it) }
        line.setLines(dayLines(main))

        val socSeries = data.firstOrNull { it.role == Role.SOC }
        if (socSeries == null) {
            socCard.visibility = View.GONE
        } else {
            socCard.visibility = View.VISIBLE
            val (xs, ys) = Energy.dayPoints(socSeries)
            val primary = activity.getColor(R.color.chart_battery)
            soc.emptyText = "No battery readings"
            // Today: a dashed estimate for the rest of the day and a line at the cut-off level.
            val (lines, est) = if (today) ChargeForecast.batteryLines(prefs, xs, ys, primary,
                MaterialColors.getColor(soc, com.google.android.material.R.attr.colorOutline))
                else listOf(LineChartView.Line("Battery", primary, xs, ys, true)) to null
            soc.setLines(lines, 0f to 100f)
            socNow.text = if (ys.isEmpty()) "" else "${ys.last().toInt()}%" + if (today) " now" else " at end of day"
            socEst.text = est?.let { "┄ $it" }
            socEst.visibility = if (est != null) View.VISIBLE else View.GONE
        }

        // Yesterday's totals, for "▲ 16% on yesterday" under today's.
        fun prevKwh(role: Role) = prevData.firstOrNull { it.role == role }?.let { val (x, y) = Energy.dayPoints(it); Energy.kwh(x, y) }
        fun change(now: Float, before: Float?): String? {
            if (before == null || before < 0.1f) return null
            val pct = ((now / before - 1) * 100).toInt()
            return when { pct > 0 -> "▲ $pct% on yesterday"; pct < 0 -> "▼ ${-pct}% on yesterday"; else -> "Same as yesterday" }
        }
        // Tinted tiles: solar, home, grid in and how much of the house ran on the sun.
        val solarKwh = main.firstOrNull { it.role == Role.SOLAR }?.let { val (xs, ys) = pts.getValue(it); Energy.kwh(xs, ys) }
        val peak = main.firstOrNull { it.role == Role.SOLAR }?.let { pts.getValue(it).second.maxOrNull() }
        val homeKwh = main.firstOrNull { it.role == Role.HOME }?.let { val (xs, ys) = pts.getValue(it); Energy.kwh(xs, ys) }
        val gridIn = main.firstOrNull { it.role == Role.GRID || it.role == Role.IMPORT }?.let {
            val (xs, ys) = pts.getValue(it); Energy.kwh(xs, FloatArray(ys.size) { i -> maxOf(0f, ys[i]) }) }
        solarKwh?.let { Tiles.add(totals, "Solar", "%.1f".format(it), Tint.SOLAR, R.drawable.ic_sun,
            change(it, prevKwh(Role.SOLAR)) ?: peak?.let { p -> "kWh · peak %.1f kW".format(p) } ?: "kWh", tight = true) }
        homeKwh?.let { Tiles.add(totals, "Home", "%.1f".format(it), Tint.HOME, R.drawable.ic_home, change(it, prevKwh(Role.HOME)) ?: "kWh", tight = true) }
        gridIn?.let { Tiles.add(totals, "Grid", "%.1f".format(it), Tint.GRID, R.drawable.ic_grid, "kWh in", tight = true) }
        if (homeKwh != null && homeKwh > 0.05f && gridIn != null) {
            val pct = ((1 - gridIn / homeKwh) * 100).toInt().coerceIn(0, 100)
            Tiles.add(totals, "Sun", "$pct%", Tint.SUN, R.drawable.ic_sun, "of home use", pct, tight = true)
        }
        compareNote.visibility = if (prevData.isNotEmpty()) View.VISIBLE else View.GONE
        compareNote.text = "┄ Dashed: yesterday's solar"
    }

    private fun renderBars(main: List<HistSeries>) {
        socCard.visibility = View.GONE
        extra.removeAllViews()
        bar.emptyText = "No data for this period"
        // Every key any series has, in the order Sunsynk sent them.
        val keys = LinkedHashSet<String>()
        main.forEach { keys.addAll(it.keys) }
        val keyList = keys.toList()
        val visible = main.filter { it.label !in hidden }
        bar.setBars(keyList.map { Keys.barLabel(date.period, it) }, visible.map { s ->
            val byKey = s.keys.zip(s.values.toList()).toMap()
            BarChartView.Bars(Energy.title(s), activity.getColor(s.role.colorRes),
                FloatArray(keyList.size) { byKey[keyList[it]] ?: 0f })
        })
        // Tinted tiles for the period, then its best day (or month, or year) and the days with no grid power.
        fun total(r: Role) = main.firstOrNull { it.role == r }?.values?.sum()
        fun fmt(v: Float) = if (v >= 100) "%.0f".format(v) else "%.1f".format(v)
        val solar = total(Role.SOLAR); val home = total(Role.HOME); val gridIn = total(Role.IMPORT)
        solar?.let { Tiles.add(totals, "Solar", fmt(it), Tint.SOLAR, R.drawable.ic_sun, "kWh", tight = true) }
        home?.let { Tiles.add(totals, "Home", fmt(it), Tint.HOME, R.drawable.ic_home, "kWh", tight = true) }
        gridIn?.let { Tiles.add(totals, "Grid", fmt(it), Tint.GRID, R.drawable.ic_grid, "kWh in", tight = true) }
        if (home != null && home > 0.1f && gridIn != null) {
            val pct = ((1 - gridIn / home) * 100).toInt().coerceIn(0, 100)
            Tiles.add(totals, "Sun", "$pct%", Tint.SUN, R.drawable.ic_sun, "of home use", pct, tight = true)
        }
        val solarS = main.firstOrNull { it.role == Role.SOLAR }
        if (solarS != null && solarS.values.isNotEmpty()) {
            val byKey = solarS.keys.zip(solarS.values.toList())
            val best = byKey.maxByOrNull { it.second }
            if (best != null && best.second > 0f) {
                val what = when (date.period) { Period.MONTH -> "Best day"; Period.YEAR -> "Best month"; else -> "Best year" }
                Tiles.add(extra, what, "%.1f kWh".format(best.second), Tint.SOLAR, R.drawable.ic_sun, Keys.longLabel(date.period, best.first), keepBarSpace = false)
            }
            val imp = main.firstOrNull { it.role == Role.IMPORT }
            if (date.period == Period.MONTH && imp != null) {
                val impBy = imp.keys.zip(imp.values.toList()).toMap()
                val days = byKey.filter { (k, v) -> v > 0f }.map { it.first }
                val off = days.count { (impBy[it] ?: 0f) < 0.05f }
                Tiles.add(extra, "Off-grid days", "$off of ${days.size}", Tint.VIOLET, R.drawable.ic_moon, "no grid power at all", keepBarSpace = false)
            } else total(Role.EXPORT)?.takeIf { it > 0.1f }?.let {
                Tiles.add(extra, "Sent to the grid", "${fmt(it)} kWh", Tint.VIOLET, R.drawable.ic_grid, keepBarSpace = false)
            }
            extra.visibility = if (extra.childCount > 0) View.VISIBLE else View.GONE
        }
    }

    private fun buildLegend(series: List<HistSeries>) {
        legend.removeAllViews()
        val dp = activity.resources.displayMetrics.density
        for (s in series) {
            val color = activity.getColor(s.role.colorRes)
            val chip = Chip(activity).apply {
                text = Energy.title(s)
                textSize = 12f
                chipMinHeight = 28 * dp
                chipStartPadding = 6 * dp
                textStartPadding = 3 * dp
                textEndPadding = 5 * dp
                chipEndPadding = 4 * dp
                iconStartPadding = 0f; iconEndPadding = 0f
                chipIconSize = 8 * dp
                isCheckable = true
                isChecked = s.label !in hidden
                isChipIconVisible = true
                isCheckedIconVisible = false
                // Shown lines get their own tint (gold solar, blue home…); hidden ones are just outlined.
                val tint = when (s.role) { Role.SOLAR -> Tint.SOLAR; Role.HOME -> Tint.HOME; Role.GRID, Role.IMPORT -> Tint.GRID
                    Role.EXPORT -> Tint.VIOLET; Role.BATTERY, Role.CHARGE, Role.SOC -> Tint.BATT; Role.DISCHARGE -> Tint.BATT_OUT; else -> Tint.PRIMARY }
                chipBackgroundColor = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(tint.bg(legend), android.graphics.Color.TRANSPARENT))
                chipStrokeColor = ColorStateList.valueOf(
                    MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant))
                contentDescription = "${Energy.title(s)} line"
                // Shown: filled dot. Hidden: hollow dot, outline, muted and struck-through text.
                fun style(on: Boolean) {
                    chipIcon = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (on) setColor(color) else { setColor(android.graphics.Color.TRANSPARENT); setStroke((1.5f * dp).toInt(), color) }
                        setSize((8 * dp).toInt(), (8 * dp).toInt())
                    }
                    chipStrokeWidth = if (on) 0f else dp
                    setTextColor(if (on) tint.ink(legend) else MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
                    paintFlags = if (on) paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()
                        else paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                    androidx.core.view.ViewCompat.setStateDescription(this, if (on) "shown" else "hidden")
                }
                style(isChecked)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) hidden.remove(s.label) else hidden.add(s.label)
                    prefs.hiddenSeries = hidden
                    style(checked)
                    renderChartOnly()
                }
            }
            legend.addView(chip)
        }
    }

    /** Re-draws the chart after a legend chip is toggled, keeping totals as they are. */
    private fun renderChartOnly() {
        val main = data.filter { it.role != Role.SOC }
        val keepTotals = totals.childCount
        if (date.period == Period.DAY) {
            line.setLines(dayLines(main))
        } else {
            val saved = (0 until keepTotals).map { totals.getChildAt(it) }
            renderBars(main)
            totals.removeAllViews(); saved.forEach { totals.addView(it) }
        }
    }

    /** The day's lines that aren't hidden, plus yesterday's solar (dashed, fainter) when comparing. */
    private fun dayLines(main: List<HistSeries>): List<LineChartView.Line> {
        val lines = main.filter { it.label !in hidden }.map {
            val (xs, ys) = Energy.dayPoints(it)
            LineChartView.Line(Energy.title(it), activity.getColor(it.role.colorRes), xs, ys, it.role == Role.SOLAR)
        }.toMutableList()
        prevData.firstOrNull { it.role == Role.SOLAR }?.takeIf { it.label !in hidden }?.let {
            val (xs, ys) = Energy.dayPoints(it)
            val c = activity.getColor(R.color.chart_solar)
            lines.add(LineChartView.Line("Yesterday", (c and 0x00FFFFFF) or (0x99 shl 24), xs, ys, false, dashed = true))
        }
        return lines
    }

    private fun stat(label: String, value: String, sub: String? = null) {
        val v = LayoutInflater.from(activity).inflate(R.layout.item_stat, totals, false)
        v.findViewById<TextView>(R.id.statLabel).text = label
        v.findViewById<TextView>(R.id.statValue).text = value
        if (sub != null) v.findViewById<TextView>(R.id.statSub).apply { text = sub; visibility = View.VISIBLE }
        val lp = v.layoutParams as LinearLayout.LayoutParams
        if (totals.childCount > 0) lp.marginStart = (8 * activity.resources.displayMetrics.density).toInt()
        totals.addView(v, lp)
    }
}
