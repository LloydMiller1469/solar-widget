package com.solarwidget.sunsynk

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object Scheduler {
    private const val PERIODIC = "solar_periodic"
    private const val NOW = "solar_now"
    const val FAST = "solar_fast"

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedulePeriodic(context: Context, replace: Boolean = false) {
        val minutes = Prefs(context).intervalMinutes.coerceAtLeast(15).toLong()
        val req = PeriodicWorkRequestBuilder<RefreshWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC,
            if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
            req
        )
    }

    fun refreshNow(context: Context) {
        val req = OneTimeWorkRequestBuilder<RefreshWorker>().setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
    }

    /**
     * While Google Home rules could switch something, check every 5 minutes instead of 15: each check
     * books the next one. [fromFast] is true when called from one of these checks itself. Call off the main thread.
     */
    fun scheduleFastChecks(context: Context, fromFast: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!HomeRules.fastChecksWanted(context)) { if (!fromFast) wm.cancelUniqueWork(FAST); return }
        val req = OneTimeWorkRequestBuilder<RefreshWorker>()
            .setInitialDelay(5, TimeUnit.MINUTES)
            .setConstraints(network)
            .addTag(FAST)
            .build()
        if (fromFast) {
            // Queued after the running check; its 5 minutes start when that one finishes.
            wm.enqueueUniqueWork(FAST, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
        } else {
            val busy = runCatching { wm.getWorkInfosForUniqueWork(FAST).get() }.getOrDefault(emptyList())
                .any { !it.state.isFinished }
            if (!busy) wm.enqueueUniqueWork(FAST, ExistingWorkPolicy.REPLACE, req)
        }
    }

    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(context).cancelUniqueWork(NOW)
        WorkManager.getInstance(context).cancelUniqueWork(FAST)
    }
}
