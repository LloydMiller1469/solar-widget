package com.solarwidget.sunsynk

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Looks at the latest GitHub release and says whether it's newer than this build. */
object UpdateCheck {
    const val REPO = "LloydMiller1469/solar-widget"
    const val DOWNLOAD = "https://github.com/$REPO/releases/latest/download/SolarWidget.apk"
    private val buildNumber = Regex("build (\\d+)")

    /** The newer build number, or null if this one is current or the check failed. */
    suspend fun newerBuild(context: Context): Int? = withContext(Dispatchers.IO) {
        try {
            val conn = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000; conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            try {
                if (conn.responseCode != 200) return@withContext null
                val name = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optString("name")
                val latest = buildNumber.find(name)?.groupValues?.get(1)?.toIntOrNull() ?: return@withContext null
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                if (latest > PackageInfoCompat.getLongVersionCode(info)) latest else null
            } finally { conn.disconnect() }
        } catch (e: Exception) { null }
    }
}
