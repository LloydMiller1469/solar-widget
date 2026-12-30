package com.solarwidget.sunsynk

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.style.ReplacementSpan

/** Text drawn as a small rounded chip: a soft tinted background with coloured text ("● Solar"). */
class ChipSpan(private val bg: Int, private val fg: Int, private val radius: Float, private val padH: Float) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        (paint.measureText(text, start, end) + padH * 2).toInt()

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val w = paint.measureText(text, start, end)
        val fm = paint.fontMetrics
        val padV = (bottom - top) * 0.08f
        val rect = RectF(x, y + fm.ascent - padV, x + w + padH * 2, y + fm.descent + padV)
        val old = paint.color
        paint.color = bg
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.color = fg
        canvas.drawText(text, start, end, x + padH, y.toFloat(), paint)
        paint.color = old
    }
}
