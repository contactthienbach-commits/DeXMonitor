package com.thienbach.dexmonitor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.max

/** Rolling CPU/RAM history chart (about 2 minutes), drawn with filled areas; no charting dependency. */
class MiniHistoryView(context: Context) : View(context) {
    private val cpu = ArrayDeque<Float>()
    private val ram = ArrayDeque<Float>()
    private val maxSamples = 120

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x334F5B6B; strokeWidth = 1f }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7F8CA0.toInt()
        textAlign = Paint.Align.RIGHT
    }
    private val cpuLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF69B4FF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.4f }
    private val cpuFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x3369B4FF; style = Paint.Style.FILL }
    private val ramLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFBEA0FF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.4f }
    private val ramFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22BEA0FF; style = Paint.Style.FILL }

    fun addSample(cpuPercent: Int?, ramPercent: Int?) {
        append(cpu, cpuPercent?.coerceIn(0, 100)?.toFloat())
        append(ram, ramPercent?.coerceIn(0, 100)?.toFloat())
        postInvalidateOnAnimation()
    }

    private fun append(list: ArrayDeque<Float>, value: Float?) {
        list.addLast(value ?: Float.NaN)
        while (list.size > maxSamples) list.removeFirst()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val left = 30f * d
        val right = width.toFloat() - 4f * d
        val top = 6f * d
        val bottom = height.toFloat() - 6f * d
        if (right <= left || bottom <= top) return
        labelPaint.textSize = 9f * d
        val marks = intArrayOf(100, 50, 0)
        for (mark in marks) {
            val y = bottom - (mark / 100f) * (bottom - top)
            canvas.drawLine(left, y, right, y, gridPaint)
            canvas.drawText(mark.toString(), left - 5f * d, y + 3f * d, labelPaint)
        }
        drawSeries(canvas, ram, ramLine, ramFill, left, top, right, bottom)
        drawSeries(canvas, cpu, cpuLine, cpuFill, left, top, right, bottom)
    }

    private fun drawSeries(canvas: Canvas, values: ArrayDeque<Float>, line: Paint, fill: Paint, left: Float, top: Float, right: Float, bottom: Float) {
        val count = values.size
        if (count < 2) return
        val step = (right - left) / max(1, maxSamples - 1)
        val linePath = Path()
        val fillPath = Path()
        var started = false
        var lastX = 0f
        values.forEachIndexed { index, value ->
            if (value.isNaN()) {
                if (started) {
                    fillPath.lineTo(lastX, bottom)
                    fillPath.close()
                    started = false
                }
                return@forEachIndexed
            }
            val x = right - (count - 1 - index) * step
            val y = bottom - (value / 100f) * (bottom - top)
            if (!started) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, bottom)
                fillPath.lineTo(x, y)
                started = true
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            lastX = x
        }
        if (started) {
            fillPath.lineTo(lastX, bottom)
            fillPath.close()
        }
        canvas.drawPath(fillPath, fill)
        canvas.drawPath(linePath, line)
    }
}
