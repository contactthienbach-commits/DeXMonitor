package com.thienbach.dexmonitor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.max
import kotlin.math.min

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

/** 270-degree ring gauge with a big value in the middle and a small label in the bottom gap. */
class RingGaugeView(context: Context) : View(context) {
    private var fraction = 0f
    private var ringColor = 0xFF69B4FF.toInt()
    private var valueText = "N/A"
    private var labelText = ""
    private val rect = RectF()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xFF1C2638.toInt()
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF2F5FA.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8E9AAF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    fun set(value: Float, color: Int, text: String, label: String) {
        fraction = value.coerceIn(0f, 1f)
        ringColor = color
        valueText = text
        labelText = label
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = View.MeasureSpec.getSize(widthMeasureSpec)
        val cap = (104f * resources.displayMetrics.density).toInt()
        setMeasuredDimension(w, min(w, cap))
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val d = resources.displayMetrics.density
        val stroke = size * 0.085f
        val pad = stroke * 0.85f + 2f * d
        val cx = width / 2f
        val cy = height / 2f
        rect.set(cx - size / 2f + pad, cy - size / 2f + pad, cx + size / 2f - pad, cy + size / 2f - pad)
        track.strokeWidth = stroke
        arc.strokeWidth = stroke
        arc.color = ringColor
        canvas.drawArc(rect, 135f, 270f, false, track)
        if (fraction > 0.003f) {
            arc.color = (ringColor and 0x00FFFFFF) or 0x33000000
            arc.strokeWidth = stroke * 1.6f
            canvas.drawArc(rect, 135f, 270f * fraction, false, arc)
            arc.color = ringColor
            arc.strokeWidth = stroke
            canvas.drawArc(rect, 135f, 270f * fraction, false, arc)
        }
        val diameter = rect.width()
        val factor = if (valueText.length <= 4) 0.27f else if (valueText.length <= 6) 0.21f else 0.16f
        valuePaint.textSize = diameter * factor
        canvas.drawText(valueText, cx, cy + valuePaint.textSize * 0.32f, valuePaint)
        labelPaint.textSize = diameter * 0.115f
        canvas.drawText(labelText, cx, cy + diameter * 0.46f, labelPaint)
    }
}

/** Tiny rolling line with a soft fill, auto-scaled to the largest value seen in the window. */
class SparkView(context: Context, private val lineColor: Int) : View(context) {
    private val values = ArrayDeque<Float>()
    private val capacity = 60
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
        color = lineColor
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = (lineColor and 0x00FFFFFF) or 0x30000000
    }

    fun add(value: Float?) {
        values.addLast(value ?: 0f)
        while (values.size > capacity) values.removeFirst()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val count = values.size
        if (count < 2) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val top = 3f
        val bottom = h - 2f
        val peak = max(1f, values.maxOrNull() ?: 1f)
        val step = w / (capacity - 1)
        val linePath = Path()
        val fillPath = Path()
        values.forEachIndexed { index, value ->
            val x = w - (count - 1 - index) * step
            val y = bottom - (value / peak) * (bottom - top)
            if (index == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, bottom)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(w, bottom)
        fillPath.close()
        canvas.drawPath(fillPath, fill)
        canvas.drawPath(linePath, line)
    }
}

/** Horizontal bar made of coloured segments (fractions of the full width). */
class StackBarView(context: Context) : View(context) {
    private var fractions: List<Float> = emptyList()
    private var colors: List<Int> = emptyList()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1C2638.toInt() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val rect = RectF()

    fun set(values: List<Float>, segmentColors: List<Int>) {
        fractions = values
        colors = segmentColors
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, track)
        clip.reset()
        clip.addRoundRect(rect, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        var x = 0f
        for (i in fractions.indices) {
            val segment = w * fractions[i].coerceIn(0f, 1f)
            if (segment <= 0f) continue
            paint.color = colors[i]
            canvas.drawRect(x, 0f, min(w, x + segment), h, paint)
            x += segment
        }
        canvas.restore()
    }
}

/** Seven-step scale (Android thermal status 0..6) with the current step highlighted. */
class LevelStripView(context: Context) : View(context) {
    private var level = -1
    private val palette = intArrayOf(
        0xFF6EDC96.toInt(), 0xFF78DCC8.toInt(), 0xFFFFD666.toInt(), 0xFFFFB04A.toInt(),
        0xFFFF6363.toInt(), 0xFFFF3C5A.toInt(), 0xFFE650C8.toInt()
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun set(value: Int) {
        level = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val gap = 4f * d
        val n = palette.size
        val segW = (w - gap * (n - 1)) / n
        if (segW <= 0f) return
        for (i in 0 until n) {
            val alpha = if (i == level) 255 else if (i < level) 120 else 50
            paint.color = (palette[i] and 0x00FFFFFF) or (alpha shl 24)
            val inset = if (i == level) 0f else h * 0.22f
            val x = i * (segW + gap)
            rect.set(x, inset, x + segW, h - inset)
            canvas.drawRoundRect(rect, 3f * d, 3f * d, paint)
        }
    }
}
