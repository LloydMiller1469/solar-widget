package com.solarwidget.wear

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService

private fun plain(t: String) = PlainComplicationText.Builder(t).build()
private fun icon(c: Context, res: Int) = MonochromaticImage.Builder(Icon.createWithResource(c, res)).build()
private fun tap(c: Context): PendingIntent = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

/** Example readings shown in the watch face's complication picker. */
private val sample = WatchState("Home", 82.0, 3900.0, 390.0, 0.0, 2400.0, true, false, false, false, 1, 0L,
    System.currentTimeMillis(), System.currentTimeMillis(), 20, false, "Full by 15:35", "Full by about 15:35",
    false, emptyList(), emptyList(), 0L)

/** Base: looks up the stored readings and builds the complication for them. */
abstract class BaseComplication : SuspendingComplicationDataSourceService() {
    abstract fun build(type: ComplicationType, s: WatchState): ComplicationData?

    override fun getPreviewData(type: ComplicationType): ComplicationData? = build(type, sample)

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val s = WatchStore.load(this) ?: return NoDataComplicationData()
        return build(request.complicationType, s)
    }
}

/** Battery level: a ring (ranged value) or "82%". */
class BatteryComplicationService : BaseComplication() {
    override fun build(type: ComplicationType, s: WatchState): ComplicationData? {
        val desc = plain("Battery ${s.socText}" + if (s.charging) ", charging" else "")
        return when (type) {
            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(s.socInt.toFloat(), 0f, 100f, desc)
                .setText(plain("${s.socInt}"))
                .setMonochromaticImage(icon(this, R.drawable.ic_bolt))
                .setTapAction(tap(this))
                .build()
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(plain(s.socText), desc)
                .setMonochromaticImage(icon(this, R.drawable.ic_bolt))
                .setTapAction(tap(this))
                .build()
            else -> null
        }
    }
}

/** Solar power now: "3.9k", or a ring against the panels' best seen output. */
class SolarComplicationService : BaseComplication() {
    override fun build(type: ComplicationType, s: WatchState): ComplicationData? {
        val desc = plain("Solar ${power(s.pvW)}")
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(plain(powerShort(s.pvW)), desc)
                .setMonochromaticImage(icon(this, R.drawable.ic_sun))
                .setTapAction(tap(this))
                .build()
            ComplicationType.RANGED_VALUE -> {
                val kw = (s.pvW / 1000).toFloat().coerceAtLeast(0f)
                RangedValueComplicationData.Builder(kw.coerceAtMost(10f), 0f, 10f, desc)
                    .setText(plain(powerShort(s.pvW)))
                    .setMonochromaticImage(icon(this, R.drawable.ic_sun))
                    .setTapAction(tap(this))
                    .build()
            }
            else -> null
        }
    }
}

/** Battery time estimate: "Full by about 15:35" (long) or "15:35" / "7 h" (short). */
class EstimateComplicationService : BaseComplication() {
    override fun build(type: ComplicationType, s: WatchState): ComplicationData? {
        val long = when {
            s.stale -> "No readings since ${hhmm(s.readAt)}"
            s.estLong.isNotBlank() -> s.estLong
            else -> "Battery ${s.socText}"
        }
        val desc = plain(long)
        return when (type) {
            ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(plain(long), desc)
                .setTitle(plain("Battery ${s.socText}"))
                .setMonochromaticImage(icon(this, R.drawable.ic_bolt))
                .setTapAction(tap(this))
                .build()
            ComplicationType.SHORT_TEXT -> {
                val short = s.est.removePrefix("Full by ").removeSuffix(" left").ifBlank { s.socText }
                ShortTextComplicationData.Builder(plain(short), desc)
                    .setTitle(plain(if (s.est.startsWith("Full")) "Full" else if (s.est.endsWith("left")) "Left" else "Batt"))
                    .setTapAction(tap(this))
                    .build()
            }
            else -> null
        }
    }
}
