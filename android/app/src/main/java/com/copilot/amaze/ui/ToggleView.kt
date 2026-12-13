package com.copilot.amaze.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.copilot.amaze.R

/** 64×36 dp switch per spec; the whole 72 dp row is the touch target in screens. */
class ToggleView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var checked: Boolean = false
        set(v) { field = v; invalidate() }
    var onChange: ((Boolean) -> Unit)? = null

    private val trackOn: Paint = Ui.fillPaint(context, R.color.accent)
    private val trackOff: Paint = Ui.fillPaint(context, R.color.line_strong)
    private val knobPaint: Paint = Ui.fillPaint(context, R.color.surface)
    private val rect = RectF()

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        trackOn.color = Ui.color(context, R.color.accent)
        trackOff.color = Ui.color(context, R.color.line_strong)
        knobPaint.color = Ui.color(context, R.color.surface)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = Ui.dp(context, 64f).toInt()
        val h = Ui.dp(context, 36f).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            checked = !checked
            onChange?.invoke(checked)
            performClick()
            return true
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, if (checked) trackOn else trackOff)
        val knobR = h / 2f - Ui.dp(context, 3f)
        val cx = if (checked) w - knobR - Ui.dp(context, 3f) else knobR + Ui.dp(context, 3f)
        canvas.drawCircle(cx, h / 2f, knobR, knobPaint)
    }
}
