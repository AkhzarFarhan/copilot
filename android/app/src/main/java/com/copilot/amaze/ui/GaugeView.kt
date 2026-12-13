package com.copilot.amaze.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.copilot.amaze.R

/** 240° coolant gauge (40–120 °C) with zone ticks and an optional fan-peak tick. */
class GaugeView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var value: Double? = null
        set(v) { field = v; invalidate() }
    var fanPeak: Double? = null
        set(v) { field = v; invalidate() }

    private val arc = RectF()
    private lateinit var trackPaint: Paint
    private lateinit var valuePaint: Paint
    private lateinit var textPaint: Paint
    private lateinit var tickPaint: Paint
    private lateinit var infoPaint: Paint
    private lateinit var warnPaint: Paint
    private lateinit var critPaint: Paint

    init { initPaints() }

    private fun initPaints() {
        trackPaint = Ui.strokePaint(context, R.color.line, 18f)
        valuePaint = Ui.strokePaint(context, R.color.good, 18f)
        textPaint = Ui.textPaint(context, 72f, R.color.ink, bold = true)
        tickPaint = Ui.strokePaint(context, R.color.ink3, 2f)
        infoPaint = Ui.strokePaint(context, R.color.info, 4f)
        warnPaint = Ui.strokePaint(context, R.color.warn, 4f)
        critPaint = Ui.strokePaint(context, R.color.crit, 4f)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        initPaints()
        invalidate()
    }

    private fun fractionFor(celsius: Double): Float =
        ((celsius - 40.0) / 80.0).toFloat().coerceIn(0f, 1f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val stroke = Ui.dp(context, 18f)
        val pad = stroke + Ui.dp(context, 10f)
        val size = minOf(width, height).toFloat()
        val radius = (size / 2f) - pad
        if (radius <= 0f) return
        val cx = width / 2f
        val cy = height / 2f + Ui.dp(context, 6f)
        arc.set(cx - radius, cy - radius, cx + radius, cy + radius)
        val startAngle = 150f
        val sweepTotal = 240f

        canvas.drawArc(arc, startAngle, sweepTotal, false, trackPaint)

        // Zone ticks just outside the arc: info 40-60, warn 100-103, crit 103-120.
        fun tick(temp: Double, paint: Paint) {
            val angle = Math.toRadians((startAngle + sweepTotal * fractionFor(temp)).toDouble())
            val r1 = radius + stroke / 2f + Ui.dp(context, 2f)
            val r2 = r1 + Ui.dp(context, 8f)
            canvas.drawLine(
                cx + (r1 * kotlin.math.cos(angle)).toFloat(), cy + (r1 * kotlin.math.sin(angle)).toFloat(),
                cx + (r2 * kotlin.math.cos(angle)).toFloat(), cy + (r2 * kotlin.math.sin(angle)).toFloat(),
                paint
            )
        }
        tick(40.0, infoPaint); tick(60.0, infoPaint)
        tick(100.0, warnPaint); tick(103.0, warnPaint)
        tick(103.0, critPaint); tick(120.0, critPaint)

        fanPeak?.let { peak ->
            if (peak in 40.0..120.0) tick(peak, tickPaint)
        }

        val v = value
        val zoneRes = Fmt.coolantColorRes(v)
        valuePaint.color = Ui.color(context, zoneRes)
        textPaint.color = Ui.color(context, zoneRes)
        if (v != null) {
            canvas.drawArc(arc, startAngle, sweepTotal * fractionFor(v), false, valuePaint)
        }
        val label = if (v == null) "--" else v.toInt().toString()
        val textSize = textPaint.textSize
        val textWidth = textPaint.measureText(label)
        canvas.drawText(label, cx - textWidth / 2f, cy + textSize * 0.35f, textPaint)

        // Unit under the number.
        val unitPaint = Ui.textPaint(context, 20f, R.color.ink2, bold = true)
        val unit = "°C"
        canvas.drawText(unit, cx - unitPaint.measureText(unit) / 2f, cy + textSize * 0.35f + Ui.dp(context, 28f), unitPaint)
    }
}
