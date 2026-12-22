package com.solarwidget.sunsynk

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        if (!prefs.isSignedIn) {
            SolarWidgetProvider.updateAll(applicationContext)
            return Result.success()
        }
        prefs.refreshing = true
        SolarWidgetProvider.updateAll(applicationContext)
        return try {
            Repository(applicationContext).refresh()
            Result.success()
        } catch (e: AuthException) {
            prefs.lastError = "Sign-in failed: ${e.message}"
            Result.success() // don't hammer the server with retries on a bad password
        } catch (e: Exception) {
            prefs.lastError = e.message ?: "Couldn't reach ${prefs.server.brand}"
            if (runAttemptCount < 2) Result.retry() else Result.success()
        } finally {
            prefs.refreshing = false
            SolarWidgetProvider.updateAll(applicationContext)
            // Google Home rules: book the next check in 5 minutes while they could switch something.
            runCatching { Scheduler.scheduleFastChecks(applicationContext, fromFast = tags.contains(Scheduler.FAST)) }
        }
    }
}
