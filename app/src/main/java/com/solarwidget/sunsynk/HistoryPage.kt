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
class HistoryPage(private val activity: AppCompatActivity, root: View) {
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

    /** Called when the tab is shown. */
    fun onShow() { if (!loadedOnce) load() }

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
    }

    private fun render() {
        val isDay = date.period == Period.DAY
        chartTitle.text = if (isDay) "Power (kW)" else "Energy (kWh)"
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
        line.setLines(main.filter { it.label !in hidden }.map {
            val (xs, ys) = pts.getValue(it)
            LineChartView.Line(Energy.title(it), activity.getColor(it.role.colorRes), xs, ys, it.role == Role.SOLAR)
        })

        val socSeries = data.firstOrNull { it.role == Role.SOC }
        if (socSeries == null) {
            socCard.visibility = View.GONE
        } else {
            socCard.visibility = View.VISIBLE
            val (xs, ys) = Energy.dayPoints(socSeries)
            val primary = MaterialColors.getColor(soc, androidx.appcompat.R.attr.colorPrimary)
            soc.emptyText = "No battery readings"
            val lines = arrayListOf(LineChartView.Line("Battery", primary, xs, ys, true))
            var est: String? = null
            if (today && xs.isNotEmpty()) {
                // Dashed: where the battery is heading for the rest of today.
                prefs.snapshot?.let { snap -> ChargeForecast.project(prefs, snap, xs.last(), ys.last()) }?.let { pr ->
                    if (pr.xs.size > 1) lines.add(LineChartView.Line("Estimate", primary, pr.xs, pr.ys, false, dashed = true))
                    est = pr.label
                }
                // Faint dashed line at the level the inverter stops at.
                val r = prefs.batteryReserve.toFloat()
                if (r > 0f) lines.add(LineChartView.Line("Stops at ${prefs.batteryReserve}%",
                    MaterialColors.getColor(soc, com.google.android.material.R.attr.colorOutline),
                    floatArrayOf(0f, 24f), floatArrayOf(r, r), false, dashed = true))
            }
            soc.setLines(lines, 0f to 100f)
            socNow.text = if (ys.isEmpty()) "" else "${ys.last().toInt()}%" + if (today) " now" else " at end of day"
            socEst.text = est?.let { "┄ $it" }
            socEst.visibility = if (est != null) View.VISIBLE else View.GONE
        }

        main.firstOrNull { it.role == Role.SOLAR }?.let {
            val (xs, ys) = pts.getValue(it)
            stat("Solar", "%.1f kWh".format(Energy.kwh(xs, ys)))
            stat("Peak solar", "%.1f kW".format(ys.maxOrNull() ?: 0f))
        }
        main.firstOrNull { it.role == Role.HOME }?.let {
            val (xs, ys) = pts.getValue(it)
            stat("Home", "%.1f kWh".format(Energy.kwh(xs, ys)))
        }
    }

    private fun renderBars(main: List<HistSeries>) {
        socCard.visibility = View.GONE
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
        val wanted = listOf(Role.SOLAR, Role.HOME, Role.IMPORT, Role.EXPORT, Role.CHARGE)
        wanted.mapNotNull { r -> main.firstOrNull { it.role == r } }.take(3).forEach {
            stat(Energy.title(it), "%.0f kWh".format(it.values.sum()))
        }
    }

    private fun buildLegend(series: List<HistSeries>) {
        legend.removeAllViews()
        val dp = activity.resources.displayMetrics.density
        for (s in series) {
            val color = activity.getColor(s.role.colorRes)
            val chip = Chip(activity).apply {
                text = Energy.title(s)
                isCheckable = true
                isChecked = s.label !in hidden
                isChipIconVisible = true
                isCheckedIconVisible = false
                chipBackgroundColor = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(
                        MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondaryContainer),
                        android.graphics.Color.TRANSPARENT
                    )
                )
                chipStrokeColor = ColorStateList.valueOf(
                    MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant))
                contentDescription = "${Energy.title(s)} line"
                // Shown: filled dot. Hidden: hollow dot, outline, muted and struck-through text.
                fun style(on: Boolean) {
                    chipIcon = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (on) setColor(color) else { setColor(android.graphics.Color.TRANSPARENT); setStroke((2 * dp).toInt(), color) }
                        setSize((12 * dp).toInt(), (12 * dp).toInt())
                    }
                    chipStrokeWidth = if (on) 0f else dp
                    setTextColor(MaterialColors.getColor(this, if (on) com.google.android.material.R.attr.colorOnSurface
                        else com.google.android.material.R.attr.colorOnSurfaceVariant))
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
            line.setLines(main.filter { it.label !in hidden }.map {
                val (xs, ys) = Energy.dayPoints(it)
                LineChartView.Line(Energy.title(it), activity.getColor(it.role.colorRes), xs, ys, it.role == Role.SOLAR)
            })
        } else {
            val saved = (0 until keepTotals).map { totals.getChildAt(it) }
            renderBars(main)
            totals.removeAllViews(); saved.forEach { totals.addView(it) }
        }
    }

    private fun stat(label: String, value: String) {
        val v = LayoutInflater.from(activity).inflate(R.layout.item_stat, totals, false)
        v.findViewById<TextView>(R.id.statLabel).text = label
        v.findViewById<TextView>(R.id.statValue).text = value
        val lp = v.layoutParams as LinearLayout.LayoutParams
        if (totals.childCount > 0) lp.marginStart = (8 * activity.resources.displayMetrics.density).toInt()
        totals.addView(v, lp)
    }
}
