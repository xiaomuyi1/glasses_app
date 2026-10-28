package com.xalgo.factorytest

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.abs
import kotlin.math.max

class BioWaveformView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val samples = ArrayDeque<Int>()
    private val capacity = 4096
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(43, 66, 86); strokeWidth = 1f }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0, 220, 180); strokeWidth = 2f; style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 11f * resources.displayMetrics.scaledDensity; isFakeBoldText = true }
    private var title = "Bio"
    private var result = ""
    fun configure(value: String) { title = value; clearSamples() }
    fun clearSamples() { samples.clear(); result = ""; invalidate() }
    fun appendSamples(values: IntArray) {
        values.forEach { samples.addLast(it) }
        while (samples.size > capacity) samples.removeFirst()
        if (samples.size >= 256) {
            val min = samples.minOrNull() ?: 0
            val max = samples.maxOrNull() ?: 0
            val saturated = samples.count { abs(it.toLong()) >= 235000L }
            result = when {
                saturated * 2 >= samples.size -> "贴轨/饱和"
                max.toLong() - min.toLong() < 100 -> "信号过小"
                else -> "信号正常"
            }
        }
        postInvalidateOnAnimation()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(11, 31, 51))
        val w = width.toFloat(); val h = height.toFloat()
        for (i in 1..4) canvas.drawLine(w * i / 5f, 0f, w * i / 5f, h, gridPaint)
        canvas.drawLine(0f, h / 2f, w, h / 2f, gridPaint)
        canvas.drawText(title, 8f * density, 17f * density, textPaint)
        if (result.isNotEmpty()) {
            textPaint.color = if (result == "信号正常") Color.rgb(120, 255, 140) else Color.rgb(255, 150, 80)
            canvas.drawText(result, max(8f * density, w - textPaint.measureText(result) - 8f * density), h - 7f * density, textPaint)
            textPaint.color = Color.WHITE
        }
        if (samples.size < 2) return
        val values = samples.toList(); val mean = values.average()
        var half = values.maxOf { abs(it - mean) }; if (half < 50.0) half = 50.0
        val path = Path()
        values.forEachIndexed { index, value ->
            val x = 1f + index * (w - 2f) / (values.size - 1).toFloat()
            val y = h / 2f - ((value - mean) / half * h * 0.38).toFloat()
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, wavePaint)
    }
}
