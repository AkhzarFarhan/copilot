package com.copilot.amaze.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Icons
import com.copilot.amaze.ui.Levels
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Tone
import com.copilot.amaze.ui.Ui
import kotlin.math.roundToInt

/** The floating pill (ANDROID_UI_SPEC 5.3), drawn on a Canvas. */
class PillView(context: Context) : View(context) {
    /** [icon] stands before the text; [sign] after it, with [next] (the gear to shift to). */
    private class Group(
        val text: String, val paint: Paint, val unit: String? = null, val icon: Icon? = null,
        val sign: Icon? = null, val next: String = "", val signColor: Int = 0
    )

    var compact = false

    private val gearP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.num; fontFeatureSettings = "tnum" }
    private val valP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.num; fontFeatureSettings = "tnum" }
    private val kmlP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.num; fontFeatureSettings = "tnum" }
    private val unitP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium }
    private val gradeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium; fontFeatureSettings = "tnum" }
    private val roadP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.num; fontFeatureSettings = "tnum" }
    private val nextP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.num; fontFeatureSettings = "tnum" }
    private val msgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.bold }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    private var groups: List<Group> = emptyList()
    private var message: String? = null
    private var mode = 0          // 0 normal, 1 P1 red, 2 P2 amber border
    private var lead = 0f
    private var note: String? = null
    private var noteUntil = 0L
    private var key = ""

    private val h get() = Ui.raw(64f)
    private val pad get() = Ui.raw(16f)
    private val gap get() = Ui.raw(12f)

    /** Shows [text] instead of the values for a moment, e.g. "Breaker saved". A P1 alert goes first. */
    fun say(text: String, now: Long) {
        note = text
        noteUntil = now + 2_500
    }

    /** Returns true when what is drawn changed. */
    fun bind(s: Snapshot): Boolean {
        val pal = Theme.p
        gearP.textSize = Ui.raw(34f); gearP.color = pal.ink
        valP.textSize = Ui.raw(24f)
        kmlP.textSize = Ui.raw(24f); kmlP.color = pal.ink
        unitP.textSize = Ui.raw(16f); unitP.color = pal.ink3
        gradeP.textSize = Ui.raw(20f); gradeP.color = pal.ink2
        roadP.textSize = Ui.raw(28f); roadP.color = pal.ink
        nextP.textSize = Ui.raw(22f)

        val banner = s.app.banner
        val now = s.now
        mode = when {
            banner != null && banner.prio == 1 && now - banner.shownMs < 10_000 -> 1
            banner != null && banner.prio == 2 && now - banner.shownMs < 6_000 -> 2
            else -> 0
        }
        if (now >= noteUntil) note = null
        message = if (mode == 1) shortText(banner!!.id, banner.text) else note
        msgP.textSize = Ui.raw(22f); msgP.color = if (mode == 1) pal.onCrit else pal.ink
        val road = s.app.roadAhead
        // Room for the triangle in front while an alert shows; the road sign is its own
        lead = if (mode == 0 || (mode == 2 && road != null)) 0f else Ui.raw(34f)

        val g = ArrayList<Group>()
        if (road != null) g += Group(metres(road.distanceM), roadP, "m", icon = if (road.type == "POTHOLE") Icon.POTHOLE else Icon.BREAKER)
        if (!s.espConnected) {
            g += Group("No ESP32", unitP.also { it.textSize = Ui.raw(20f) })
        } else if (!s.obdConnected) {
            g += Group(Fmt.gear(null), gearP.also { it.color = pal.stale })
            g += Group("No OBD", unitP.also { it.textSize = Ui.raw(20f) })
        } else {
            val t = s.t
            gearP.color = if (t?.gear == null || t.gear == 0) pal.stale else pal.ink
            val up = t?.shift == "UP" && t.recGear != null
            g += if (up || t?.shift == "DOWN") {
                Group(Fmt.gear(t?.gear), gearP, sign = if (up) Icon.SHIFT_UP else Icon.SHIFT_DOWN, next = t?.recGear?.toString() ?: "",
                    signColor = if (up) pal.good else pal.warnText)
            } else Group(Fmt.gear(t?.gear), gearP)
            val ect = s.ect
            val hot = Levels.coolant(ect)
            valP.color = if (ect == null) pal.stale else pal.text(hot)
            g += Group(Fmt.celsius(ect) + "°", valP, icon = if (hot == Tone.WARN || hot == Tone.CRIT) Icon.ALERT else null)
            // The road ahead takes their place, so the pill doesn't grow over the map
            if (!compact && road == null) {
                kmlP.color = if (t?.kml == null) pal.stale else pal.ink
                g += if (t?.cut == true) Group("CUT", kmlP) else Group(Fmt.one(t?.kml), kmlP, "km/L")
                gradeP.color = if (t?.grade == null) pal.stale else pal.ink2
                g += Group(Fmt.grade(t?.grade), gradeP)
            }
        }
        if (s.app.muteLeftMs > 0) g += Group("${(s.app.muteLeftMs + 59_999) / 60_000}", gradeP.also { it.color = pal.ink2 }, "min", icon = Icon.MUTE)
        groups = g
        val newKey = buildString {
            append(mode); append(message); append(pal.name); append(compact)
            g.forEach { append('|').append(it.text).append(it.paint.color).append(it.icon).append(it.sign).append(it.next) }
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

    /** Tens of metres: the car moves on between two GPS positions. */
    private fun metres(m: Double) = ((m / 10).roundToInt() * 10).coerceAtLeast(0).toString()

    private fun signWidth(gr: Group) = if (gr.sign == null) 0f else Ui.raw(34f) + nextP.measureText(gr.next)

    private fun contentWidth(): Float {
        val m = message
        if (m != null) return lead + msgP.measureText(m)
        var w = lead
        groups.forEachIndexed { i, gr ->
            if (i > 0) w += gap * 2 + Ui.raw(1f)
            w += gr.paint.measureText(gr.text) + signWidth(gr) + if (gr.icon != null) Ui.raw(ICON) else 0f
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
        stroke.strokeWidth = if (mode == 2) Ui.raw(3f) else Ui.raw(1f)
        stroke.color = if (mode == 2) pal.warn else pal.lineStrong
        if (mode != 1) canvas.drawRoundRect(rect, r, r, stroke)

        val cy = rect.centerY()
        // An alert is never told by the colour alone
        if (lead > 0) Icons.draw(canvas, Icon.ALERT, rect.left + pad + Ui.raw(12f), cy, Ui.raw(26f), if (mode == 1) pal.onCrit else pal.warnText)
        val m = message
        if (m != null) {
            canvas.drawText(m, rect.left + pad + lead, baseline(msgP, cy), msgP)
            return
        }
        var x = rect.left + pad + lead
        stroke.color = pal.line
        stroke.strokeWidth = Ui.raw(1f)
        groups.forEachIndexed { i, gr ->
            if (i > 0) {
                x += gap
                canvas.drawLine(x, cy - Ui.raw(16f), x, cy + Ui.raw(16f), stroke)
                x += gap + Ui.raw(1f)
            }
            if (gr.icon != null) {
                Icons.draw(canvas, gr.icon, x + Ui.raw(12f), cy, Ui.raw(26f), gr.paint.color)
                x += Ui.raw(ICON)
            }
            canvas.drawText(gr.text, x, baseline(gr.paint, cy), gr.paint)
            x += gr.paint.measureText(gr.text)
            if (gr.unit != null) {
                x += Ui.raw(4f)
                canvas.drawText(gr.unit, x, baseline(gr.paint, cy), unitP)
                x += unitP.measureText(gr.unit)
            }
            if (gr.sign != null) {
                Icons.draw(canvas, gr.sign, x + Ui.raw(19f), cy, Ui.raw(26f), gr.signColor)
                nextP.color = gr.signColor
                canvas.drawText(gr.next, x + Ui.raw(34f), baseline(nextP, cy), nextP)
                x += signWidth(gr)
            }
        }
    }

    private fun baseline(p: Paint, cy: Float): Float {
        val fm = p.fontMetrics
        return cy - (fm.ascent + fm.descent) / 2
    }

    private companion object { const val ICON = 31f }
}
