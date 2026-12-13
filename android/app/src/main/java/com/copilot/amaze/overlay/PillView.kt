package com.copilot.amaze.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui

/** The floating pill (ANDROID_UI_SPEC 5.3), drawn on a Canvas. */
class PillView(context: Context) : View(context) {
    private class Group(val text: String, val paint: Paint, val unit: String? = null)

    var compact = false

    private val gearP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.bold; fontFeatureSettings = "tnum" }
    private val valP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.bold; fontFeatureSettings = "tnum" }
    private val kmlP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.bold; fontFeatureSettings = "tnum" }
    private val unitP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium }
    private val gradeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium; fontFeatureSettings = "tnum" }
    private val msgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.bold }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    private var groups: List<Group> = emptyList()
    private var message: String? = null
    private var mode = 0          // 0 normal, 1 P1 red, 2 P2 amber border
    private var key = ""

    private val h get() = Ui.raw(64f)
    private val pad get() = Ui.raw(16f)
    private val gap get() = Ui.raw(12f)

    /** Returns true when what is drawn changed. */
    fun bind(s: Snapshot): Boolean {
        val pal = Theme.p
        gearP.textSize = Ui.raw(34f); gearP.color = pal.ink
        valP.textSize = Ui.raw(24f)
        kmlP.textSize = Ui.raw(24f); kmlP.color = pal.ink
        unitP.textSize = Ui.raw(15f); unitP.color = pal.ink3
        gradeP.textSize = Ui.raw(20f); gradeP.color = pal.ink2
        msgP.textSize = Ui.raw(22f); msgP.color = pal.onCrit

        val banner = s.app.banner
        val now = s.now
        mode = when {
            banner != null && banner.prio == 1 && now - banner.shownMs < 10_000 -> 1
            banner != null && banner.prio == 2 && now - banner.shownMs < 6_000 -> 2
            else -> 0
        }
        message = if (mode == 1) shortText(banner!!.id, banner.text) else null

        val g = ArrayList<Group>()
        if (!s.espConnected) {
            g += Group("ESP32 –", unitP.also { it.textSize = Ui.raw(20f) })
        } else if (!s.obdConnected) {
            g += Group(Fmt.gear(null), gearP.also { it.color = pal.stale })
            g += Group("OBD –", unitP.also { it.textSize = Ui.raw(20f) })
        } else {
            val t = s.t
            gearP.color = if (t?.gear == null || t.gear == 0) pal.stale else pal.ink
            g += Group(Fmt.gear(t?.gear), gearP)
            val ect = s.ect
            valP.color = when {
                ect == null -> pal.stale
                ect >= 103 -> pal.critText
                ect >= 100 -> pal.warnText
                ect < 60 -> pal.info
                else -> pal.ink
            }
            g += Group(Fmt.celsius(ect) + "°", valP)
            if (!compact) {
                kmlP.color = if (t?.kml == null) pal.stale else pal.ink
                g += Group(if (t?.cut == true) "CUT" else Fmt.one(t?.kml), kmlP, "km/L")
                gradeP.color = if (t?.grade == null) pal.stale else pal.ink2
                g += Group(Fmt.grade(t?.grade), gradeP)
            }
        }
        groups = g
        val newKey = buildString {
            append(mode); append(message); append(pal.night); append(compact)
            g.forEach { append('|').append(it.text).append(it.paint.color) }
        }
        val changed = newKey != key
        if (changed) {
            key = newKey
            requestLayout()
            invalidate()
        }
        return changed
    }

    /** P1 text for the pill: a short fixed phrase (about 22 characters at most). */
    private fun shortText(id: String, text: String): String = when (id) {
        "HILL_ROLLBACK" -> "ROLLING BACK"
        "HANDBRAKE_DRIVING" -> "HANDBRAKE ON"
        "COOLANT_OVERHEAT" -> "COOLANT CRITICAL"
        "FAN_NOT_RUNNING" -> "HOT \u00B7 CHECK FAN"
        "OVERHEAT_HIGHWAY" -> "OVERHEATING"
        "BRAKE_HOT_80" -> "BRAKES VERY HOT"
        else -> text.uppercase().let { if (it.length > 22) it.take(21) + "\u2026" else it }
    }

    private fun contentWidth(): Float {
        val m = message
        if (m != null) return msgP.measureText(m)
        var w = 0f
        groups.forEachIndexed { i, gr ->
            if (i > 0) w += gap * 2 + Ui.raw(1f)
            w += gr.paint.measureText(gr.text)
            if (gr.unit != null) w += Ui.raw(4f) + unitP.measureText(gr.unit)
        }
        return w
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (contentWidth() + pad * 2 + Ui.raw(4f)).toInt()
        setMeasuredDimension(w, (h + Ui.raw(4f)).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val pal = Theme.p
        val inset = Ui.raw(2f)
        rect.set(inset, inset / 2, width - inset, inset / 2 + h)
        val r = h / 2
        if (!pal.night && mode != 1) {
            fill.color = pal.shadow
            rect.offset(0f, Ui.raw(2f))
            canvas.drawRoundRect(rect, r, r, fill)
            rect.offset(0f, -Ui.raw(2f))
        }
        fill.color = if (mode == 1) pal.crit else pal.pillBg
        canvas.drawRoundRect(rect, r, r, fill)
        stroke.strokeWidth = if (mode == 2) Ui.raw(2f) else Ui.raw(1f)
        stroke.color = if (mode == 2) pal.warn else pal.lineStrong
        if (mode != 1) canvas.drawRoundRect(rect, r, r, stroke)

        val cy = rect.centerY()
        val m = message
        if (m != null) {
            canvas.drawText(m, rect.left + pad, baseline(msgP, cy), msgP)
            return
        }
        var x = rect.left + pad
        stroke.color = pal.line
        stroke.strokeWidth = Ui.raw(1f)
        groups.forEachIndexed { i, gr ->
            if (i > 0) {
                x += gap
                canvas.drawLine(x, cy - Ui.raw(16f), x, cy + Ui.raw(16f), stroke)
                x += gap + Ui.raw(1f)
            }
            canvas.drawText(gr.text, x, baseline(gr.paint, cy), gr.paint)
            x += gr.paint.measureText(gr.text)
            if (gr.unit != null) {
                x += Ui.raw(4f)
                canvas.drawText(gr.unit, x, baseline(gr.paint, cy), unitP)
                x += unitP.measureText(gr.unit)
            }
        }
    }

    private fun baseline(p: Paint, cy: Float): Float {
        val fm = p.fontMetrics
        return cy - (fm.ascent + fm.descent) / 2
    }
}
