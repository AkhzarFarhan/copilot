package com.copilot.amaze.ui.drive

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Icons
import com.copilot.amaze.ui.Look
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Tone
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.Chip
import kotlin.math.max
import kotlin.math.min

/**
 * The shapes and text styles shared by the Drive styles and the trip report.
 * Sizes are design units (dp on a 1024×600 screen) times [u]. Paints and
 * rectangles are reused: one Brush belongs to one view on the main thread.
 */
open class Brush {
    /** Pixels per design unit. */
    var u = 1f

    val txt = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { fontFeatureSettings = "tnum" }
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    protected val tmp = RectF()
    protected val oval = RectF()
    protected val path = Path()

    // ---------------------------------------------------------------- text

    fun type(face: Typeface, size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT) {
        txt.typeface = face
        txt.textSize = size * u
        txt.color = color
        txt.textAlign = align
    }

    /** Baseline that centres capitals and digits on [cy]. */
    fun mid(cy: Float): Float = cy + capHeight() / 2

    fun capHeight(): Float = txt.textSize * capRatio(txt.typeface)

    /** Shrinks the current text style until [s] fits [maxW]. */
    fun fit(s: String, maxW: Float) = Ui.fit(txt, s, maxW, txt.textSize)

    fun ellip(s: String, w: Float): String =
        if (txt.measureText(s) <= w) s else TextUtils.ellipsize(s, txt, max(0f, w), TextUtils.TruncateAt.END).toString()

    /** Small capitals above or beside a value. Returns the width drawn. */
    fun label(c: Canvas, s: String, x: Float, base: Float, color: Int = Theme.p.ink3, maxW: Float = Float.MAX_VALUE): Float {
        type(Ui.medium, LABEL, color)
        txt.letterSpacing = 0.04f
        if (maxW != Float.MAX_VALUE) fit(s, maxW)
        c.drawText(s, x, base, txt)
        val w = txt.measureText(s)
        txt.letterSpacing = 0f
        return w
    }

    /** Label with a warning triangle in front when [tone] needs one, so a warning never depends on colour alone. */
    fun toneLabel(c: Canvas, s: String, x: Float, base: Float, tone: Tone, look: Look, maxW: Float = Float.MAX_VALUE): Float {
        var left = x
        if (tone == Tone.WARN || tone == Tone.CRIT) {
            Icons.draw(c, Icon.ALERT, left + 9 * u, base - 6 * u, 20 * u, look.ink)
            left += 23 * u
        }
        val color = if (look === Theme.p.look(Tone.NONE)) Theme.p.ink3 else look.ink2
        return left - x + label(c, s, left, base, color, if (maxW == Float.MAX_VALUE) maxW else maxW - (left - x))
    }

    /**
     * A number with its small unit on one baseline. [x] is the left edge, or the
     * right edge when [right]; the number shrinks until both fit [maxW].
     */
    fun value(c: Canvas, s: String, unit: String, x: Float, base: Float, size: Float, color: Int, unitColor: Int, maxW: Float, right: Boolean = false): Float {
        val unitSize = max(LABEL, size * 0.36f)
        var unitW = 0f
        if (unit.isNotEmpty()) {
            type(Ui.medium, unitSize, unitColor)
            unitW = txt.measureText(unit) + 5 * u
        }
        type(Ui.num, size, color)
        fit(s, maxW - unitW)
        val w = txt.measureText(s)
        val left = if (right) x - unitW - w else x
        c.drawText(s, left, base, txt)
        if (unit.isNotEmpty()) {
            type(Ui.medium, unitSize, unitColor)
            c.drawText(unit, left + w + 5 * u, base, txt)
        }
        return w + unitW
    }

    // ---------------------------------------------------------------- shapes

    fun card(c: Canvas, r: RectF, look: Look = Theme.p.look(Tone.NONE), radius: Float = RADIUS, borderDp: Float = -1f) {
        val rad = radius * u
        fill.color = look.fill
        c.drawRoundRect(r, rad, rad, fill)
        val want = if (borderDp > 0f) borderDp else if (look === Theme.p.warnCard) max(2.2f, Theme.p.border) else Theme.p.border
        val w = max(1f, want * u)
        stroke.strokeWidth = w
        stroke.color = look.border
        tmp.set(r)
        tmp.inset(w / 2, w / 2)
        c.drawRoundRect(tmp, rad - w / 2, rad - w / 2, stroke)
    }

    fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int = Theme.p.line, width: Float = 1f) {
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeWidth = max(1f, width * u)
        stroke.color = color
        c.drawLine(x1, y1, x2, y2, stroke)
    }

    /** Rounded bar from 0 to [frac] with an optional tick at [marker] (NaN = none). */
    fun bar(c: Canvas, l: Float, t: Float, w: Float, h: Float, frac: Float, color: Int, marker: Float = Float.NaN, track: Int = Theme.p.track) {
        tmp.set(l, t, l + w, t + h)
        fill.color = track
        c.drawRoundRect(tmp, h / 2, h / 2, fill)
        if (frac > 0f) {
            tmp.right = l + max(h, w * min(1f, frac))
            fill.color = color
            c.drawRoundRect(tmp, h / 2, h / 2, fill)
        }
        if (!marker.isNaN()) tick(c, l + w * marker, t, h, Theme.p.ink)
    }

    fun tick(c: Canvas, x: Float, t: Float, h: Float, color: Int) {
        fill.color = color
        c.drawRect(x - 1.25f * u, t - 4 * u, x + 1.25f * u, t + h + 4 * u, fill)
    }

    /** Round-ended arc: the track over [sweep], then the first [frac] of it in [color] (NaN = track only). */
    fun arc(c: Canvas, cx: Float, cy: Float, radius: Float, width: Float, start: Float, sweep: Float, frac: Float, color: Int) {
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius)
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = width
        stroke.color = Theme.p.track
        c.drawArc(oval, start, sweep, false, stroke)
        if (frac > 0f) {
            stroke.color = color
            c.drawArc(oval, start, sweep * min(1f, frac), false, stroke)
        }
    }

    /** An arc piece without the track, for zones and ticks. */
    fun arcPiece(c: Canvas, cx: Float, cy: Float, radius: Float, width: Float, start: Float, sweep: Float, color: Int) {
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius)
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeWidth = width
        stroke.color = color
        c.drawArc(oval, start, sweep, false, stroke)
    }

    fun chipWidth(s: String, icon: Icon?): Float {
        type(Ui.medium, 18f, 0)
        return txt.measureText(s) + (if (icon != null) 28 else 0) * u + 32 * u
    }

    /** Rounded label with an optional icon; a warning chip always gets the triangle. Returns its width. */
    fun chip(c: Canvas, s: String, kind: Chip.Kind, x: Float, cy: Float, center: Boolean, icon: Icon? = null): Float {
        val look = Chip.look(kind)
        val ic = icon ?: Chip.icon(kind)
        val w = chipWidth(s, ic)
        val h = 40 * u
        val l = if (center) x - w / 2 else x
        tmp.set(l, cy - h / 2, l + w, cy + h / 2)
        fill.color = look.fill
        c.drawRoundRect(tmp, h / 2, h / 2, fill)
        if (look.border != look.fill) {
            val bw = max(1f, 1.5f * u)
            stroke.strokeWidth = bw
            stroke.color = look.border
            tmp.inset(bw / 2, bw / 2)
            c.drawRoundRect(tmp, (h - bw) / 2, (h - bw) / 2, stroke)
        }
        var tx = l + 16 * u
        if (ic != null) {
            Icons.draw(c, ic, tx + 9 * u, cy, 20 * u, look.ink)
            tx += 28 * u
        }
        type(Ui.medium, 18f, look.ink)
        c.drawText(s, tx, mid(cy), txt)
        return w
    }

    fun button(c: Canvas, r: RectF, s: String, down: Boolean, primary: Boolean, icon: Icon? = null, size: Float = 18f, trailing: Boolean = false) {
        val p = Theme.p
        val rad = 14 * u
        fill.color = if (primary) (if (down) p.accentPressed else p.accent) else if (down) p.surfaceSunken else p.surface
        c.drawRoundRect(r, rad, rad, fill)
        if (!primary) {
            stroke.strokeWidth = 1.5f * u
            stroke.color = p.lineStrong
            c.drawRoundRect(r, rad, rad, stroke)
        }
        val fg = if (primary) p.onAccent else p.ink
        type(Ui.medium, size, fg)
        val iconSize = (size + 2f) * u
        val gap = 8 * u
        fit(s, r.width() - 20 * u - if (icon != null) iconSize + gap else 0f)
        val tw = txt.measureText(s)
        val total = tw + if (icon != null) iconSize + gap else 0f
        var x = r.centerX() - total / 2
        if (icon != null && !trailing) {
            Icons.draw(c, icon, x + iconSize / 2, r.centerY(), iconSize, fg)
            x += iconSize + gap
        }
        c.drawText(s, x, mid(r.centerY()), txt)
        if (icon != null && trailing) Icons.draw(c, icon, x + tw + gap + iconSize / 2, r.centerY(), iconSize, fg)
    }

    companion object {
        /** The smallest text on Drive (claude_plan 5.4). */
        const val LABEL = 16f
        const val RADIUS = 16f

        private val probe = Paint()
        private val bounds = Rect()
        private val ratios = java.util.IdentityHashMap<Typeface, Float>()

        /** Height of a digit as a share of the text size, measured once per font. */
        private fun capRatio(face: Typeface): Float = ratios[face] ?: run {
            probe.typeface = face
            probe.textSize = 1000f
            probe.getTextBounds("0", 0, 1, bounds)
            (if (bounds.height() > 0) bounds.height() / 1000f else 0.72f).also { ratios[face] = it }
        }
    }
}
