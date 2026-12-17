package com.solarwidget.sunsynk

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: "Solar 62%" with "On battery" underneath. Tap refreshes; long-press opens the app. */
class SolarTile : TileService() {

    override fun onStartListening() { super.onStartListening(); draw() }

    override fun onClick() {
        super.onClick()
        val p = Prefs(this)
        if (!p.isSignedIn) { open(); return }
        p.refreshing = true
        Scheduler.refreshNow(this)
        qsTile?.apply { subtitleCompat("Refreshing…"); updateTile() }
    }

    private fun open() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 60, i, PendingIntent.FLAG_IMMUTABLE))
        } else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }

    private fun draw() {
        val tile = qsTile ?: return
        val p = Prefs(this)
        val s = p.snapshot
        tile.icon = Icon.createWithResource(this, R.drawable.ic_sun)
        if (!p.isSignedIn || s == null) {
            tile.label = "Solar"
            tile.subtitleCompat("Tap to sign in")
            tile.state = Tile.STATE_INACTIVE
        } else {
            tile.label = "Solar ${s.socText}"
            tile.subtitleCompat(status(s, p.gridUp))
            tile.state = Tile.STATE_ACTIVE
            tile.contentDescription = "Battery ${s.socText}, ${status(s, p.gridUp)}"
        }
        tile.updateTile()
    }

    private fun Tile.subtitleCompat(text: String) { if (Build.VERSION.SDK_INT >= 29) subtitle = text }

    companion object {
        fun status(s: Snapshot, gridUp: Boolean?): String = when {
            gridUp == false -> "On battery"
            s.exporting -> "Selling to grid"
            s.charging -> "Charging"
            s.importing && s.pvW < 50 -> "From the grid"
            s.discharging -> "Using battery"
            s.pvW >= 50 -> "Running on solar"
            else -> "Idle"
        }

        /** Asks the system to redraw the tile with the latest reading. */
        fun refresh(context: Context) {
            try { TileService.requestListeningState(context, ComponentName(context, SolarTile::class.java)) } catch (_: Exception) { }
        }
    }
}
