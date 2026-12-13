package com.copilot.amaze.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.copilot.amaze.R

/** Simple sparkline: polyline + last-point dot, optional ±band rectangle. */
class SparkView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var values: List<Double> = emptyList()
        set(v) { field = v; invalidate() }
    var bandLow: Double? = null
    var bandHigh: Double? = null

    private val linePaint: Paint = Ui.strokePaint(context, R.color.ink2, 2f)
    private val dotPaint: Paint = Ui.fillPaint(context, R.color.ink2)
    private val bandPaint: Paint = Ui.fillPaint(context, R.color.good_tint)
    private val path = Path()

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        linePaint.color = Ui.color(context, R.color.ink2)
        dotPaint.color = Ui.color(context, R.color.ink2)
        bandPaint.color = Ui.color(context, R.color.good_tint)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val vals = values
        if (vals.isEmpty() || width == 0 || height == 0) return
        val minV = (vals + listOfNotNull(bandLow, bandHigh)).min()
        val maxV = (vals + listOfNotNull(bandLow, bandHigh)).max()
        val range = (maxV - minV).takeIf { it > 0 } ?: 1.0
        fun y(v: Double): Float = (height - ((v - minV) / range).toFloat() * height)

        val lo = bandLow; val hi = bandHigh
        if (lo != null && hi != null) {
            canvas.drawRect(0f, y(hi), width.toFloat(), y(lo), bandPaint)
        }
        path.reset()
        vals.forEachIndexed { index, v ->
            val x = if (vals.size == 1) width / 2f else index.toFloat() / (vals.size - 1) * width
            if (index == 0) path.moveTo(x, y(v)) else path.lineTo(x, y(v))
        }
        canvas.drawPath(path, linePaint)
        val lastX = width.toFloat()
        val lastY = y(vals.last())
        canvas.drawCircle(lastX - Ui.dp(context, 3f), lastY, Ui.dp(context, 3f), dotPaint)
    }
}
