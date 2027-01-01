package com.solarwidget.sunsynk

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

/** Every widget style the app offers; each shows up separately in the widget picker. */
enum class WidgetKind(val layout: Int, val provider: Class<out BaseSolarWidget>) {
    CLASSIC(R.layout.widget_classic, SolarWidgetProvider::class.java),
    RING(R.layout.widget_ring, RingWidget::class.java),
    FLOW(R.layout.widget_flow, FlowWidget::class.java),
    BIG(R.layout.widget_big, BigWidget::class.java),
    STRIP(R.layout.widget_strip, StripWidget::class.java),
    DOT(R.layout.widget_dot, DotWidget::class.java),
    /** One widget that changes with its size: 2×1 strip, 2×2 big battery, 4×2 ring, 4×3 energy flow. */
    ADAPTIVE(R.layout.widget_ring, AdaptiveWidget::class.java)
}

// Kept as SolarWidgetProvider so widgets added with the first version keep working.
class SolarWidgetProvider : BaseSolarWidget(WidgetKind.CLASSIC) {
    companion object {
        fun updateAll(context: Context) = Widgets.updateAll(context)
    }
}
class RingWidget : BaseSolarWidget(WidgetKind.RING)
class FlowWidget : BaseSolarWidget(WidgetKind.FLOW)
class BigWidget : BaseSolarWidget(WidgetKind.BIG)
class StripWidget : BaseSolarWidget(WidgetKind.STRIP)
class DotWidget : BaseSolarWidget(WidgetKind.DOT)
class AdaptiveWidget : BaseSolarWidget(WidgetKind.ADAPTIVE)

abstract class BaseSolarWidget(private val kind: WidgetKind) : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, Widgets.buildFor(context, kind, it, manager)) }
        Scheduler.schedulePeriodic(context)
        val prefs = Prefs(context)
        val age = System.currentTimeMillis() - (prefs.snapshot?.fetchedAt ?: 0L)
        if (prefs.isSignedIn && age > prefs.intervalMinutes * 60_000L) Scheduler.refreshNow(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        manager.updateAppWidget(id, Widgets.buildFor(context, kind, id, manager))
    }

    override fun onDeleted(context: Context, ids: IntArray) = WidgetConfigs.remove(context, ids)

    override fun onEnabled(context: Context) = Scheduler.schedulePeriodic(context)

    override fun onDisabled(context: Context) {
        // Only stop refreshing when no widget of any style is left.
        if (!Widgets.anyPlaced(context)) Scheduler.cancelAll(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Widgets.ACTION_REFRESH) {
            Prefs(context).refreshing = true
            Widgets.updateAll(context)
            Scheduler.refreshNow(context)
        }
    }
}

object Widgets {
    const val ACTION_REFRESH = "com.solarwidget.sunsynk.REFRESH"

    fun anyPlaced(context: Context): Boolean {
        val m = AppWidgetManager.getInstance(context)
        return WidgetKind.entries.any { m.getAppWidgetIds(ComponentName(context, it.provider)).isNotEmpty() }
    }

    fun updateAll(context: Context) {
        WearSync.push(context)   // keep a paired watch in step with the widgets
        Outage.update(context)   // the countdown while the grid is off
        SolarTile.refresh(context)
        runCatching { GeyserWidget.updateAll(context) }
        runCatching { SkyWidget.updateAll(context) }
        val m = AppWidgetManager.getInstance(context)
        for (kind in WidgetKind.entries) {
            val ids = m.getAppWidgetIds(ComponentName(context, kind.provider))
            ids.forEach { m.updateAppWidget(it, buildFor(context, kind, it, m)) }
        }
    }

    /** Readings older than this are shown dimmed with a warning. */
    private const val STALE_MS = 30 * 60_000L

    /** One placed widget, with its own settings; the resizable one gets a layout for each size. */
    fun buildFor(context: Context, kind: WidgetKind, id: Int, m: AppWidgetManager): RemoteViews {
        val cfg = WidgetConfigs.get(context, id)
        if (kind != WidgetKind.ADAPTIVE) return build(context, kind, cfg, id)
        if (Build.VERSION.SDK_INT >= 31) return RemoteViews(mapOf(
            android.util.SizeF(100f, 30f) to build(context, WidgetKind.STRIP, cfg, id),
            android.util.SizeF(100f, 100f) to build(context, WidgetKind.BIG, cfg, id),
            android.util.SizeF(220f, 95f) to build(context, WidgetKind.RING, cfg, id),
            android.util.SizeF(280f, 200f) to build(context, WidgetKind.FLOW, cfg, id)))
        // Older Android: pick the layout from the size the launcher reports.
        val o = m.getAppWidgetOptions(id)
        val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
        return build(context, adaptiveKind(w, h), cfg, id)
    }

    fun adaptiveKind(w: Int, h: Int) = when {
        w >= 280 && h >= 200 -> WidgetKind.FLOW
        w >= 220 && h >= 95 -> WidgetKind.RING
        h >= 100 -> WidgetKind.BIG
        else -> WidgetKind.STRIP
    }

    fun build(context: Context, kind0: WidgetKind, cfg: WidgetConfig = WidgetConfig(), widgetId: Int = -1): RemoteViews {
        val kind = if (kind0 == WidgetKind.ADAPTIVE) WidgetKind.RING else kind0
        val prefs = Prefs(context)
        val v = RemoteViews(context.packageName, kind.layout)
        // A widget set to another system shows that system's readings (without the battery estimate,
        // which is worked out for the app's own system).
        val other = cfg.plantId != 0L && cfg.plantId != prefs.plantId
        val snap = if (other) WidgetConfigs.snapshot(context, cfg.plantId) else prefs.snapshot

        // When the inverter last reported: its own timestamp if we have one, otherwise when we fetched.
        val readAt = snap?.let { s -> prefs.lastReadingAt.takeIf { it in 1..s.fetchedAt } ?: s.fetchedAt } ?: 0L
        val stale = snap != null && !prefs.refreshing && System.currentTimeMillis() - readAt > STALE_MS
        val soc = snap?.soc ?: Double.NaN
        val low = prefs.alertLowLevel
        // Optionally, the background shows what the battery is doing (not for old readings or another system).
        val status = if (prefs.widgetTintStatus && snap != null && !stale && !other) when {
            prefs.gridUp == false -> Themes.Status.GRID_OFF
            snap.discharging && kotlin.math.abs(snap.battW) > 50 -> Themes.Status.ON_BATTERY
            snap.charging && kotlin.math.abs(snap.battW) > 50 -> Themes.Status.CHARGING
            else -> null
        } else null
        val t = Tinter(v, Themes.withStatus(Themes.resolve(context, cfg.theme ?: prefs.widgetTheme), status))
        val battColor: (Pal) -> Int = { p -> if (stale) p.line else Themes.level(p, soc, low) }
        val valueColor: (Pal) -> Int = { p -> if (stale) p.onSurfaceVariant else p.onSurface }

        // ---- Colours ----
        t.tint(R.id.bg) { it.surface }
        t.tint(R.id.barTrack) { it.track }
        t.tint(R.id.ringTrack) { it.track }
        t.tint(R.id.divider) { it.track }
        t.tint(R.id.socBar, battColor)
        t.tint(R.id.socRing, battColor)
        t.tint(R.id.battIcon, battColor)
        t.tint(R.id.pvIcon) { it.solar }
        t.tint(R.id.loadIcon) { it.home }
        t.tint(R.id.gridIcon) { it.grid }
        t.tint(R.id.refresh) { it.onSurfaceVariant }
        listOf(R.id.soc, R.id.pv, R.id.load, R.id.grid).forEach { id -> t.text(id, valueColor) }
        listOf(R.id.battStatus, R.id.pvLabel, R.id.loadLabel, R.id.gridLabel, R.id.updated, R.id.battLabel)
            .forEach { id -> t.text(id) { it.onSurfaceVariant } }
        t.text(R.id.battShort) { it.primary }
        t.text(R.id.today) { it.solar }
        if (kind == WidgetKind.STRIP || kind == WidgetKind.BIG) {
            t.text(R.id.pv) { it.solar }
            t.text(R.id.load) { it.home }
        }
        if (stale) listOf(R.id.pvIcon, R.id.loadIcon, R.id.gridIcon).forEach { id -> t.tint(id) { it.onSurfaceVariant } }

        // ---- Numbers ----
        val level = if (snap == null || snap.soc.isNaN()) 0 else (snap.soc * 100).roundToInt().coerceIn(0, 10000)
        v.setInt(R.id.socBar, "setImageLevel", level)
        v.setInt(R.id.socRing, "setImageLevel", level)

        if (snap == null) {
            v.setTextViewText(R.id.soc, if (kind == WidgetKind.DOT) "--" else "--%")
            v.setTextViewText(R.id.battStatus, if (prefs.isSignedIn) "Loading…" else "Tap to sign in")
            v.setTextViewText(R.id.battShort, "")
            listOf(R.id.pv, R.id.load, R.id.grid).forEach { v.setTextViewText(it, "--") }
            v.setViewVisibility(R.id.today, View.GONE)
        } else {
            v.setTextViewText(R.id.soc, if (kind == WidgetKind.DOT) snap.socText.removeSuffix("%") else snap.socText)
            v.setTextViewText(R.id.battStatus, snap.batteryStatus)
            v.setTextViewText(R.id.battShort, snap.batteryShort)
            v.setTextViewText(R.id.pv,
                if (kind == WidgetKind.STRIP) "Solar ${Snapshot.power(snap.pvW)}"
                else Snapshot.power(snap.pvW))
            v.setTextViewText(R.id.load, Snapshot.power(snap.loadW))
            v.setTextViewText(R.id.grid, Snapshot.power(snap.gridW))
            v.setTextViewText(R.id.gridLabel, snap.gridStatus)
            if (snap.pvTodayKwh != null) {
                v.setViewVisibility(R.id.today, View.VISIBLE)
                v.setTextViewText(R.id.today, "Solar today: %.1f kWh".format(snap.pvTodayKwh))
            } else {
                v.setViewVisibility(R.id.today, View.GONE)
            }
        }

        if (stale && kind == WidgetKind.CLASSIC) v.setTextViewText(R.id.battStatus, "Last reading")
        // Classic: with a time estimate beside it there's only room for the short form ("−910 W"), not "Discharging 910 W".
        else if (kind == WidgetKind.CLASSIC && snap != null && !other &&
            Insights.shortEstimate(snap, prefs.batteryKwh, ChargeForecast.plan(prefs, snap), prefs.batteryReserve) != null)
            v.setTextViewText(R.id.battStatus, snap.batteryShort)

        // ---- Time estimate, or a warning when the readings are old ----
        val estimate = if (snap == null || stale || other) null else Insights.shortEstimate(snap, prefs.batteryKwh, ChargeForecast.plan(prefs, snap), prefs.batteryReserve)
        val warning = when {
            !stale -> null
            kind == WidgetKind.STRIP || kind == WidgetKind.BIG -> "Since ${time(readAt)}"
            else -> "No readings since ${time(readAt)}"
        }
        val estText = if (kind == WidgetKind.CLASSIC) estimate else warning ?: estimate
        v.setViewVisibility(R.id.estRow, if (estText != null) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.est, if (estText != null) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.pvRow, if (estText != null) View.GONE else View.VISIBLE)
        v.setTextViewText(R.id.est, estText ?: "")
        v.setImageViewResource(R.id.estIcon, if (warning != null) R.drawable.ic_warn else R.drawable.ic_clock)
        if (warning != null) {
            t.text(R.id.est) { it.warn }
            t.tint(R.id.estIcon) { it.warn }
        } else {
            t.text(R.id.est) { it.onSurface }
            t.tint(R.id.estIcon) { p -> Themes.level(p, soc, low) }
        }

        // ---- Charging badge (Battery dot) ----
        val charging = snap != null && !stale && snap.charging && abs(snap.battW) > 5
        v.setViewVisibility(R.id.badge, if (charging) View.VISIBLE else View.GONE)
        t.tint(R.id.badgeRim) { it.surface }
        t.tint(R.id.badgeBg, battColor)
        t.tint(R.id.badgeIcon) { it.surface }
        // Big battery: bolt only while charging.
        if (kind == WidgetKind.BIG) v.setViewVisibility(R.id.battIcon, if (charging) View.VISIBLE else View.INVISIBLE)

        val err = prefs.lastError
        v.setTextViewText(R.id.updated, when {
            prefs.refreshing -> "Refreshing…"
            stale && kind == WidgetKind.CLASSIC -> "⚠ No readings since ${time(readAt)}"
            err != null && snap != null -> if (kind == WidgetKind.CLASSIC) "⚠ ${time(snap.fetchedAt)} · $err" else "⚠ Updated ${time(snap.fetchedAt)}"
            err != null -> "⚠ $err"
            stale && snap != null -> "Checked ${time(snap.fetchedAt)}"
            snap != null -> "Updated ${time(snap.fetchedAt)}"
            else -> ""
        })
        if (stale && kind == WidgetKind.CLASSIC) t.text(R.id.updated) { it.warn }

        if (kind == WidgetKind.FLOW) flow(v, t, snap, stale)

        // ---- Taps ----
        val refresh = Intent(context, kind.provider).setAction(ACTION_REFRESH)
        v.setOnClickPendingIntent(R.id.refresh, PendingIntent.getBroadcast(
            context, kind.ordinal, refresh, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))

        // Tapping the widget: opens the app (or a part of it), or refreshes, as set for this widget.
        val code = if (widgetId < 0) 100 else 1000 + widgetId * 8 + cfg.tap.ordinal
        val tap = if (cfg.tap == WidgetTap.REFRESH) {
            PendingIntent.getBroadcast(context, code, Intent(context, kind.provider).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        } else {
            val target = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            when (cfg.tap) {
                WidgetTap.BATTERY -> target.putExtra("open", "battery")
                WidgetTap.HISTORY -> target.putExtra("open", "history")
                WidgetTap.FORECAST -> target.putExtra("open", "forecast")
                else -> {}
            }
            PendingIntent.getActivity(context, code, target, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        v.setOnClickPendingIntent(R.id.root, tap)
        return v
    }

    /** Colours the lines and shows arrows for the way power is moving. */
    private fun flow(v: RemoteViews, t: Tinter, s0: Snapshot?, stale: Boolean) {
        val s = if (stale) null else s0   // old readings: show no movement
        t.tint(R.id.nodeSolarBg) { it.solarC }
        t.tint(R.id.nodeHomeBg) { it.homeC }
        t.tint(R.id.nodeGridBg) { it.gridC }
        t.tint(R.id.nodeBattBg) { it.battC }
        t.tint(R.id.hub) { it.onSurface }

        val solarOn = s != null && s.pvW > 5
        val homeOn = s != null && s.loadW > 5
        val charging = s != null && s.charging && abs(s.battW) > 5
        val discharging = s != null && s.discharging && abs(s.battW) > 5
        val importing = s != null && s.importing && abs(s.gridW) > 5
        val exporting = s != null && s.exporting && abs(s.gridW) > 5

        fun line(lineId: Int, arrows: List<Int>, on: Boolean, color: (Pal) -> Int) {
            t.tint(lineId) { if (on) color(it) else it.line }
            arrows.forEach { a -> t.tint(a) { p -> color(p) } }
        }
        line(R.id.lineSolar, listOf(R.id.arrowSolar), solarOn) { it.solar }
        line(R.id.lineHome, listOf(R.id.arrowHome), homeOn) { it.home }
        line(R.id.lineBatt, listOf(R.id.arrowBattDown, R.id.arrowBattUp), charging || discharging) { it.primary }
        line(R.id.lineGrid, listOf(R.id.arrowGridIn, R.id.arrowGridOut), importing || exporting) { it.grid }

        fun show(id: Int, on: Boolean) = v.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
        show(R.id.arrowSolar, solarOn)
        show(R.id.arrowHome, homeOn)
        show(R.id.arrowBattDown, charging)
        show(R.id.arrowBattUp, discharging)
        show(R.id.arrowGridIn, importing)
        show(R.id.arrowGridOut, exporting)
    }

    private fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
}

/** Applies a colour role; on Android 12+ the launcher switches day/night colours itself. */
class Tinter(private val v: RemoteViews, private val p: Palettes) {
    fun text(id: Int, role: (Pal) -> Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            v.setColorInt(id, "setTextColor", role(p.day), role(p.night))
        } else {
            v.setTextColor(id, role(p.current))
        }
    }

    fun tint(id: Int, role: (Pal) -> Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            v.setColorInt(id, "setColorFilter", role(p.day), role(p.night))
        } else {
            v.setInt(id, "setColorFilter", role(p.current))
        }
    }
}
