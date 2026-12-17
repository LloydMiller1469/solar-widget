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
import kotlin.math.roundToInt

/**
 * While the grid is off: a quiet, ongoing notification that counts down the battery.
 * "On battery · 4 h 20 min left", a progress bar for the battery level, and Refresh / Open.
 * It goes away by itself when the grid comes back.
 */
object Outage {
    private const val CHANNEL = "outage"
    private const val ID = 50

    fun update(context: Context) {
        val p = Prefs(context)
        val s = p.snapshot
        val off = (p.isSignedIn || Repository.example) && p.outageCountdown && p.gridUp == false && s != null
        if (!off) { cancel(context); return }
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Outage countdown", NotificationManager.IMPORTANCE_LOW).apply {
                description = "How long the battery will last while the grid is off"
                setShowBadge(false)
            })
        }
        val snap = s!!
        val left = Insights.shortEstimate(snap.copy(charging = false), p.batteryKwh, null, p.batteryReserve)
            ?.takeIf { snap.discharging }
        val title = "On battery" + (left?.let { " · $it" } ?: "")
        val since = if (p.gridOffSince > 0) "Grid off since ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(p.gridOffSince))}" else "Grid power is off"
        val text = "${snap.socText} · using ${Snapshot.power(snap.loadW)} · $since"
        val open = PendingIntent.getActivity(context, 51,
            Intent(context, MainActivity::class.java).putExtra("open", "battery")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val refresh = PendingIntent.getBroadcast(context, 52,
            Intent(context, RingWidget::class.java).setAction(Widgets.ACTION_REFRESH),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val soc = if (snap.soc.isNaN()) 0 else snap.soc.roundToInt()
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_plug_off)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, soc, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(open)
            .addAction(R.drawable.ic_refresh, "Refresh", refresh)
            .addAction(R.drawable.ic_battery, "Open", open)
            .build()
        try { NotificationManagerCompat.from(context).notify(ID, n) } catch (e: SecurityException) { }
    }

    fun cancel(context: Context) = NotificationManagerCompat.from(context).cancel(ID)
}
