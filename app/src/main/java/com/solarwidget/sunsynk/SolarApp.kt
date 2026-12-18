package com.solarwidget.sunsynk

import android.app.Application
import com.google.android.material.color.DynamicColors

class SolarApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Material You: the app takes its colours from the wallpaper on Android 12+.
        // (Store screenshots use the app's own green instead, to match the icon.)
        DynamicColors.applyToActivitiesIfAvailable(this,
            com.google.android.material.color.DynamicColorsOptions.Builder()
                .setPrecondition { _, _ -> !getSharedPreferences("solarwidget", MODE_PRIVATE).getBoolean("brandColours", false) }
                .build())
    }
}
