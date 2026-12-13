package com.copilot.amaze.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.copilot.amaze.R

/** Runtime/day-night tokens. Resource colours remain the source of truth. */
object Ui {
    fun color(context: Context, resId: Int): Int = context.getColor(resId)

    fun textPaint(sizeSp: Float, color: Int, bold: Boolean = false, mono: Boolean = false): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sizeSp * if (mono) 1f else 1f
            this.color = color
            typeface = if (mono) Typeface.MONOSPACE else if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            // Font scale is applied by Android for TextPaint created from resources/views;
            // Canvas paints use the pixel size supplied by callers.
        }

    fun dp(context: Context, value: Float): Float = value * context.resources.displayMetrics.density
    fun sp(context: Context, value: Float): Float = value * context.resources.displayMetrics.scaledDensity

    val transparent: Int = Color.TRANSPARENT
    val white: Int = Color.WHITE
}
