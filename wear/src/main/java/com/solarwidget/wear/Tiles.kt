package com.solarwidget.wear

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.CircularProgressIndicator
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.ProgressIndicatorColors
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.EdgeContentLayout
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val RES_VERSION = "1"
private const val REFRESH_ID = "refresh"

/** Shared plumbing for both tiles. */
abstract class BaseTile : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    abstract fun layout(c: Context, s: WatchState?, d: DeviceParameters): LayoutElement

    override fun onTileRequest(req: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        // "Try again" / refresh taps come back here.
        if (req.currentState.lastClickableId == REFRESH_ID) scope.launch { PhoneLink.askForRefresh(this@BaseTile, force = true) }
        val s = WatchStore.load(this)
        val root = Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(openApp(this)).build())
            .addContent(layout(this, s, req.deviceConfiguration))
            .build()
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RES_VERSION)
            .setFreshnessIntervalMillis(15 * 60_000L)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
            .build()
        return Futures.immediateFuture(tile)
    }

    override fun onTileResourcesRequest(req: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(RES_VERSION).build())

    /** Looking at the tile asks the phone for a fresh reading (at most once a minute). */
    override fun onTileEnterEvent(e: EventBuilders.TileEnterEvent) {
        scope.launch {
            val s = WatchStore.load(this@BaseTile)
            if (s == null) PhoneLink.pull(this@BaseTile)
            if (s == null || System.currentTimeMillis() - s.fetchedAt > 5 * 60_000L) PhoneLink.askForRefresh(this@BaseTile)
        }
    }
}

// ---- Small building blocks ----

fun text(c: Context, t: String, typo: Int, color: Int, lines: Int = 1): LayoutElement =
    Text.Builder(c, t).setTypography(typo).setColor(argb(color)).setMaxLines(lines)
        .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER).build()

fun space(h: Float): LayoutElement = Spacer.Builder().setHeight(dp(h)).build()

fun openApp(c: Context): ModifiersBuilders.Clickable = ModifiersBuilders.Clickable.Builder()
    .setId("open")
    .setOnClick(ActionBuilders.LaunchAction.Builder()
        .setAndroidActivity(ActionBuilders.AndroidActivity.Builder()
            .setPackageName(c.packageName).setClassName(MainActivity::class.java.name).build())
        .build())
    .build()

fun refreshChip(c: Context, label: String, d: DeviceParameters): LayoutElement =
    CompactChip.Builder(c, label,
        ModifiersBuilders.Clickable.Builder().setId(REFRESH_ID).setOnClick(ActionBuilders.LoadAction.Builder().build()).build(), d)
        .setChipColors(ChipColors(WatchColors.CHIP, WatchColors.ON))
        .build()

/** Shown until the phone has sent its first reading. */
fun waitingLayout(c: Context, d: DeviceParameters): LayoutElement =
    PrimaryLayout.Builder(d)
        .setContent(Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text(c, "Solar Glance", Typography.TYPOGRAPHY_TITLE3, WatchColors.PRIMARY))
            .addContent(space(4f))
            .addContent(text(c, "Open Solar Glance on your phone and sign in", Typography.TYPOGRAPHY_CAPTION1, WatchColors.MUTED, 3))
            .build())
        .setPrimaryChipContent(refreshChip(c, "Try again", d))
        .build()

/** Battery: ring around the edge, level, time estimate, then solar, home and grid. */
class BatteryTileService : BaseTile() {
    override fun layout(c: Context, s: WatchState?, d: DeviceParameters): LayoutElement {
        if (s == null) return waitingLayout(c, d)
        val level = WatchColors.level(s)
        val warn = s.gridOff || s.stale
        fun mini(value: String, label: String, color: Int) = Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text(c, value, Typography.TYPOGRAPHY_CAPTION1, if (s.stale) WatchColors.MUTED else WatchColors.ON))
            .addContent(text(c, label, Typography.TYPOGRAPHY_CAPTION3, color))
            .build()
        val readings = Row.Builder()
            .addContent(mini(power(s.pvW), "Solar", WatchColors.SOLAR))
            .addContent(Spacer.Builder().setWidth(dp(10f)).build())
            .addContent(mini(power(s.loadW), "Home", WatchColors.HOME))
            .addContent(Spacer.Builder().setWidth(dp(10f)).build())
            .addContent(mini(power(s.gridW), "Grid", WatchColors.GRID))
            .build()
        val content = Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text(c, s.socText, Typography.TYPOGRAPHY_DISPLAY2, if (s.stale) WatchColors.MUTED else WatchColors.ON))
            .apply { if (s.est.isNotBlank() && !s.stale) addContent(text(c, s.est, Typography.TYPOGRAPHY_CAPTION1, level)) }
            .addContent(space(6f))
            .addContent(readings)
            .build()
        return EdgeContentLayout.Builder(d)
            .setEdgeContent(CircularProgressIndicator.Builder()
                .setProgress((s.socInt / 100f).coerceIn(0f, 1f))
                .setCircularProgressIndicatorColors(ProgressIndicatorColors(argb(level), argb(WatchColors.TRACK)))
                .build())
            .setPrimaryLabelTextContent(text(c, s.status, Typography.TYPOGRAPHY_CAPTION2, if (warn) WatchColors.AMBER else WatchColors.MUTED))
            .setContent(content)
            .setSecondaryLabelTextContent(text(c, if (s.refreshing) "Refreshing…" else "Updated ${hhmm(s.fetchedAt)}",
                Typography.TYPOGRAPHY_CAPTION3, WatchColors.MUTED))
            .build()
    }
}

/** Solar forecast: tomorrow's total and a bar for each day. */
class ForecastTileService : BaseTile() {
    override fun layout(c: Context, s: WatchState?, d: DeviceParameters): LayoutElement {
        if (s == null) return waitingLayout(c, d)
        if (!s.fcOn || s.fcDays.isEmpty()) {
            return PrimaryLayout.Builder(d)
                .setPrimaryLabelTextContent(text(c, "Solar forecast", Typography.TYPOGRAPHY_CAPTION1, WatchColors.SOLAR))
                .setContent(text(c, if (!s.fcOn) "Turn on the solar forecast in Settings in the phone app" else "Waiting for the forecast",
                    Typography.TYPOGRAPHY_BODY2, WatchColors.MUTED, 3))
                .build()
        }
        val tIndex = s.fcDays.indexOf("Tomorrow").takeIf { it >= 0 } ?: 0
        val main = s.fcKwh.getOrElse(tIndex) { 0f }
        val today = s.fcDays.indexOf("Today").takeIf { it >= 0 }?.let { s.fcKwh[it] }
        val note = when {
            today == null || tIndex == 0 || today <= 0f -> ""
            main < today * 0.8f -> "%.0f%% less than today".format((1 - main / today) * 100)
            main > today * 1.2f -> "%.0f%% more than today".format((main / today - 1) * 100)
            else -> "About the same as today"
        }
        val max = (s.fcKwh.maxOrNull() ?: 1f).coerceAtLeast(1f)
        val bars = Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_BOTTOM)
        s.fcDays.take(4).forEachIndexed { i, name ->
            if (i > 0) bars.addContent(Spacer.Builder().setWidth(dp(8f)).build())
            val h = (36f * s.fcKwh[i] / max).coerceAtLeast(3f)
            bars.addContent(Column.Builder()
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .addContent(Box.Builder().setWidth(dp(16f)).setHeight(dp(h))
                    .setModifiers(ModifiersBuilders.Modifiers.Builder()
                        .setBackground(ModifiersBuilders.Background.Builder()
                            .setColor(argb(if (i == tIndex) WatchColors.SOLAR else WatchColors.BAR))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(4f)).build())
                            .build())
                        .build())
                    .build())
                .addContent(space(2f))
                .addContent(text(c, name.take(3), Typography.TYPOGRAPHY_CAPTION3, if (i == tIndex) WatchColors.ON else WatchColors.MUTED))
                .build())
        }
        val content = Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(text(c, "%.0f kWh".format(main), Typography.TYPOGRAPHY_DISPLAY3, WatchColors.ON))
            .apply { if (note.isNotBlank()) addContent(text(c, note, Typography.TYPOGRAPHY_CAPTION2, WatchColors.SOLAR)) }
            .addContent(space(6f))
            .addContent(bars.build())
            .build()
        return PrimaryLayout.Builder(d)
            .setPrimaryLabelTextContent(text(c, s.fcDays.getOrElse(tIndex) { "Forecast" }, Typography.TYPOGRAPHY_CAPTION1, WatchColors.MUTED))
            .setContent(content)
            .build()
    }
}
