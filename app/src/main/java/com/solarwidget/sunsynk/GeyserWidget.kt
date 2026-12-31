package com.solarwidget.sunsynk

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * The geyser widget: the geyser's icon in the colour of what it's doing (grey off, yellow waiting for sun,
 * orange heating, green hot) and a button that switches it through Google Home.
 */
class GeyserWidget : AppWidgetProvider() {
    companion object {
        const val ACTION_TOGGLE = "com.solarwidget.sunsynk.GEYSER_TOGGLE"

        fun anyPlaced(ctx: Context) = AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, GeyserWidget::class.java)).isNotEmpty()

        fun updateAll(ctx: Context) {
            val m = AppWidgetManager.getInstance(ctx)
            val ids = runCatching { m.getAppWidgetIds(ComponentName(ctx, GeyserWidget::class.java)) }.getOrNull() ?: return
            if (ids.isEmpty()) return
            val v = build(ctx)
            ids.forEach { m.updateAppWidget(it, v) }
        }

        /** The device the widget shows: the first geyser in Solar Glance's list, otherwise the first device. */
        fun device(ctx: Context): DeviceRule? = HomeRules.rules(ctx).let { r -> r.firstOrNull { it.isGeyser } ?: r.firstOrNull() }

        private fun colours(ctx: Context, night: Boolean, id: Int): Int {
            val cfg = Configuration(ctx.resources.configuration)
            cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            return ctx.createConfigurationContext(cfg).getColor(id)
        }

        fun build(ctx: Context): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_geyser)
            val prefs = Prefs(ctx)
            val t = Tinter(v, Themes.resolve(ctx, prefs.widgetTheme))
            t.tint(R.id.bg) { it.surface }
            t.text(R.id.gName) { it.onSurface }
            t.text(R.id.gSub) { it.onSurfaceVariant }
            val r = device(ctx)
            val connected = GoogleHome.available && with(HomeRules) { ctx.homeConnected }
            if (r == null || !connected) {
                v.setTextViewText(R.id.gName, "Geyser")
                v.setTextViewText(R.id.gState, "Not set up")
                v.setTextViewText(R.id.gSub, "Connect Google Home in the app")
                paint(ctx, v, R.color.gs_off_bg, R.color.gs_off_fg)
                t.text(R.id.gState) { it.onSurfaceVariant }
                t.tint(R.id.gToggleBg) { it.track }; t.tint(R.id.gToggleIcon) { it.onSurfaceVariant }
                v.setOnClickPendingIntent(R.id.root, openApp(ctx, null))
                return v
            }
            val st = HomeRules.states(ctx)[r.id]
            val tr = DeviceTracks.get(ctx, r.id)?.takeIf { it.day == LocalDate.now().toString() }
            val look = DeviceTracks.look(r, st, tr, with(HomeRules) { ctx.homePaused })
            val (bg, fg) = when (look) {
                DeviceTracks.Look.WAITING -> R.color.gs_wait_bg to R.color.gs_wait_fg
                DeviceTracks.Look.HEATING, DeviceTracks.Look.ON -> R.color.gs_heat_bg to R.color.gs_heat_fg
                DeviceTracks.Look.HOT -> R.color.gs_hot_bg to R.color.gs_hot_fg
                DeviceTracks.Look.OFF -> R.color.gs_off_bg to R.color.gs_off_fg
            }
            paint(ctx, v, bg, fg)
            v.setImageViewResource(R.id.gIcon, if (r.isGeyser) R.drawable.ic_geyser else R.drawable.ic_power)
            v.setTextViewText(R.id.gName, r.name)
            val state = when (look) {
                DeviceTracks.Look.HEATING -> "Heating"; DeviceTracks.Look.HOT -> "Hot"
                DeviceTracks.Look.WAITING -> "Waiting for sun"; DeviceTracks.Look.ON -> "On"
                DeviceTracks.Look.OFF -> if (st?.isOn == null) "Not known yet" else "Off"
            }
            v.setTextViewText(R.id.gState, state)
            // The state in the icon's own colour (darker in light mode, lighter in dark mode).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) v.setColorInt(R.id.gState, "setTextColor", colours(ctx, false, fg), colours(ctx, true, fg))
            else v.setTextColor(R.id.gState, ctx.getColor(fg))
            val sub = when {
                look == DeviceTracks.Look.HOT -> tr?.hotAt?.takeIf { it > 0 }?.let { "since ${DeviceTracks.hm(it)}" }
                st?.isOn == true -> tr?.heatMin?.takeIf { it >= 1 }?.let { "${DeviceTracks.dur(it)} today" } ?: "just switched on"
                r.isGeyser -> tr?.hotAt?.takeIf { it > 0 }?.let { "hot at ${DeviceTracks.hm(it)}" } ?: "tap the button to switch on"
                else -> null
            }
            v.setTextViewText(R.id.gSub, sub ?: "")
            // The button: filled in the state colour while on, plain while off.
            if (st?.isOn == true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    v.setColorInt(R.id.gToggleBg, "setColorFilter", colours(ctx, false, fg), colours(ctx, true, fg))
                    v.setColorInt(R.id.gToggleIcon, "setColorFilter", colours(ctx, false, bg), colours(ctx, true, bg))
                } else { v.setInt(R.id.gToggleBg, "setColorFilter", ctx.getColor(fg)); v.setInt(R.id.gToggleIcon, "setColorFilter", ctx.getColor(bg)) }
            } else { t.tint(R.id.gToggleBg) { it.track }; t.tint(R.id.gToggleIcon) { it.onSurfaceVariant } }
            v.setContentDescription(R.id.gToggle, if (st?.isOn == true) "Switch ${r.name} off" else "Switch ${r.name} on")
            v.setOnClickPendingIntent(R.id.gToggle, PendingIntent.getBroadcast(ctx, 70,
                Intent(ctx, GeyserWidget::class.java).setAction(ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            v.setOnClickPendingIntent(R.id.root, openApp(ctx, "device"))
            return v
        }

        private fun paint(ctx: Context, v: RemoteViews, bg: Int, fg: Int) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                v.setColorInt(R.id.gIconBg, "setColorFilter", colours(ctx, false, bg), colours(ctx, true, bg))
                v.setColorInt(R.id.gIcon, "setColorFilter", colours(ctx, false, fg), colours(ctx, true, fg))
            } else {
                v.setInt(R.id.gIconBg, "setColorFilter", ctx.getColor(bg))
                v.setInt(R.id.gIcon, "setColorFilter", ctx.getColor(fg))
            }
        }

        private fun openApp(ctx: Context, open: String?): PendingIntent {
            val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (open != null) i.putExtra("open", open)
            return PendingIntent.getActivity(ctx, 71, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val v = build(context)
        ids.forEach { manager.updateAppWidget(it, v) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_TOGGLE) return
        val r = device(context) ?: return
        val on = HomeRules.states(context)[r.id]?.isOn != true
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                HomeRules.manual(context, r.id, on)
            } catch (e: Exception) {
                android.util.Log.w("GeyserWidget", "Couldn't switch ${r.name}", e)
            } finally {
                updateAll(context)
                pending.finish()
            }
        }
    }
}
