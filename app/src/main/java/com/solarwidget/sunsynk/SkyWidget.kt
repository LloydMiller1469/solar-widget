package com.solarwidget.sunsynk

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The sky widget: the sun's path over a small sky (like Home), with the battery level, what it's doing,
 * the weather and the forecast by day, and the cut-off time by night. 4 × 2, resizable down to 2 × 2.
 */
class SkyWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, m: AppWidgetManager, ids: IntArray) = updateAll(context)

    override fun onAppWidgetOptionsChanged(context: Context, m: AppWidgetManager, id: Int, options: Bundle) {
        val (w, h) = size(m, id)
        m.updateAppWidget(id, build(context, w, h))
    }

    companion object {
        fun anyPlaced(ctx: Context) = AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, SkyWidget::class.java)).isNotEmpty()

        fun updateAll(ctx: Context) {
            val m = AppWidgetManager.getInstance(ctx)
            val ids = runCatching { m.getAppWidgetIds(ComponentName(ctx, SkyWidget::class.java)) }.getOrNull() ?: return
            ids.forEach { id -> val (w, h) = size(m, id); m.updateAppWidget(id, build(ctx, w, h)) }
        }

        /** The widget's size in dp (portrait width, portrait height). */
        private fun size(m: AppWidgetManager, id: Int): Pair<Int, Int> {
            val o = m.getAppWidgetOptions(id)
            val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).takeIf { it > 0 } ?: 320
            val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).takeIf { it > 0 } ?: 160
            return w.coerceIn(100, 600) to h.coerceIn(90, 400)
        }

        private val hm = DateTimeFormatter.ofPattern("HH:mm")

        fun build(ctx: Context, wDp: Int, hDp: Int, now: java.time.ZonedDateTime = java.time.ZonedDateTime.now(), weather: SkyWeather? = null): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_sky)
            val p = Prefs(ctx)
            val snap = p.snapshot
            val st = Sky.state(p, now, weather)
            val dark = st.night || st.weather == SkyWeather.STORM
            val base = if (dark) 0xFF1B2440.toInt() else 0xFFF4F8FD.toInt()
            val small = wDp < 250

            // The picture: the sky with the sun's path, fading into the card colour below.
            runCatching { v.setImageViewBitmap(R.id.skyImg, picture(ctx, wDp, hDp, st, base, snap, p)) }

            val ink = if (dark) 0xFFFFFFFF.toInt() else 0xFF1B1C18.toInt()
            val sub = if (dark) 0xCCFFFFFF.toInt() else 0xFF44483F.toInt()
            v.setTextColor(R.id.skyPct, ink); v.setTextColor(R.id.skyLine1, sub); v.setTextColor(R.id.skyLine2, sub)
            if (snap == null || snap.soc.isNaN()) {
                v.setTextViewText(R.id.skyPct, "–")
                v.setTextViewText(R.id.skyState, "")
                v.setTextViewText(R.id.skyLine1, st.weather.words.replaceFirstChar { it.uppercase() })
                v.setTextViewText(R.id.skyLine2, "Open the app to sign in")
            } else {
                v.setTextViewText(R.id.skyPct, "${snap.soc.toInt()}%")
                val kw = abs(snap.battW) / 1000f
                val (state, col) = when {
                    p.gridUp == false -> "Grid off" to (if (dark) 0xFFFFB4AB.toInt() else 0xFFB3261E.toInt())
                    snap.charging && abs(snap.battW) >= 50 -> "Charging %.1f kW".format(kw) to (if (dark) 0xFF9BE3AE.toInt() else 0xFF2E7D4F.toInt())
                    snap.discharging && abs(snap.battW) >= 50 -> "On battery" to (if (dark) 0xFFFFC46B.toInt() else 0xFFB9780F.toInt())
                    snap.soc >= 99 -> "Full" to (if (dark) 0xFF9BE3AE.toInt() else 0xFF2E7D4F.toInt())
                    else -> "Resting" to sub
                }
                v.setTextViewText(R.id.skyState, state); v.setTextColor(R.id.skyState, col)
                val fc = Forecasts.cached(p)
                val line1 = if (st.night) "${st.weather.words.replaceFirstChar { it.uppercase() }} night · sunrise ${st.right}"
                    else st.weather.words.replaceFirstChar { it.uppercase() } +
                        (fc?.kwh(now.toLocalDate())?.takeIf { it > 0f }?.let { " · %.0f kWh expected".format(it) } ?: "")
                val end = Insights.emptyAt(snap, p.batteryKwh, p.batteryReserve)
                val line2 = when {
                    end != null -> "Down to ${p.batteryReserve}% at ${Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault()).format(hm)}"
                    else -> Insights.shortEstimate(snap, p.batteryKwh, ChargeForecast.plan(p, snap), p.batteryReserve) ?: ""
                }
                v.setTextViewText(R.id.skyLine1, line1)
                v.setTextViewText(R.id.skyLine2, if (small) line2.replace("Down to ${p.batteryReserve}% at ", "${p.batteryReserve}% at ") else line2)
            }
            v.setViewVisibility(R.id.skyState, if (small) View.GONE else View.VISIBLE)
            v.setViewVisibility(R.id.skyLine1, if (small) View.GONE else View.VISIBLE)
            v.setFloat(R.id.skyPct, "setTextSize", if (small) 26f else 30f)
            val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            v.setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(ctx, 41, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            return v
        }

        /** Draws the sky into a bitmap, kept small enough to pass to the home screen. */
        private fun picture(ctx: Context, wDp: Int, hDp: Int, st: SkyState, base: Int, snap: Snapshot?, p: Prefs): Bitmap {
            val density = ctx.resources.displayMetrics.density
            val scale = minOf(1.5f, sqrt(600_000f / (4f * wDp * hDp)))
            val bw = (wDp * scale).toInt().coerceAtLeast(1); val bh = (hDp * scale).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val k = scale / density
            c.scale(k, k)
            val w = wDp * density; val h = hDp * density
            val r = 24 * density
            c.clipPath(Path().apply { addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW) })
            c.drawColor(base)
            val skyH = h * if (wDp < 250) 0.56f else 0.6f
            val sky = SkyView(ctx, null).apply {
                bare = true
                this.state = st
                if (st.night && snap != null) {
                    Insights.emptyAt(snap, p.batteryKwh, p.batteryReserve)?.let { e -> st.at(e)?.takeIf { it > st.arc }?.let { battMark = it to "" } }
                }
                measure(View.MeasureSpec.makeMeasureSpec(w.toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(skyH.toInt(), View.MeasureSpec.EXACTLY))
                layout(0, 0, w.toInt(), skyH.toInt())
            }
            sky.draw(c)
            // Fade the sky's lower edge into the card colour so the text sits on a calm background.
            val fade = Paint().apply {
                shader = LinearGradient(0f, skyH * 0.72f, 0f, skyH + 6 * density, ColorUtils.setAlphaComponent(base, 0), base, Shader.TileMode.CLAMP)
            }
            c.drawRect(0f, skyH * 0.72f, w, skyH + 6 * density, fade)
            return bmp
        }
    }
}
