package com.copilot.amaze.ui.drive

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.FocusMode
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Icons
import com.copilot.amaze.ui.Levels
import com.copilot.amaze.ui.Look
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Tone
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.drive.DriveModel.Ink
import com.copilot.amaze.ui.widgets.Chip
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The building blocks of the Drive styles: gear, speed, meters, tiles, the focus panel. */
class Pieces(val signals: Signals) : Brush() {

    // ---------------------------------------------------------------- tap targets

    private val hitR = Array(32) { RectF() }
    private val hitS = arrayOfNulls<Sig>(32)
    private var hits = 0
    /** Signal currently pressed down by the driver's finger, for tactile touch feedback. */
    var pressedSig: Sig? = null

    fun clearHits() { hits = 0 }

    /** Tapping [r] shows the last minute of [sig]. */
    fun hit(r: RectF, sig: Sig) {
        if (hits >= hitR.size) return
        hitR[hits].set(r)
        hitS[hits++] = sig
    }

    fun hitAt(x: Float, y: Float): Sig? {
        for (i in 0 until hits) if (hitR[i].contains(x, y)) return hitS[i]
        return null
    }

    /** Subtle accent highlight while a finger holds a tappable meter or tile. */
    fun pressHighlight(c: Canvas, r: RectF, sig: Sig, radius: Float = RADIUS) {
        if (pressedSig != sig) return
        val rad = radius * u
        fill.color = Theme.p.accentTint
        fill.alpha = 120
        c.drawRoundRect(r, rad, rad, fill)
        fill.alpha = 255
        val bw = 2f * u
        stroke.strokeWidth = bw
        stroke.color = Theme.p.accent
        tmp.set(r)
        tmp.inset(bw / 2, bw / 2)
        c.drawRoundRect(tmp, rad - bw / 2, rad - bw / 2, stroke)
    }

    // ---------------------------------------------------------------- colours of one reading

    private fun isPlain(t: Tone) = t != Tone.WARN && t != Tone.CRIT

    private fun ink(s: Slot, look: Look): Int = when {
        !s.known -> Theme.p.stale
        isPlain(s.tone) -> Theme.p.text(s.tone)
        else -> look.ink
    }

    private fun mark(s: Slot, look: Look): Int = when {
        !s.known -> Theme.p.stale
        isPlain(s.tone) -> Theme.p.mark(s.tone)
        else -> look.bar
    }

    private fun unitInk(look: Look): Int = if (look === Theme.p.look(Tone.NONE)) Theme.p.ink3 else look.ink2

    // ---------------------------------------------------------------- meters

    /** One bar meter: name and value on one line, below them the bar with its limits and last minute. */
    fun meter(c: Canvas, r: RectF, sig: Sig, valueSize: Float = 34f) {
        val s = signals[sig]
        val look = Theme.p.look(s.tone)
        card(c, r, look, 14f)
        hit(r, sig)
        pressHighlight(c, r, sig, 14f)
        drawMeterBody(c, r, sig, s, look, valueSize)
    }

    /** A meter row inside a grouped section column: clean hairline divider when normal, full alert frame when warning. */
    fun meterRow(c: Canvas, r: RectF, sig: Sig, topDivider: Boolean, valueSize: Float = 34f) {
        val s = signals[sig]
        val look = Theme.p.look(s.tone)
        val plain = isPlain(s.tone)
        if (!plain) {
            tmp.set(r.left + 4 * u, r.top + 2 * u, r.right - 4 * u, r.bottom - 2 * u)
            card(c, tmp, look, 11f)
        } else if (topDivider) {
            line(c, r.left + 14 * u, r.top, r.right - 14 * u, r.top, Theme.p.line)
        }
        hit(r, sig)
        pressHighlight(c, r, sig, 11f)
        drawMeterBody(c, r, sig, s, look, valueSize)
    }

    private fun drawMeterBody(c: Canvas, r: RectF, sig: Sig, s: Slot, look: Look, valueSize: Float) {
        val pad = 14 * u
        val barH = min(9 * u, r.height() * 0.13f)
        val barTop = r.bottom - min(11 * u, r.height() * 0.16f) - barH
        val base = barTop - min(10 * u, r.height() * 0.14f)
        val big = min(valueSize, (base - r.top) / u * 1.05f)
        val vw = value(c, s.text, s.unit, r.right - pad, base, big, ink(s, look), unitInk(look), r.width() * 0.56f, right = true)
        toneLabel(c, sig.label, r.left + pad, base, s.tone, look, r.width() - 2 * pad - vw - 8 * u)
        track(c, s, look, r.left + pad, barTop, r.width() - 2 * pad, barH)
    }

    /** Two signals side by side without bars, for readings that have no limits (outside, cabin). */
    fun small(c: Canvas, r: RectF, sig: Sig) {
        val s = signals[sig]
        val look = Theme.p.look(s.tone)
        card(c, r, look, 14f)
        hit(r, sig)
        pressHighlight(c, r, sig, 14f)
        val pad = 14 * u
        toneLabel(c, sig.label, r.left + pad, r.top + 11 * u + 12 * u, s.tone, look, r.width() - 2 * pad)
        value(c, s.text, s.unit, r.left + pad, r.bottom - 12 * u, min(34f, r.height() / u * 0.46f), ink(s, look), unitInk(look), r.width() - 2 * pad)
    }

    /** Half-width cell inside a grouped section column (OUTSIDE / CABIN). */
    fun smallCell(c: Canvas, r: RectF, sig: Sig, topDivider: Boolean, leftDivider: Boolean) {
        val s = signals[sig]
        val look = Theme.p.look(s.tone)
        val plain = isPlain(s.tone)
        if (!plain) {
            tmp.set(r.left + 3 * u, r.top + 2 * u, r.right - 3 * u, r.bottom - 3 * u)
            card(c, tmp, look, 11f)
        } else {
            if (topDivider) line(c, r.left + (if (leftDivider) 6 else 14) * u, r.top, r.right - (if (leftDivider) 14 else 6) * u, r.top, Theme.p.line)
            if (leftDivider) line(c, r.left, r.top + 8 * u, r.left, r.bottom - 10 * u, Theme.p.line)
        }
        hit(r, sig)
        pressHighlight(c, r, sig, 11f)
        val pad = 14 * u
        toneLabel(c, sig.label, r.left + pad, r.top + 10 * u + 12 * u, s.tone, look, r.width() - 2 * pad)
        value(c, s.text, s.unit, r.left + pad, r.bottom - 11 * u, min(34f, r.height() / u * 0.46f), ink(s, look), unitInk(look), r.width() - 2 * pad)
    }

    /** The bar of [s]: limits, the last minute's range, the value, and a tick where one is set. */
    fun track(c: Canvas, s: Slot, look: Look, l: Float, t: Float, w: Float, h: Float) {
        val sig = s.sig
        val b = t + h
        val plain = isPlain(s.tone)
        tmp.set(l, t, l + w, b)
        fill.color = look.track
        c.drawRoundRect(tmp, h / 2, h / 2, fill)
        // The last minute's range, as a soft band
        val tr = s.trend
        if (plain && !tr.min.isNaN() && tr.max - tr.min > 1e-3f) {
            fill.color = Theme.p.lineStrong
            val x0 = at(sig, tr.min.toDouble(), l, w)
            tmp.set(x0, t, max(at(sig, tr.max.toDouble(), l, w), x0 + 2 * u), b)
            c.drawRoundRect(tmp, h / 2, h / 2, fill)
        }
        if (s.known) {
            fill.color = mark(s, look)
            val x = at(sig, s.value, l, w)
            if (sig.centre) {
                val z = at(sig, 0.0, l, w)
                tmp.set(min(z, x), t, max(max(z, x), min(z, x) + 3 * u), b)
            } else {
                tmp.set(l, t, max(x, l + h), b)
            }
            c.drawRoundRect(tmp, h / 2, h / 2, fill)
        }
        // Where trouble starts: a thin line along the bottom of the bar
        if (plain) for (z in sig.zones) {
            fill.color = Theme.p.mark(z.tone)
            c.drawRect(max(at(sig, z.from, l, w), l + h / 2), b - 3 * u, min(at(sig, z.to, l, w), l + w - h / 2), b, fill)
        }
        if (sig.centre) {
            fill.color = unitInk(look)
            val z = at(sig, 0.0, l, w)
            c.drawRect(z - 1 * u, t - 3 * u, z + 1 * u, b + 3 * u, fill)
        }
        if (!s.marker.isNaN()) tick(c, at(sig, s.marker, l, w), t, h, look.ink)
    }

    private fun at(sig: Sig, v: Double, l: Float, w: Float): Float =
        l + (((v - sig.lo) / (sig.hi - sig.lo)).coerceIn(0.0, 1.0) * w).toFloat()

    /** Label on top, value along the bottom. */
    fun tile(c: Canvas, r: RectF, sig: Sig, size: Float = 36f) {
        val s = signals[sig]
        tile(c, r, sig.label, s.text, s.unit, s.tone, s.known, size, sig)
        hit(r, sig)
    }

    fun tile(c: Canvas, r: RectF, name: String, text: String, unit: String, tone: Tone, known: Boolean, size: Float = 36f, sig: Sig? = null) {
        val look = Theme.p.look(tone)
        card(c, r, look, 14f)
        if (sig != null) pressHighlight(c, r, sig, 14f)
        val pad = 14 * u
        toneLabel(c, name, r.left + pad, r.top + 13 * u + 12 * u, tone, look, r.width() - 2 * pad)
        val color = if (!known) Theme.p.stale else if (isPlain(tone)) Theme.p.text(tone) else look.ink
        value(c, text, unit, r.left + pad, r.bottom - 14 * u, min(size, r.height() / u * 0.44f), color, unitInk(look), r.width() - 2 * pad)
    }

    /** Name on the left, value on the right, on one line. */
    fun rowTile(c: Canvas, r: RectF, sig: Sig) {
        val s = signals[sig]
        val look = Theme.p.look(s.tone)
        card(c, r, look, 14f)
        hit(r, sig)
        pressHighlight(c, r, sig, 14f)
        val pad = 16 * u
        val size = min(38f, r.height() / u * 0.6f)
        type(Ui.num, size, 0)
        val base = mid(r.centerY())
        val vw = value(c, s.text, s.unit, r.right - pad, base, size, ink(s, look), unitInk(look), r.width() * 0.58f, right = true)
        toneLabel(c, sig.label, r.left + pad, base, s.tone, look, r.width() - 2 * pad - vw - 10 * u)
    }

    // ---------------------------------------------------------------- gear and speed

    /** Big gear digit; the shift hint sits below it and never moves it. */
    fun gear(c: Canvas, r: RectF, m: DriveModel) {
        card(c, r)
        val digit = min(190f, r.height() / u * 0.60f) * if (m.gear == Fmt.gear(null)) 0.6f else 1f
        type(Ui.num, digit, if (m.gearKnown) Theme.p.ink else Theme.p.stale, Paint.Align.CENTER)
        fit(m.gear, r.width() - 28 * u)
        c.drawText(m.gear, r.centerX(), mid(r.top + r.height() * 0.42f), txt)
        val y = r.bottom - min(34 * u, r.height() * 0.16f)
        val h = m.shift
        if (h == null) {
            type(Ui.medium, LABEL, Theme.p.ink3, Paint.Align.CENTER)
            c.drawText("GEAR", r.centerX(), mid(y), txt)
        } else {
            shift(c, h, r.centerX(), y, 30f)
        }
    }

    /** Arrow and gear number centred at ([cx], [cy]): green up for economy, a warning down when lugging. */
    fun shift(c: Canvas, h: DriveModel.Shift, cx: Float, cy: Float, size: Float) {
        val kind = if (h.up) Chip.Kind.GOOD else Chip.Kind.WARN
        val look = Chip.look(kind)
        val num = h.gear?.let { GEARS.getOrNull(it) } ?: ""
        type(Ui.num, size, look.ink)
        val nw = if (num.isEmpty()) 0f else txt.measureText(num) + 6 * u
        val icon = size * 0.86f * u
        val w = icon + nw
        val hh = size * 0.66f * u
        tmp.set(cx - w / 2 - 14 * u, cy - hh, cx + w / 2 + 14 * u, cy + hh)
        fill.color = look.fill
        c.drawRoundRect(tmp, hh, hh, fill)
        if (look.border != look.fill) {
            stroke.color = look.border
            stroke.strokeWidth = 1.5f * u
            c.drawRoundRect(tmp, hh, hh, stroke)
        }
        Icons.draw(c, if (h.up) Icon.SHIFT_UP else Icon.SHIFT_DOWN, cx - w / 2 + icon / 2, cy, icon, look.ink)
        if (num.isNotEmpty()) {
            type(Ui.num, size, look.ink)
            c.drawText(num, cx - w / 2 + icon + 6 * u, mid(cy), txt)
        }
    }

    fun speed(c: Canvas, r: RectF) {
        val s = signals[Sig.SPEED]
        card(c, r)
        hit(r, Sig.SPEED)
        type(Ui.num, min(104f, r.height() / u * 0.52f), if (s.known) Theme.p.ink else Theme.p.stale, Paint.Align.CENTER)
        fit(s.text, r.width() - 24 * u)
        c.drawText(s.text, r.centerX(), mid(r.top + r.height() * 0.42f), txt)
        type(Ui.medium, 18f, Theme.p.ink3, Paint.Align.CENTER)
        c.drawText("km/h", r.centerX(), mid(r.bottom - min(34 * u, r.height() * 0.16f)), txt)
    }

    // ---------------------------------------------------------------- coolant

    fun coolantWord(s: Slot): String = when {
        !s.known -> ""
        s.tone == Tone.CRIT -> "Overheat"
        s.tone == Tone.WARN -> "Hot"
        s.tone == Tone.INFO -> "Cold"
        else -> "Normal"
    }

    fun coolant(c: Canvas, r: RectF) = stateCard(c, r, Sig.COOLANT, coolantWord(signals[Sig.COOLANT]))

    fun battery(c: Canvas, r: RectF) {
        val s = signals[Sig.BATTERY]
        val rpm = signals[Sig.RPM]
        stateCard(c, r, Sig.BATTERY, when {
            !s.known -> ""
            !rpm.known || rpm.value <= 400 -> "Engine off"
            s.tone == Tone.CRIT -> "Very low"
            s.tone == Tone.WARN -> "Low"
            else -> "Normal"
        })
    }

    /** A reading with its state in words and the bar with its danger zone. */
    private fun stateCard(c: Canvas, r: RectF, sig: Sig, word: String) {
        val s = signals[sig]
        val look = Theme.p.look(s.tone)
        card(c, r, look, 14f)
        hit(r, sig)
        val pad = 14 * u
        val lb = r.top + 12 * u + 12 * u
        toneLabel(c, sig.label, r.left + pad, lb, s.tone, look)
        type(Ui.medium, 17f, if (!isPlain(s.tone)) look.ink else if (s.tone == Tone.INFO) Theme.p.info else Theme.p.good, Paint.Align.RIGHT)
        c.drawText(word, r.right - pad, lb, txt)
        val h = 10 * u
        val bt = r.bottom - 14 * u - h
        value(c, s.text, s.unit, r.left + pad, bt - 12 * u, min(48f, (bt - lb) / u * 0.82f), ink(s, look), unitInk(look), r.width() - 2 * pad)
        track(c, s, look, r.left + pad, bt, r.width() - 2 * pad, h)
    }

    // ---------------------------------------------------------------- focus panel

    /** The panel that shows what matters most right now. [hero] caps the big number; speed goes to the footer when asked. */
    fun focus(c: Canvas, r: RectF, f: DriveModel.Focus, footer: Boolean, hero: Float = 72f) {
        val p = Theme.p
        val hot = f.mode == FocusMode.COOLANT
        card(c, r)
        val pad = 20 * u
        val left = r.left + pad
        val maxW = r.width() - 2 * pad
        val lb = r.top + pad + 11 * u
        if (hot) Icons.draw(c, Icon.ALERT, left + 9 * u, lb - 6 * u, 20 * u, p.critText)
        label(c, f.label, if (hot) left + 23 * u else left, lb, if (hot) p.critText else p.ink3)
        if (hot) {
            hit(r, Sig.COOLANT)
            gauge(c, f, r)
            f.chip?.let { fittedChip(c, it, r.centerX(), r.bottom - pad - 18 * u, maxW, center = true) }
            return
        }
        val size = min(f.heroSize, hero)
        val slopeW = if (f.slope != 0) 44 * u else 0f
        type(Ui.num, size, 0)
        val heroBase = lb + 18 * u + capHeight()
        val color = if (!f.heroKnown) p.stale else p.text(f.heroTone)
        val w = value(c, f.hero, f.unit, left, heroBase, size, color, p.ink2, maxW - slopeW)
        if (f.slope != 0) slope(c, left + w + 14 * u, heroBase - 16 * u, 30 * u, f.slope)

        var y = heroBase + 10 * u
        for (ln in f.lines) {
            y += ln.size * u * 1.35f
            text(c, ln, left, y, maxW)
        }
        f.bar?.let { b ->
            y += 22 * u
            if (b.label != null) {
                label(c, b.label, left, y + 4 * u)
                y += 14 * u
            } else if (b.markerLabel != null) {
                type(Ui.regular, LABEL, p.ink3, Paint.Align.CENTER)
                val lw = txt.measureText(b.markerLabel)
                c.drawText(b.markerLabel, (left + maxW * b.marker).coerceIn(left + lw / 2, left + maxW - lw / 2), y + 6 * u, txt)
                y += 16 * u
            }
            val barW = if (b.value != null) maxW - 60 * u else maxW
            bar(c, left, y, barW, 14 * u, b.fraction, p.mark(b.tone), b.marker)
            if (b.value != null) {
                type(Ui.num, 24f, p.ink, Paint.Align.RIGHT)
                c.drawText(b.value, left + maxW, mid(y + 7 * u), txt)
            }
            y += 14 * u
            if (b.scale) {
                type(Ui.regular, LABEL, p.ink3)
                c.drawText("0", left, y + 19 * u, txt)
                txt.textAlign = Paint.Align.RIGHT
                c.drawText("30", left + barW, y + 19 * u, txt)
                y += 19 * u
            }
        }
        f.chip?.let {
            y += 18 * u
            fittedChip(c, it, left, y + 20 * u, maxW, center = false)
            y += 40 * u
        }
        f.note?.let {
            y += it.size * u * 1.7f
            if (y < r.bottom - 12 * u) text(c, it, left, y, maxW)
        }
        var floor = r.bottom - pad
        if (footer) {
            val base = r.bottom - pad
            if (base > y + 34 * u) {
                floor = base - 44 * u
                val sp = signals[Sig.SPEED]
                val sw = value(c, sp.text, "km/h", left, base, 36f, if (sp.known) p.ink else p.stale, p.ink3, maxW * 0.5f)
                val rpm = signals[Sig.RPM]
                if (rpm.known) value(c, rpm.text, "rpm", left + sw + 22 * u, base, 24f, p.ink2, p.ink3, maxW - sw - 22 * u)
            }
        }
        // A tall panel has room left: the last minute of the reading this panel is about
        val sig = topic(f.mode) ?: return
        hit(r, sig)
        val top = max(y + 30 * u, floor - 150 * u)
        if (floor - top < 76 * u) return
        label(c, "LAST MINUTE" + if (f.mode == FocusMode.EFFICIENCY) "" else " · " + sig.label, left, top + 12 * u, p.ink3, maxW)
        trend(c, signals[sig], left, top + 26 * u, left + maxW, floor, p.accent, p.line, 3.5f)
    }

    /** The reading a focus panel is about. */
    private fun topic(m: FocusMode): Sig? = when (m) {
        FocusMode.EFFICIENCY -> Sig.ECONOMY
        FocusMode.CLIMB -> Sig.GRADE
        FocusMode.DESCENT -> Sig.BRAKE
        FocusMode.IDLE -> Sig.FLOW
        FocusMode.ROAD_AHEAD -> Sig.SPEED
        FocusMode.COOLANT -> Sig.COOLANT
    }

    private fun fittedChip(c: Canvas, h: DriveModel.Hint, x: Float, cy: Float, maxW: Float, center: Boolean) {
        val icon = h.icon ?: Chip.icon(h.kind)
        val over = chipWidth(h.text, icon) - maxW
        val s = if (over > 0) ellip(h.text, txt.measureText(h.text) - over) else h.text
        chip(c, s, h.kind, x, cy, center, h.icon)
    }

    private fun text(c: Canvas, ln: DriveModel.Line, x: Float, base: Float, maxW: Float) {
        val p = Theme.p
        type(if (ln.bold) Ui.bold else Ui.regular, ln.size, when (ln.ink) {
            Ink.MAIN -> p.ink
            Ink.SOFT -> p.ink2
            Ink.QUIET -> p.ink3
            Ink.GOOD -> p.good
        })
        if (txt.measureText(ln.text) > maxW) fit(ln.text, maxW)
        c.drawText(ln.text, x, base, txt)
    }

    /** Small filled slope: +1 uphill, -1 downhill. */
    private fun slope(c: Canvas, x: Float, cy: Float, size: Float, dir: Int) {
        path.reset()
        if (dir > 0) {
            path.moveTo(x, cy + size / 2); path.lineTo(x + size, cy + size / 2); path.lineTo(x + size, cy - size / 2)
        } else {
            path.moveTo(x, cy - size / 2); path.lineTo(x, cy + size / 2); path.lineTo(x + size, cy + size / 2)
        }
        path.close()
        fill.color = Theme.p.ink3
        c.drawPath(path, fill)
    }

    /** 240° coolant gauge with its zones just outside the arc. */
    private fun gauge(c: Canvas, f: DriveModel.Focus, r: RectF) {
        val p = Theme.p
        val sw = 18 * u
        val top = r.top + 58 * u
        val radius = min(r.width() * 0.36f, (r.bottom - 74 * u - top) * 0.58f)
        val cx = r.centerX()
        val cy = top + radius + 12 * u
        val mark = p.mark(if (f.heroTone == Tone.NONE) Tone.GOOD else f.heroTone)
        arc(c, cx, cy, radius, sw, 150f, 240f, f.gauge?.let { gaugeFrac(it) } ?: Float.NaN, mark)
        val ro = radius + sw / 2 + 6 * u
        arcPiece(c, cx, cy, ro, 4 * u, 150f, 240f * gaugeFrac(Levels.COOLANT_COLD), p.info)
        val w = gaugeFrac(Levels.COOLANT_WARN)
        val k = gaugeFrac(Levels.COOLANT_CRIT)
        arcPiece(c, cx, cy, ro, 4 * u, 150f + 240f * w, 240f * (k - w), p.warn)
        arcPiece(c, cx, cy, ro, 4 * u, 150f + 240f * k, 240f * (1 - k), p.crit)
        f.fanPeak?.let { arcPiece(c, cx, cy, ro, 8 * u, 150f + 240f * gaugeFrac(it) - 0.8f, 1.6f, p.ink3) }
        type(Ui.num, min(72f, radius / u * 0.8f), if (!f.heroKnown) p.stale else p.text(f.heroTone), Paint.Align.CENTER)
        c.drawText(f.hero, cx, mid(cy), txt)
        type(Ui.medium, 22f, p.ink2, Paint.Align.CENTER)
        c.drawText("°C", cx, cy + radius * 0.62f, txt)
    }

    private fun gaugeFrac(v: Double): Float = ((v.coerceIn(40.0, 120.0) - 40) / 80).toFloat()

    /** Coolant as a small gauge, for the Cockpit style. */
    fun coolantDial(c: Canvas, r: RectF) {
        val p = Theme.p
        val s = signals[Sig.COOLANT]
        val look = p.look(s.tone)
        card(c, r, look)
        hit(r, Sig.COOLANT)
        val pad = 16 * u
        val lb = r.top + 14 * u + 12 * u
        toneLabel(c, "COOLANT", r.left + pad, lb, s.tone, look, r.width() - 2 * pad)
        val top = lb + 14 * u
        val radius = min(r.width() * 0.33f, (r.bottom - 14 * u - top) * 0.56f)
        if (radius < 16 * u) return
        val cx = r.centerX()
        val cy = top + radius + 8 * u
        val sw = 11 * u
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius)
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = sw
        stroke.color = look.track
        c.drawArc(oval, 150f, 240f, false, stroke)
        if (s.known) {
            stroke.color = if (isPlain(s.tone)) p.mark(if (s.tone == Tone.NONE) Tone.GOOD else s.tone) else look.bar
            c.drawArc(oval, 150f, 240f * gaugeFrac(s.value), false, stroke)
        }
        type(Ui.num, min(44f, radius / u * 0.68f), if (!s.known) p.stale else if (isPlain(s.tone)) p.ink else look.ink, Paint.Align.CENTER)
        c.drawText(s.text, cx, mid(cy), txt)
        type(Ui.medium, 17f, if (isPlain(s.tone)) p.ink3 else look.ink2, Paint.Align.CENTER)
        c.drawText(if (s.known) coolantWord(s) else "°C", cx, cy + radius * 0.86f, txt)
    }

    // ---------------------------------------------------------------- rev dial

    /** Rev dial with the speed in the middle. [rpm] is the smoothed value for the arc (NaN = unknown). */
    fun revDial(c: Canvas, r: RectF, s: Snapshot, rpm: Float) {
        val p = Theme.p
        card(c, r)
        hit(r, Sig.RPM)
        label(c, "RPM ×1000", r.left + 18 * u, r.top + 14 * u + 12 * u)
        val red = Sig.redline(s)
        val n = max(7, kotlin.math.ceil((red + 1000) / 1000).toInt())
        val maxR = n * 1000.0
        val sw = 22 * u
        val radius = min(r.width() * 0.43f, r.height() * 0.42f)
        val cx = r.centerX()
        val cy = r.centerY() + radius * 0.09f
        val slot = signals[Sig.RPM]
        val hot = slot.known && slot.value >= red
        arc(c, cx, cy, radius, sw, 135f, 270f, if (rpm.isNaN()) Float.NaN else (rpm / maxR).toFloat(), if (hot) p.crit else p.accent)
        val redAng = (red / maxR * 270).toFloat()
        arcPiece(c, cx, cy, radius + sw / 2 + 7 * u, 5 * u, 135f + redAng, 270f - redAng, p.crit)
        val r1 = radius - sw / 2 - 6 * u
        val r2 = r1 - 10 * u
        val r3 = r2 - 15 * u
        for (k in 0..n) {
            val a = Math.toRadians(135.0 + k / n.toDouble() * 270)
            val ca = cos(a).toFloat()
            val sa = sin(a).toFloat()
            val past = k * 1000.0 >= red
            line(c, cx + ca * r1, cy + sa * r1, cx + ca * r2, cy + sa * r2, if (past) p.crit else p.ink3, 2f)
            type(Ui.medium, 17f, if (past) p.critText else p.ink3, Paint.Align.CENTER)
            c.drawText(DIGITS[k.coerceAtMost(9)], cx + ca * r3, mid(cy + sa * r3), txt)
        }
        val sp = signals[Sig.SPEED]
        type(Ui.num, min(112f, radius / u * 0.62f), if (sp.known) p.ink else p.stale, Paint.Align.CENTER)
        val sb = mid(cy - 10 * u)
        c.drawText(sp.text, cx, sb, txt)
        type(Ui.medium, 20f, p.ink3, Paint.Align.CENTER)
        c.drawText("km/h", cx, sb + 30 * u, txt)
        // The exact rpm in the gap at the bottom
        type(Ui.num, 28f, if (!slot.known) p.stale else if (hot) p.critText else p.ink2, Paint.Align.CENTER)
        c.drawText(slot.text, cx, cy + radius * 0.84f, txt)
        type(Ui.medium, LABEL, p.ink3, Paint.Align.CENTER)
        c.drawText("rpm", cx, cy + radius * 0.84f + 20 * u, txt)
    }

    // ---------------------------------------------------------------- trend lines

    /** Tile with the value and its last minute as a line. */
    fun trendTile(c: Canvas, r: RectF, sig: Sig) {
        val s = signals[sig]
        val look = Theme.p.look(s.tone)
        card(c, r, look, 14f)
        hit(r, sig)
        pressHighlight(c, r, sig, 14f)
        val pad = 12 * u
        val lb = r.top + 11 * u + 12 * u
        toneLabel(c, sig.label, r.left + pad, lb, s.tone, look, r.width() - 2 * pad)
        val size = min(34f, r.height() / u * 0.26f)
        type(Ui.num, size, 0)
        val vb = lb + 10 * u + capHeight()
        value(c, s.text, s.unit, r.left + pad, vb, size, ink(s, look), unitInk(look), r.width() - 2 * pad)
        val top = vb + 10 * u
        val bottom = r.bottom - 11 * u
        if (bottom - top > 8 * u) trend(c, s, r.left + pad, top, r.right - pad, bottom, mark(s, look), look.track, 2.5f)
    }

    /** The last minute of [s] as a line; the scale grows if a value leaves the usual range. */
    fun trend(c: Canvas, s: Slot, l: Float, t: Float, r: Float, b: Float, color: Int, base: Int, width: Float) {
        line(c, l, b, r, b, base)
        val tr = s.trend
        if (tr.count < 2 || tr.min.isNaN()) return
        val lo = min(s.sig.lo.toFloat(), tr.min)
        val hi = max(s.sig.hi.toFloat(), tr.max)
        trendPath(tr, l, t, r, b, lo, hi)
        stroke.strokeWidth = width * u
        stroke.color = color
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeJoin = Paint.Join.ROUND
        c.drawPath(path, stroke)
        stroke.strokeJoin = Paint.Join.MITER
    }

    private val areaPath = android.graphics.Path()

    /** Full-detail 60 s chart: translucent area fill under each contiguous segment, 4 dp line, and a live dot at "now". */
    fun drawZoomTrend(c: Canvas, tr: Trend, l: Float, t: Float, r: Float, b: Float, lo: Float, hi: Float, color: Int) {
        val span = max(hi - lo, 0.001f)
        path.reset()
        areaPath.reset()
        var pen = false
        var segStartX = 0f
        var lastX = Float.NaN
        var lastY = Float.NaN
        for (i in 0 until tr.count) {
            val v = tr[i]
            if (v.isNaN()) {
                if (pen) {
                    areaPath.lineTo(lastX, b)
                    areaPath.lineTo(segStartX, b)
                    areaPath.close()
                }
                pen = false
                continue
            }
            val x = r - (tr.count - 1 - i).toFloat() / (tr.cap - 1) * (r - l)
            val y = (b - (v - lo) / span * (b - t)).coerceIn(t, b)
            if (pen) {
                path.lineTo(x, y)
                areaPath.lineTo(x, y)
            } else {
                path.moveTo(x, y)
                areaPath.moveTo(x, y)
                segStartX = x
            }
            lastX = x
            lastY = y
            pen = true
        }
        if (pen && !lastX.isNaN()) {
            areaPath.lineTo(lastX, b)
            areaPath.lineTo(segStartX, b)
            areaPath.close()
        }
        fill.color = color
        fill.alpha = 28
        c.drawPath(areaPath, fill)
        fill.alpha = 255
        drawTrendPath(c, color, 4f)
        if (!lastX.isNaN()) {
            fill.color = Theme.p.surface
            c.drawCircle(lastX, lastY, 8 * u, fill)
            fill.color = color
            c.drawCircle(lastX, lastY, 5.5f * u, fill)
        }
    }

    fun trendPath(tr: Trend, l: Float, t: Float, r: Float, b: Float, lo: Float, hi: Float) {
        val span = max(hi - lo, 0.001f)
        path.reset()
        var pen = false
        for (i in 0 until tr.count) {
            val v = tr[i]
            if (v.isNaN()) { pen = false; continue }
            val x = r - (tr.count - 1 - i).toFloat() / (tr.cap - 1) * (r - l)
            val y = b - (v - lo) / span * (b - t)
            if (pen) path.lineTo(x, y) else path.moveTo(x, y)
            pen = true
        }
    }

    fun drawTrendPath(c: Canvas, color: Int, width: Float) {
        stroke.strokeWidth = width * u
        stroke.color = color
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeJoin = Paint.Join.ROUND
        c.drawPath(path, stroke)
        stroke.strokeJoin = Paint.Join.MITER
    }

    companion object {
        /** Ready-made texts, so drawing a dial creates no strings. */
        val DIGITS = Array(10) { it.toString() }
        private val GEARS = Array(7) { it.toString() }
    }
}
