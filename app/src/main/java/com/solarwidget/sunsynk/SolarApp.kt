package com.solarwidget.sunsynk

import android.app.Application
import com.google.android.material.color.DynamicColors

class SolarApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Material You: the app takes its colours from the wallpaper on Android 12+.
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
