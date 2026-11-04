package com.xalgo.factorytest

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.TypedValue
import android.view.View
import android.view.ScaleGestureDetector
import android.widget.HorizontalScrollView
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class MicPerformanceView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var samples = ShortArray(0)
    private var spectrum = DoubleArray(0)
    private var title = "PCM 波形"
    // 0.5 dp/sample: a 1 kHz cycle occupies 8 dp at 16 kHz.
    // Zero means fit the complete recording in the viewport by default.
    private var sampleSpacingDp = 0f
    private val axisWidthDp = 42f

    fun setData(value: ShortArray, spectrumValue: DoubleArray = DoubleArray(0)) {
        samples = value
        spectrum = spectrumValue
        requestLayout()
        invalidate()
        (parent as? HorizontalScrollView)?.scrollTo(0, 0)
    }
    fun setTitle(value: String) { title = value; invalidate() }
    fun showOverview() { sampleSpacingDp = 0f; updateScale() }
    fun zoomBy(factor: Float) {
        val current = if (sampleSpacingDp > 0f) sampleSpacingDp else
            max(1, width - 1).toFloat() / max(1, samples.size - 1) / density
        sampleSpacingDp = (current * factor).coerceIn(0.001f, 4f)
        updateScale()
    }
    private fun updateScale() {
        requestLayout()
        invalidate()
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val viewport = (parent as? HorizontalScrollView)?.width?.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels * 0.85f).toInt()
        val desired = if (sampleSpacingDp == 0f) viewport else
            max(viewport, ceil(max(0, samples.size - 1) * sampleSpacingDp * density).toInt() + 1)
        setMeasuredDimension(resolveSize(desired, widthMeasureSpec),
            resolveSize((260 * density).toInt(), heightMeasureSpec))
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        if (width < 2 || height < 2) return
        val clip = canvas.clipBounds
        val axisWidth = axisWidthDp * density
        val plotLeft = axisWidth
        val left = max(plotLeft.toInt(), clip.left)
        val right = min(width - 1, clip.right)
        val top = 30f * density
        val bottom = max(top + 1f, height - 30f * density)
        val mid = (top + bottom) / 2f
        val amplitude = (bottom - top) / 2f
        paint.style = Paint.Style.FILL
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        paint.color = Color.DKGRAY
        val durationMs = samples.size * 1000.0 / 16000.0
        canvas.drawText("$title  ${String.format(Locale.US, "%.1f", durationMs)} ms", plotLeft + 8f * density, 20f * density, paint)
        val levels = floatArrayOf(1f, 0.5f, 0f, -0.5f, -1f)
        paint.textAlign = Paint.Align.RIGHT
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        for (level in levels) {
            val y = mid - level * amplitude
            paint.color = if (level == 0f) Color.GRAY else if (kotlin.math.abs(level) == 1f) 0xFFCC5555.toInt() else 0xFFE0E0E0.toInt()
            paint.strokeWidth = density
            canvas.drawLine(plotLeft, y, right.toFloat(), y, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.DKGRAY
            canvas.drawText(String.format(Locale.US, "%+.1f", level), plotLeft - 5f * density, y + paint.textSize * 0.35f, paint)
        }
        paint.textAlign = Paint.Align.LEFT
        if (samples.isEmpty()) return
        val last = samples.size - 1
        val plotWidth = max(2f, width - plotLeft)
        val scale = last.toDouble() / (plotWidth - 1.0)
        // Draw min/max in each pixel bin when zoomed out. Skipping individual
        // samples aliases high-frequency PCM and can hide peaks or the tail.
        paint.color = 0xFF1565C0.toInt()
        paint.strokeWidth = max(1f, density)
        var previousY = mid
        for (x in max(plotLeft.toInt(), left - 1)..right) {
            val localX = x - plotLeft
            val from = floor(localX * scale).toInt().coerceIn(0, last)
            val endExclusive = if (x == width - 1) samples.size else
                max(from + 1, ceil((localX + 1) * scale).toInt()).coerceAtMost(samples.size)
            if (scale <= 1.0) {
                val next = min(from + 1, last)
                val fraction = localX * scale - from
                val value = samples[from] + (samples[next].toDouble() - samples[from]) * fraction
                val y = mid - value.toFloat() / 32768f * amplitude
                if (x > max(plotLeft.toInt(), left - 1)) canvas.drawLine((x - 1).toFloat(), previousY, x.toFloat(), y, paint)
                previousY = y
            } else {
                var low = samples[from].toInt()
                var high = low
                for (i in from + 1 until endExclusive) {
                    low = min(low, samples[i].toInt())
                    high = max(high, samples[i].toInt())
                }
                val yHigh = mid - high / 32768f * amplitude
                val yLow = mid - low / 32768f * amplitude
                if (low == high) canvas.drawPoint(x.toFloat(), yLow, paint)
                else canvas.drawLine(x.toFloat(), yHigh, x.toFloat(), yLow, paint)
            }
        }
        val msPerPixel = scale / 16.0
        if (msPerPixel > 0) {
            val targetMs = 80 * density * msPerPixel
            var tickMs = 1.0
            while (tickMs < targetMs) tickMs *= 2
            var timeMs = ceil((left - plotLeft) * msPerPixel / tickMs) * tickMs
            while (timeMs <= (right - plotLeft) * msPerPixel) {
                val x = plotLeft + (timeMs / msPerPixel).toFloat()
                paint.color = Color.GRAY
                canvas.drawLine(x, bottom, x, bottom + 4f * density, paint)
                canvas.drawText(String.format(Locale.US, "%.0f ms", timeMs), x + 2f * density, height - 8f * density, paint)
                timeMs += tickMs
            }
        }
        if (spectrum.isNotEmpty()) {
            paint.color = 0xFFEF6C00.toInt()
            val barW = width.toFloat() / spectrum.size
            for (i in max(0, floor(left / barW).toInt())..min(spectrum.lastIndex, ceil(right / barW).toInt())) {
                val h = spectrum[i].coerceIn(0.0, 1.0).toFloat() * amplitude
                canvas.drawLine(i * barW, bottom, i * barW, bottom - h, paint)
            }
        }
    }
}

/** Fixed title and amplitude scale, drawn above the scrolling waveform. */
class MicWaveFixedOverlay(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var sampleCount = 0

    fun setData(value: ShortArray) {
        sampleCount = value.size
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width < 2 || height < 2) return
        val axisWidth = 42f * density
        val top = 30f * density
        val bottom = max(top + 1f, height - 30f * density)
        val mid = (top + bottom) / 2f
        val amplitude = (bottom - top) / 2f
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawRect(0f, 0f, width.toFloat(), top, paint)
        canvas.drawRect(0f, top, axisWidth, height.toFloat(), paint)

        paint.textAlign = Paint.Align.LEFT
        paint.color = Color.DKGRAY
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        val durationMs = sampleCount * 1000.0 / 16000.0
        canvas.drawText("PCM 波形  ${String.format(Locale.US, "%.1f", durationMs)} ms", axisWidth + 8f * density, 20f * density, paint)

        paint.textAlign = Paint.Align.RIGHT
        for (level in floatArrayOf(1f, 0.5f, 0f, -0.5f, -1f)) {
            val y = mid - level * amplitude
            paint.color = Color.DKGRAY
            canvas.drawText(String.format(Locale.US, "%+.1f", level), axisWidth - 5f * density, y + paint.textSize * 0.35f, paint)
        }
        paint.textAlign = Paint.Align.LEFT
    }
}

/** Horizontal pan comes from HorizontalScrollView; pinch zoom is handled here. */
class MicWaveScrollView(context: Context) : HorizontalScrollView(context) {
    private val detector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            requestDisallowInterceptTouchEvent(true)
            return true
        }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            (getChildAt(0) as? MicPerformanceView)?.zoomBy(detector.scaleFactor)
            return true
        }
        override fun onScaleEnd(detector: ScaleGestureDetector) {
            requestDisallowInterceptTouchEvent(false)
        }
    })

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        detector.onTouchEvent(event)
        return super.onTouchEvent(event)
    }
}
