package com.solarwidget.sunsynk

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.text.DateFormat
import java.time.LocalDate
import java.time.LocalTime
import java.util.Date
import kotlin.math.roundToInt

/** Sends each alert once when its condition starts, and resets when it clears. */
object Alerts {
    private const val CHANNEL = "alerts"

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Battery, grid and inverter alerts, and the daily summary"
            })
        }
    }

    /** Checks the new reading against the alert switches. [dayTotals] is only fetched when the summary is due. */
    fun check(context: Context, s: Snapshot, gridUp: Boolean?, lastUpdate: Long?, dayTotals: () -> Triple<Float, Float, Float>?) {
        val p = Prefs(context)
        val now = System.currentTimeMillis()

        // Battery low
        if (!s.soc.isNaN()) {
            if (s.soc < p.alertLowLevel) {
                if (p.alertLow && !p.lowSent) {
                    val est = Insights.estimate(s.copy(charging = false), p.batteryKwh, reserve = p.batteryReserve)
                        ?.takeIf { s.discharging && !it.startsWith("Add") }
                    notify(context, 1, "Battery low", "${s.soc.roundToInt()}% left." + (est?.let { " $it." } ?: ""))
                }
                p.lowSent = true
            } else if (s.soc >= p.alertLowLevel + 5) p.lowSent = false
        }

        // Grid off / back
        val was = p.gridUp
        if (gridUp != null) {
            if (was == true && !gridUp) {
                p.gridOffSince = now
                if (p.alertGridOff) {
                    val est = Insights.estimate(s, p.batteryKwh, reserve = p.batteryReserve)?.takeIf { s.discharging && !it.startsWith("Add") }
                    notify(context, 2, "Grid power is off",
                        "Running on battery: ${s.socText}." + (est?.let { " $it." } ?: ""))
                }
            } else if (was == false && gridUp) {
                if (p.gridOffSince > 0) { p.lastOutageStart = p.gridOffSince; p.lastOutageEnd = now }
                if (p.alertGridBack) {
                    val off = if (p.gridOffSince > 0) " after ${Insights.duration((now - p.gridOffSince) / 3_600_000.0)}" else ""
                    notify(context, 3, "Grid power is back", "The grid came back$off. Battery at ${s.socText}.")
                }
                p.gridOffSince = 0L
            }
            p.gridUp = gridUp
        }

        // Inverter not reporting
        if (lastUpdate != null) {
            if (now - lastUpdate > 30 * 60_000L) {
                if (p.alertOffline && !p.offlineSent) {
                    val at = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(lastUpdate))
                    notify(context, 4, "Inverter not reporting", "No new readings since $at. Check the Wi-Fi dongle.")
                }
                p.offlineSent = true
            } else p.offlineSent = false
        }

        // Daily summary: the first update after solar stops for the day
        val today = LocalDate.now().toString()
        if (s.pvW > 50) p.solarSeenDate = today
        if (p.alertSummary && p.solarSeenDate == today && p.summaryDate != today &&
            s.pvW < 20 && LocalTime.now().hour >= 16) {
            val t = runCatching { dayTotals() }.getOrNull()
            if (t != null) {
                val (solar, home, grid) = t
                val sun = if (home > 0) ((1 - grid / home) * 100).coerceIn(0f, 100f).roundToInt() else 100
                notify(context, 5, "Today's summary",
                    "Solar made %.1f kWh, home used %.1f kWh, %.1f kWh from the grid. %d%% from the sun.".format(solar, home, grid, sun))
                p.summaryDate = today
            }
        }
    }

    private fun notify(context: Context, id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { NotificationManagerCompat.from(context).notify(id, n) } catch (e: SecurityException) { }
    }
}
