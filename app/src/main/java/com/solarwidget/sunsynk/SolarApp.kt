package com.solarwidget.sunsynk

import android.app.Application
import com.google.android.material.color.DynamicColors

class SolarApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        applyTheme(Prefs(this).appTheme)
        // Material You: the app takes its colours from the wallpaper on Android 12+.
        // (Store screenshots use the app's own green instead, to match the icon.)
        DynamicColors.applyToActivitiesIfAvailable(this,
            com.google.android.material.color.DynamicColorsOptions.Builder()
                .setPrecondition { _, _ -> !getSharedPreferences("solarwidget", MODE_PRIVATE).getBoolean("brandColours", false) }
                .build())
    }

    companion object {
        /** Light, dark or the phone's own setting, for the whole app. Open screens redraw themselves. */
        fun applyTheme(theme: String) = androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(when (theme) {
            "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
            else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        })
    }
}
