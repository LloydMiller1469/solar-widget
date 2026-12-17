package com.solarwidget.wear

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.wear.remote.interactions.RemoteActivityHelper
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/** Talks to the Solar Widget app on the phone. */
object PhoneLink {
    const val STATE_PATH = "/solar/state"
    const val REFRESH_PATH = "/solar/refresh"
    private var lastAsk = 0L

    /** Reads whatever the phone last sent (useful right after installing the watch app). */
    suspend fun pull(c: Context): Boolean = try {
        val items = Wearable.getDataClient(c).dataItems.await()
        var found = false
        try {
            items.forEach { item ->
                if (item.uri.path == STATE_PATH) {
                    WatchStore.save(c, WatchState.from(DataMapItem.fromDataItem(item).dataMap)); found = true
                }
            }
        } finally { items.release() }
        if (found) updateAll(c)
        found
    } catch (e: Exception) { Log.d("PhoneLink", "pull: ${e.message}"); false }

    /**
     * Asks the phone for a fresh reading. Returns false if no phone is connected.
     * At most once a minute, unless [force].
     */
    suspend fun askForRefresh(c: Context, force: Boolean = false): Boolean = try {
        val now = System.currentTimeMillis()
        if (!force && now - lastAsk < 60_000L) true else {
            lastAsk = now
            val nodes = Wearable.getNodeClient(c).connectedNodes.await()
            nodes.forEach { Wearable.getMessageClient(c).sendMessage(it.id, REFRESH_PATH, ByteArray(0)).await() }
            nodes.isNotEmpty()
        }
    } catch (e: Exception) { Log.d("PhoneLink", "refresh: ${e.message}"); false }

    /** Opens Solar Widget on the phone. */
    suspend fun openOnPhone(c: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val intent = Intent(Intent.ACTION_VIEW)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setData(Uri.parse("solarwidget://open"))
            RemoteActivityHelper(c).startRemoteActivity(intent).get()
            true
        } catch (e: Exception) { Log.d("PhoneLink", "open: ${e.message}"); false }
    }

    /** Redraws the tiles and complications with the stored readings. */
    fun updateAll(c: Context) {
        val tiles = TileService.getUpdater(c)
        tiles.requestUpdate(BatteryTileService::class.java)
        tiles.requestUpdate(ForecastTileService::class.java)
        listOf(BatteryComplicationService::class.java, SolarComplicationService::class.java, EstimateComplicationService::class.java)
            .forEach { ComplicationDataSourceUpdateRequester.create(c, ComponentName(c, it)).requestUpdateAll() }
    }
}

/** Receives readings from the phone whenever it refreshes. */
class PhoneListener : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        var changed = false
        events.forEach { e ->
            if (e.type == DataEvent.TYPE_CHANGED && e.dataItem.uri.path == PhoneLink.STATE_PATH) {
                WatchStore.save(this, WatchState.from(DataMapItem.fromDataItem(e.dataItem).dataMap))
                changed = true
            }
        }
        if (changed) PhoneLink.updateAll(this)
    }
}
