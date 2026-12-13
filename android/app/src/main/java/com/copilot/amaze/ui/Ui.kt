package com.copilot.amaze.ui

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R
import java.util.Locale
import kotlin.math.roundToInt

/** Token paints and shared lightweight views. Colours come from resources only. */
object Ui {
    fun color(context: Context, resId: Int): Int = context.getColor(resId)
    fun dp(context: Context, value: Float): Float = value * context.resources.displayMetrics.density
    fun sp(context: Context, value: Float): Float = value * context.resources.displayMetrics.scaledDensity
    fun dimen(context: Context, resId: Int): Int = context.resources.getDimensionPixelSize(resId)

    fun textPaint(context: Context, sizeSp: Float, colorRes: Int, bold: Boolean = false, mono: Boolean = false): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sp(context, sizeSp)
            color = color(context, colorRes)
            typeface = if (mono) Typeface.MONOSPACE else if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            fontFeatureSettings = "tnum"
        }

    fun fillPaint(context: Context, colorRes: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = color(context, colorRes)
    }

    fun strokePaint(context: Context, colorRes: Int, widthDp: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = color(context, colorRes)
        strokeWidth = dp(context, widthDp)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun roundedFill(context: Context, colorRes: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp)
            setColor(color(context, colorRes))
        }

    fun roundedStroke(context: Context, fillRes: Int, strokeRes: Int, radiusDp: Float, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp)
            setColor(color(context, fillRes))
            setStroke(maxOf(1, dp(context, strokeDp).roundToInt()), color(context, strokeRes))
        }

    fun pressedBackground(normal: GradientDrawable, pressed: GradientDrawable): StateListDrawable =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }

    fun card(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedStroke(context, R.color.surface, R.color.line, 20f)
        val pad = dimen(context, R.dimen.space_24)
        setPadding(pad, pad, pad, pad)
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun text(context: Context, value: String, sizeSp: Float, colorRes: Int, bold: Boolean = false, mono: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            textSize = sizeSp
            setTextColor(color(context, colorRes))
            typeface = if (mono) Typeface.MONOSPACE else if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            fontFeatureSettings = "tnum"
            includeFontPadding = false
        }

    fun label(context: Context, value: String): TextView =
        text(context, value.uppercase(Locale.US), 15f, R.color.ink3, bold = true).apply { letterSpacing = 0.08f }

    fun button(context: Context, label: String, primary: Boolean = true, danger: Boolean = false): TextView {
        val view = text(context, label, 20f, R.color.ink, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dimen(context, R.dimen.touch_min)
            setPadding(dimen(context, R.dimen.space_24), 0, dimen(context, R.dimen.space_24), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dimen(context, R.dimen.button_height))
        }
        if (danger) {
            view.background = pressedBackground(
                roundedStroke(context, R.color.surface, R.color.crit, 14f, 1.5f),
                roundedFill(context, R.color.crit_tint, 14f)
            )
            view.setTextColor(color(context, R.color.crit_text))
        } else if (primary) {
            view.background = pressedBackground(
                roundedFill(context, R.color.accent, 14f),
                // Visible press feedback: a glance confirms the tap registered.
                roundedFill(context, R.color.accent, 14f).apply { alpha = 190 }
            )
            view.setTextColor(color(context, R.color.surface))
        } else {
            view.background = pressedBackground(
                roundedStroke(context, R.color.surface, R.color.line_strong, 14f, 1.5f),
                roundedFill(context, R.color.surface_sunken, 14f)
            )
            view.setTextColor(color(context, R.color.ink))
        }
        return view
    }

    fun chip(context: Context, label: String, variant: String = "neutral"): TextView {
        val (fill, txt) = when (variant) {
            "good" -> R.color.good_tint to R.color.good
            "warn" -> R.color.warn_tint to R.color.warn_text
            "crit" -> R.color.crit_tint to R.color.crit_text
            "info" -> R.color.info_tint to R.color.info
            else -> R.color.surface_sunken to R.color.ink2
        }
        return text(context, label, 15f, txt, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 9999f
                setColor(color(context, fill))
                setStroke(1, color(context, R.color.line))
            }
            setPadding(dimen(context, R.dimen.space_12), dimen(context, R.dimen.space_8), dimen(context, R.dimen.space_12), dimen(context, R.dimen.space_8))
            minHeight = dimen(context, R.dimen.chip_height)
        }
    }

    fun divider(context: Context): View = View(context).apply {
        setBackgroundColor(color(context, R.color.line))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    fun row(context: Context, title: String, value: String, subtitle: String? = null): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dimen(context, R.dimen.touch_min)
            setPadding(0, dimen(context, R.dimen.space_8), 0, dimen(context, R.dimen.space_8))
        }
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        left.addView(text(context, title, 20f, R.color.ink))
        if (!subtitle.isNullOrBlank()) left.addView(text(context, subtitle, 15f, R.color.ink3))
        root.addView(left)
        root.addView(text(context, value, 20f, R.color.ink2))
        return root
    }
}

