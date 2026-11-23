package com.thienbach.dexmonitor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import kotlin.math.max

/** Thin rounded progress bar. */
class ThinBarView(context: Context) : View(context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF263040.toInt() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF69B4FF.toInt() }
    private var fraction = 0f

    fun set(value: Float, color: Int) {
        fraction = value.coerceIn(0f, 1f)
        fill.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        canvas.drawRoundRect(0f, 0f, w, h, r, r, track)
        if (fraction > 0f) canvas.drawRoundRect(0f, 0f, max(h, w * fraction), h, r, r, fill)
    }
}

/** One vertical bar per CPU core showing its current clock (MHz). */
class CoreBarsView(context: Context) : View(context) {
    private var clocks: List<Int> = emptyList()
    private var maxSeen = 1000
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF263040.toInt() }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF69B4FF.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8E9AAF.toInt()
        textAlign = Paint.Align.CENTER
    }

    fun set(values: List<Int>) {
        clocks = values
        val top = values.maxOrNull() ?: 0
        if (top > maxSeen) maxSeen = top
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val n = clocks.size
        if (n == 0) return
        val d = resources.displayMetrics.density
        textPaint.textSize = 9f * d
        val labelH = 13f * d
        val gap = 6f * d
        val barW = (width - gap * (n - 1)) / n
        val chartH = height - labelH
        if (barW <= 0f || chartH <= 0f) return
        val radius = 3f * d
        for (i in 0 until n) {
            val x = i * (barW + gap)
            canvas.drawRoundRect(x, 0f, x + barW, chartH, radius, radius, trackPaint)
            val h = chartH * (clocks[i].toFloat() / maxSeen).coerceIn(0f, 1f)
            if (h > 0f) canvas.drawRoundRect(x, chartH - h, x + barW, chartH, radius, radius, barPaint)
            canvas.drawText(clocks[i].toString(), x + barW / 2f, height - 2f * d, textPaint)
        }
    }
}
