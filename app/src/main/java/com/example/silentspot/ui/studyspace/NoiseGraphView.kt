package com.example.silentspot.ui.studyspace

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.example.silentspot.R

/**
 * Custom Canvas view that plots recent ambient noise readings (dB) as a smooth area
 * waveform alongside horizontal reference grid lines and a dashed red threshold line.
 */
class NoiseGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var decibelReadings: List<Float> = emptyList()
    private var thresholdDecibels: Float = 60f
    private val minGraphDb = 30f
    private val maxGraphDb = 100f

    private val density = resources.displayMetrics.density
    private val chartLeft = 32 * density
    private val chartTop = 10 * density
    private val chartRightPadding = 8 * density
    private val chartBottomPadding = 10 * density
    private val primaryColor = ContextCompat.getColor(context, R.color.colorPrimary)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryColor
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primaryColor
        style = Paint.Style.FILL
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.colorDivider)
        strokeWidth = density
    }

    private val thresholdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.colorNoisy)
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(8 * density, 6 * density), 0f)
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.colorTextMuted)
        textSize = 10 * density
    }

    private val linePath = Path()
    private val fillPath = Path()

    /**
     * PURPOSE: Updates the waveform points and threshold line, then requests a redraw.
     * INPUT: `values` (oldest-to-newest dB readings) and `threshold` (dB limit for dashed warning line).
     * PROCESS: Stores the readings/threshold on the view and calls `invalidate()`.
     * OUTPUT: Triggers `onDraw()` on the next frame.
     * CALLS: View.invalidate().
     */
    fun setData(values: List<Float>, threshold: Int) {
        decibelReadings = values
        thresholdDecibels = threshold.toFloat()
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        val chartBottom = height - chartBottomPadding
        val gradientTopColor = (primaryColor and 0x00FFFFFF) or 0x55000000
        val gradientBottomColor = primaryColor and 0x00FFFFFF
        fillPaint.shader = LinearGradient(
            0f,
            chartTop,
            0f,
            chartBottom,
            gradientTopColor,
            gradientBottomColor,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val chartRight = width - chartRightPadding
        val chartBottom = height - chartBottomPadding
        if (chartRight <= chartLeft || chartBottom <= chartTop) return

        fun mapDbToY(decibels: Float): Float {
            val clamped = decibels.coerceIn(minGraphDb, maxGraphDb)
            val normalized = (clamped - minGraphDb) / (maxGraphDb - minGraphDb)
            return chartBottom - normalized * (chartBottom - chartTop)
        }

        // Grid + labels
        for (gridDb in listOf(40f, 60f, 80f, 100f)) {
            val gridY = mapDbToY(gridDb)
            canvas.drawLine(chartLeft, gridY, chartRight, gridY, gridPaint)
            canvas.drawText(gridDb.toInt().toString(), 0f, gridY + 4 * density, labelPaint)
        }
        val thresholdY = mapDbToY(thresholdDecibels)
        canvas.drawLine(chartLeft, thresholdY, chartRight, thresholdY, thresholdPaint)

        if (decibelReadings.isEmpty()) {
            canvas.drawText("Waiting for readings...", chartLeft + 8 * density, (chartTop + chartBottom) / 2, labelPaint)
            return
        }

        if (decibelReadings.size == 1) {
            val singleY = mapDbToY(decibelReadings.first())
            canvas.drawCircle(chartLeft + 8 * density, singleY, 4 * density, dotPaint)
            canvas.drawText("Collecting more readings...", chartLeft + 20 * density, (chartTop + chartBottom) / 2, labelPaint)
            return
        }

        val stepWidth = (chartRight - chartLeft) / (decibelReadings.size - 1)
        linePath.reset()
        var lastX = chartLeft
        var lastY = chartBottom

        decibelReadings.forEachIndexed { index, readingDb ->
            val pointX = chartLeft + index * stepWidth
            val pointY = mapDbToY(readingDb)
            if (index == 0) linePath.moveTo(pointX, pointY) else linePath.lineTo(pointX, pointY)
            lastX = pointX
            lastY = pointY
        }

        fillPath.reset()
        fillPath.set(linePath)
        fillPath.lineTo(chartRight, chartBottom)
        fillPath.lineTo(chartLeft, chartBottom)
        fillPath.close()

        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)
        canvas.drawCircle(lastX, lastY, 4 * density, dotPaint)
    }
}
