package com.copilot.amaze.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Line icons on a 24-unit grid (ANDROID_UI_SPEC 2.5): 2-unit stroke, round
 * caps and joins. Drawn straight onto a Canvas, so they scale cleanly and never
 * depend on which symbols a font happens to have.
 */
enum class Icon {
    DRIVE, TRIP, HEALTH, TOOLS, SETTINGS, DIAG, CHECK, ALERT, INFO, UP, DOWN, REC, LOCK, CLOSE, CHEVRON, THEME, PLAY,
    /** Solid arrows for the shift hint: they read at a glance where a thin chevron doesn't. */
    SHIFT_UP, SHIFT_DOWN, BACKSPACE, DASH, QUESTION,
    /** The road rising or dropping: a speed breaker, a pothole. */
    BREAKER, POTHOLE, SOUND, MUTE
}

object Icons {
    private val path = Path()
    private val oval = RectF()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** Draws [icon] centred at ([cx], [cy]) with the given pixel [size]. Main thread only. */
    fun draw(c: Canvas, icon: Icon, cx: Float, cy: Float, size: Float, color: Int) {
        val s = size / 24f
        stroke.color = color
        stroke.strokeWidth = 2f * s
        fill.color = color
        current = c
        c.save()
        c.translate(cx - 12 * s, cy - 12 * s)
        c.scale(s, s)
        stroke.strokeWidth = 2f
        path.reset()
        when (icon) {
            Icon.DRIVE -> {
                oval.set(3f, 5f, 21f, 23f)
                c.drawArc(oval, 150f, 240f, false, stroke)
                line(12f, 14f, 16.5f, 9f)
                c.drawCircle(12f, 14f, 1.6f, fill)
            }
            Icon.TRIP -> {
                c.drawCircle(6f, 18f, 2.2f, stroke)
                c.drawCircle(18f, 6f, 2.2f, stroke)
                path.moveTo(8.2f, 18f); path.lineTo(14f, 18f)
                path.cubicTo(18f, 18f, 18f, 12f, 14f, 12f)
                path.lineTo(10f, 12f)
                path.cubicTo(6f, 12f, 6f, 6f, 10f, 6f)
                path.lineTo(15.8f, 6f)
                c.drawPath(path, stroke)
            }
            Icon.HEALTH -> {
                path.moveTo(12f, 20f)
                path.cubicTo(4f, 14f, 2f, 10f, 4.5f, 6.5f)
                path.cubicTo(7f, 3.5f, 10.5f, 4.5f, 12f, 7f)
                path.cubicTo(13.5f, 4.5f, 17f, 3.5f, 19.5f, 6.5f)
                path.cubicTo(22f, 10f, 20f, 14f, 12f, 20f)
                c.drawPath(path, stroke)
                path.reset()
                path.moveTo(6f, 12f); path.lineTo(9f, 12f); path.lineTo(10.5f, 9.5f)
                path.lineTo(13f, 14.5f); path.lineTo(14.5f, 12f); path.lineTo(18f, 12f)
                c.drawPath(path, stroke)
            }
            Icon.TOOLS -> {
                path.moveTo(14.5f, 4f)
                path.cubicTo(17.5f, 3f, 21f, 6.5f, 20f, 9.5f)
                path.lineTo(17f, 9.5f); path.lineTo(14.5f, 7f); path.lineTo(14.5f, 4f)
                c.drawPath(path, stroke)
                line(15.5f, 8.5f, 5f, 19f)
                c.drawCircle(5f, 19f, 1.2f, fill)
            }
            Icon.SETTINGS -> {
                line(4f, 6f, 20f, 6f); line(4f, 12f, 20f, 12f); line(4f, 18f, 20f, 18f)
                c.drawCircle(9f, 6f, 2.2f, fill); c.drawCircle(15f, 12f, 2.2f, fill); c.drawCircle(7f, 18f, 2.2f, fill)
            }
            Icon.DIAG -> {
                oval.set(6f, 6f, 18f, 18f)
                c.drawRoundRect(oval, 2f, 2f, stroke)
                var p = 9f
                while (p <= 15f) {
                    line(p, 3f, p, 6f); line(p, 18f, p, 21f); line(3f, p, 6f, p); line(18f, p, 21f, p)
                    p += 3f
                }
            }
            Icon.CHECK -> {
                path.moveTo(5f, 12.5f); path.lineTo(10f, 17.5f); path.lineTo(19f, 7f)
                c.drawPath(path, stroke)
            }
            Icon.ALERT -> {
                path.moveTo(12f, 3.5f); path.lineTo(21.5f, 20f); path.lineTo(2.5f, 20f); path.close()
                c.drawPath(path, stroke)
                line(12f, 9.5f, 12f, 14f)
                c.drawCircle(12f, 17f, 1.2f, fill)
            }
            Icon.INFO -> {
                c.drawCircle(12f, 12f, 9f, stroke)
                line(12f, 11f, 12f, 16.5f)
                c.drawCircle(12f, 7.8f, 1.2f, fill)
            }
            Icon.UP -> { path.moveTo(5f, 15f); path.lineTo(12f, 8f); path.lineTo(19f, 15f); c.drawPath(path, stroke) }
            Icon.DOWN -> { path.moveTo(5f, 9f); path.lineTo(12f, 16f); path.lineTo(19f, 9f); c.drawPath(path, stroke) }
            Icon.REC -> c.drawCircle(12f, 12f, 6f, fill)
            Icon.LOCK -> {
                oval.set(5f, 11f, 19f, 21f)
                c.drawRoundRect(oval, 2f, 2f, stroke)
                oval.set(8f, 4f, 16f, 14f)
                c.drawArc(oval, 180f, 180f, false, stroke)
                line(8f, 9f, 8f, 11f); line(16f, 9f, 16f, 11f)
            }
            Icon.CLOSE -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
            Icon.CHEVRON -> { path.moveTo(9f, 5f); path.lineTo(16f, 12f); path.lineTo(9f, 19f); c.drawPath(path, stroke) }
            Icon.THEME -> {
                c.drawCircle(12f, 12f, 8f, stroke)
                path.moveTo(12f, 4f)
                oval.set(4f, 4f, 20f, 20f)
                path.arcTo(oval, -90f, 180f)
                path.close()
                c.drawPath(path, fill)
            }
            Icon.PLAY -> {
                path.moveTo(8f, 5f); path.lineTo(19f, 12f); path.lineTo(8f, 19f); path.close()
                c.drawPath(path, fill)
            }
            Icon.SHIFT_UP -> {
                path.moveTo(12f, 2.5f); path.lineTo(21.5f, 13f); path.lineTo(15.5f, 13f); path.lineTo(15.5f, 21.5f)
                path.lineTo(8.5f, 21.5f); path.lineTo(8.5f, 13f); path.lineTo(2.5f, 13f); path.close()
                c.drawPath(path, fill)
            }
            Icon.SHIFT_DOWN -> {
                path.moveTo(12f, 21.5f); path.lineTo(21.5f, 11f); path.lineTo(15.5f, 11f); path.lineTo(15.5f, 2.5f)
                path.lineTo(8.5f, 2.5f); path.lineTo(8.5f, 11f); path.lineTo(2.5f, 11f); path.close()
                c.drawPath(path, fill)
            }
            Icon.BACKSPACE -> {
                path.moveTo(9f, 5f); path.lineTo(21.5f, 5f); path.lineTo(21.5f, 19f); path.lineTo(9f, 19f)
                path.lineTo(2.5f, 12f); path.close()
                c.drawPath(path, stroke)
                line(12f, 9f, 18f, 15f); line(18f, 9f, 12f, 15f)
            }
            Icon.BREAKER -> {
                path.moveTo(1.5f, 17.5f); path.lineTo(5f, 17.5f)
                path.cubicTo(8f, 17.5f, 8f, 8f, 12f, 8f)
                path.cubicTo(16f, 8f, 16f, 17.5f, 19f, 17.5f)
                path.close()
                c.drawPath(path, fill)
                line(1.5f, 17.5f, 22.5f, 17.5f)
            }
            Icon.POTHOLE -> {
                path.moveTo(1.5f, 9f); path.lineTo(6f, 9f); path.lineTo(8.5f, 16.5f); path.lineTo(11.5f, 14f)
                path.lineTo(15f, 17f); path.lineTo(18f, 9f); path.lineTo(22.5f, 9f)
                c.drawPath(path, stroke)
            }
            Icon.SOUND, Icon.MUTE -> {
                path.moveTo(3f, 9.5f); path.lineTo(7f, 9.5f); path.lineTo(12f, 5f); path.lineTo(12f, 19f)
                path.lineTo(7f, 14.5f); path.lineTo(3f, 14.5f); path.close()
                c.drawPath(path, fill)
                if (icon == Icon.MUTE) { line(15.5f, 9f, 21.5f, 15f); line(21.5f, 9f, 15.5f, 15f) }
                else { oval.set(10f, 7f, 18f, 17f); c.drawArc(oval, -50f, 100f, false, stroke) }
            }
            Icon.DASH -> line(6f, 12f, 18f, 12f)
            Icon.QUESTION -> {
                path.moveTo(7.5f, 8.5f)
                path.cubicTo(7.5f, 2.5f, 16.5f, 2.5f, 16.5f, 8.5f)
                path.cubicTo(16.5f, 12f, 12f, 11.5f, 12f, 15f)
                c.drawPath(path, stroke)
                c.drawCircle(12f, 19.5f, 1.4f, fill)
            }
        }
        c.restore()
        current = null
    }

    private fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
        current?.drawLine(x1, y1, x2, y2, stroke)
    }

    private var current: Canvas? = null
}
