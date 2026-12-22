package com.solarwidget.sunsynk

import android.content.Context
import androidx.activity.ComponentActivity

/**
 * Stand-in used when the build doesn't have Google's Home APIs SDK (it isn't on a public Maven server;
 * see home-sdk/README.md). Google Home control is then simply not offered.
 */
object GoogleHome {
    /** False: this build has no Google Home control, so the app doesn't show it at all. */
    const val available = false
    fun supported() = false
    fun register(activity: ComponentActivity) {}
    suspend fun hasAccess(ctx: Context) = false
    suspend fun requestAccess(ctx: Context) = false
    suspend fun devices(ctx: Context): List<HomeDevice> = emptyList()
    suspend fun set(ctx: Context, id: String, on: Boolean) {}
}
