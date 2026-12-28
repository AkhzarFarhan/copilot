package com.copilot.amaze.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Icons
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui

/** The pill's quick strip: four buttons side by side, each larger than a 64 dp square. */
@SuppressLint("ViewConstructor")
class StripView(context: Context, muted: Boolean, private val onPick: (Action) -> Unit) : View(context) {
    enum class Action { SUMMARY, BREAKER, MUTE, OPEN }
    private class Cell(val action: Action, val icon: Icon, val label: String)

    private val cells = listOf(
        Cell(Action.SUMMARY, Icon.TRIP, "Summary"),
        Cell(Action.BREAKER, Icon.BREAKER, "+ Breaker"),
        if (muted) Cell(Action.MUTE, Icon.SOUND, "Unmute") else Cell(Action.MUTE, Icon.MUTE, "Mute 5 min"),
        Cell(Action.OPEN, Icon.DRIVE, "Open app")
    )
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium; textAlign = Paint.Align.CENTER }
    private val rect = RectF()
    private var down = -1

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension((Ui.raw(CELL_W) * cells.size).toInt(), Ui.raw(HEIGHT).toInt())

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        val line = Ui.raw(1f)
        rect.set(line, line, width - line, height - line)
        val r = Ui.raw(20f)
        fill.color = p.pillBg
        c.drawRoundRect(rect, r, r, fill)
        val w = width / cells.size.toFloat()
        text.textSize = Ui.raw(17f)
        text.color = p.ink
        stroke.strokeWidth = line
        cells.forEachIndexed { i, cell ->
            val cx = w * (i + 0.5f)
            if (i == down) {
                fill.color = p.accentTint
                val m = Ui.raw(4f)
                rect.set(w * i + m, m, w * (i + 1) - m, height - m)
                c.drawRoundRect(rect, r - m, r - m, fill)
            }
            if (i > 0) {
                stroke.color = p.line
                c.drawLine(w * i, Ui.raw(16f), w * i, height - Ui.raw(16f), stroke)
            }
            Icons.draw(c, cell.icon, cx, Ui.raw(26f), Ui.raw(30f), p.accent)
            c.drawText(cell.label, cx, height - Ui.raw(14f), text)
        }
        rect.set(line, line, width - line, height - line)
        stroke.color = p.lineStrong
        c.drawRoundRect(rect, r, r, stroke)
    }

    private fun cellAt(e: MotionEvent): Int =
        if (e.y < 0 || e.y >= height || e.x < 0 || e.x >= width) -1 else (e.x / (width / cells.size.toFloat())).toInt().coerceIn(cells.indices)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down = cellAt(e); invalidate() }
            MotionEvent.ACTION_UP -> {
                val i = down
                down = -1
                invalidate()
                if (i >= 0 && i == cellAt(e)) onPick(cells[i].action)
            }
            MotionEvent.ACTION_CANCEL -> { down = -1; invalidate() }
        }
        return true
    }

    companion object {
        const val CELL_W = 118f
        const val HEIGHT = 76f
    }
}

/** Where the quick strip opens: beside the pill, on the screen, and never on Maps' turn card at the top left. */
object StripPlace {
    /** The part of the screen the turn card may take, from the top left corner. */
    const val CARD_W = 0.42f
    const val CARD_H = 0.45f

    /** Top-left corner for a [w] × [h] strip; the pill is [pillW] × [pillH] at [pillX], [pillY]. */
    fun of(pillX: Int, pillY: Int, pillW: Int, pillH: Int, w: Int, h: Int, screenW: Int, screenH: Int, gap: Int): Pair<Int, Int> {
        val right = pillX + pillW / 2 >= screenW / 2
        val x = (if (right) pillX + pillW - w else pillX).coerceIn(0, (screenW - w).coerceAtLeast(0))
        val below = pillY + pillH + gap
        val y = if (below + h <= screenH) below else pillY - gap - h
        val card = (screenH * CARD_H).toInt()
        val onCard = x < screenW * CARD_W && y < card
        return x to (if (onCard) maxOf(card, below) else y).coerceIn(0, (screenH - h).coerceAtLeast(0))
    }
}
