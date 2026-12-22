package com.solarwidget.sunsynk

import android.content.Context
import android.util.Log

/**
 * Remembers the last crash, so the next start can offer the details to copy and send,
 * and so Google Home is skipped if it was what crashed the app.
 */
object CrashLog {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("crash", Context.MODE_PRIVATE)

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val trace = Log.getStackTraceString(e)
                val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
                val home = trace.contains("com.google.home") || trace.contains("gms.home") ||
                    trace.contains("GoogleHome") || trace.contains("HomeRules")
                // commit(), not apply(): the app is about to close.
                sp(app).edit().putString("trace", "Solar Glance $version, Android ${android.os.Build.VERSION.RELEASE}, " +
                    "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n\n" + trace.take(8000))
                    .putBoolean("shown", false)
                    .putBoolean("homeCrashed", home || sp(app).getBoolean("homeCrashed", false))
                    .commit()
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** True if Google Home crashed the app; it stays off until the user tries Connect again. */
    fun homeCrashed(ctx: Context) = sp(ctx).getBoolean("homeCrashed", false)
    fun clearHomeCrash(ctx: Context) = sp(ctx).edit().putBoolean("homeCrashed", false).apply()

    /** The last crash's details, once (null if there's nothing new to show). */
    fun takeNew(ctx: Context): String? {
        val s = sp(ctx)
        if (s.getBoolean("shown", true)) return null
        s.edit().putBoolean("shown", true).apply()
        return s.getString("trace", null)
    }
}
