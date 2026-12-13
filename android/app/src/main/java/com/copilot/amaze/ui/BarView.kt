package com.copilot.amaze.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.copilot.amaze.R

/** Horizontal bar with rounded track/fill; fill colour supplied by caller. */
class BarView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var fraction: Float = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var fillColorRes: Int = R.color.good
        set(v) { field = v; fillPaint.color = Ui.color(context, v); invalidate() }
    var markerFraction: Float? = null
        set(v) { field = v; invalidate() }

    private val fillPaint: Paint = Ui.fillPaint(context, R.color.good)
    private val trackPaint: Paint = Ui.fillPaint(context, R.color.surface_sunken)
    private val markerPaint: Paint = Ui.fillPaint(context, R.color.ink)
    private val rect = RectF()

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        fillPaint.color = Ui.color(context, fillColorRes)
        trackPaint.color = Ui.color(context, R.color.surface_sunken)
        markerPaint.color = Ui.color(context, R.color.ink)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = height.toFloat()
        val w = width.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)
        val fillW = w * fraction
        if (fillW > 0f) {
            rect.set(0f, 0f, maxOf(fillW, h), h)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }
        markerFraction?.let { m ->
            val x = (w * m.coerceIn(0f, 1f))
            val mw = Ui.dp(context, 2.5f)
            rect.set(x - mw / 2f, -Ui.dp(context, 2f), x + mw / 2f, h + Ui.dp(context, 2f))
            canvas.drawRoundRect(rect, mw / 2f, mw / 2f, markerPaint)
        }
    }
}
