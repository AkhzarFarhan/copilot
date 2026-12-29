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
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Tone
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.Chip
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** One look of the Drive screen. It fills [draw]'s area; the bar at the bottom belongs to the view. */
abstract class Dash(protected val d: Pieces) {
    protected val r = RectF()
    protected val r2 = RectF()
    protected val u: Float get() = d.u

    abstract fun draw(c: Canvas, a: RectF, m: DriveModel, s: Snapshot)

    /** Called with every snapshot, also while another style is showing. */
    open fun feed(s: Snapshot) {}
}

/** Gear and speed in a unified center pod, rev bar and battery beside them, 3 grouped section columns below: engine | economy & motion | thermal. */
class TelemetryDash(d: Pieces) : Dash(d) {
    private val headers = arrayOf("ENGINE", "ECONOMY & MOTION", "THERMAL")
    private val columns = arrayOf(
        arrayOf(Sig.THROTTLE, Sig.LOAD, Sig.MAP, Sig.INTAKE, Sig.TRIM),
        arrayOf(Sig.ECONOMY, Sig.FLOW, Sig.AVERAGE, Sig.ACCEL, Sig.GRADE),
        arrayOf(Sig.COOLANT, Sig.BRAKE, Sig.CLUTCH, Sig.VENT)
    )

    override fun draw(c: Canvas, a: RectF, m: DriveModel, s: Snapshot) {
        val p = Theme.p
        val g = 10 * u
        val head = 106 * u
        val cw = (a.width() - 2 * g) / 3

        r.set(a.left, a.top, a.left + cw, a.top + head)
        revBar(c, r, s)
        val mid = a.left + cw + g
        r.set(mid, a.top, mid + cw, a.top + head)
        drivingPod(c, r, m)
        r.set(a.right - cw, a.top, a.right, a.top + head)
        d.battery(c, r)

        val secTop = a.top + head + g
        val secHeadH = 28 * u
        val rh = (a.bottom - secTop - secHeadH) / 5
        for (col in 0 until 3) {
            val left = a.left + col * (cw + g)
            r.set(left, secTop, left + cw, a.bottom)
            d.card(c, r, radius = 16f)
            // Subtle section header band
            d.label(c, headers[col], left + 14 * u, secTop + 20 * u, p.ink2, cw - 28 * u)
            d.line(c, left + 10 * u, secTop + secHeadH, left + cw - 10 * u, secTop + secHeadH, p.lineStrong)
            for (row in 0 until 5) {
                val top = secTop + secHeadH + row * rh
                if (row < columns[col].size) {
                    r.set(left, top, left + cw, top + rh)
                    d.meterRow(c, r, columns[col][row], topDivider = row > 0)
                } else {
                    val half = cw / 2
                    r.set(left, top, left + half, top + rh)
                    d.smallCell(c, r, Sig.OUTSIDE, topDivider = true, leftDivider = false)
                    r.set(left + half, top, left + cw, top + rh)
                    d.smallCell(c, r, Sig.CABIN, topDivider = true, leftDivider = true)
                }
            }
        }
    }

    /** Center hero pod: prominent Gear + Shift cue on the left, bold Speed + km/h on the right, inside one highlighted card. */
    private fun drivingPod(c: Canvas, r: RectF, m: DriveModel) {
        val p = Theme.p
        d.card(c, r, radius = 16f, borderDp = max(1.8f, p.border))
        val split = r.left + r.width() * 0.48f
        d.line(c, split, r.top + 16 * u, split, r.bottom - 16 * u, p.lineStrong)

        // Gear half
        val gearCx = (r.left + split) / 2f
        val h = m.shift
        if (h != null) {
            d.type(Ui.num, if (m.gear == Fmt.gear(null)) 48f else 74f, if (m.gearKnown) p.ink else p.stale, Paint.Align.CENTER)
            c.drawText(m.gear, r.left + (split - r.left) * 0.30f, d.mid(r.centerY()), d.txt)
            d.shift(c, h, r.left + (split - r.left) * 0.73f, r.centerY(), 25f)
        } else {
            d.type(Ui.num, if (m.gear == Fmt.gear(null)) 52f else 82f, if (m.gearKnown) p.ink else p.stale, Paint.Align.CENTER)
            c.drawText(m.gear, gearCx, d.mid(r.top + 45 * u), d.txt)
            d.type(Ui.medium, Brush.LABEL, p.ink3, Paint.Align.CENTER)
            c.drawText("GEAR", gearCx, r.bottom - 11 * u, d.txt)
        }

        // Speed half (tappable for 60 s speed history)
        r2.set(split, r.top, r.right, r.bottom)
        d.hit(r2, Sig.SPEED)
        d.pressHighlight(c, r2, Sig.SPEED, 14f)
        val sp = d.signals[Sig.SPEED]
        val spCx = (split + r.right) / 2f
        d.type(Ui.num, 74f, if (sp.known) p.ink else p.stale, Paint.Align.CENTER)
        d.fit(sp.text, r2.width() - 16 * u)
        c.drawText(sp.text, spCx, d.mid(r.top + 45 * u), d.txt)
        d.type(Ui.medium, 17f, p.ink3, Paint.Align.CENTER)
        c.drawText("km/h", spCx, r.bottom - 11 * u, d.txt)
    }

    /** 24 segments up to the next 1,000 above redline: amber from 80 % of redline, red past it. */
    private fun revBar(c: Canvas, r: RectF, s: Snapshot) {
        val p = Theme.p
        val slot = d.signals[Sig.RPM]
        d.card(c, r, radius = 16f)
        d.hit(r, Sig.RPM)
        d.pressHighlight(c, r, Sig.RPM, 16f)
        val pad = 14 * u
        val red = Sig.redline(s)
        val maxR = (ceil((red + 500) / 1000) * 1000).coerceAtLeast(7000.0)
        val base = r.top + 40 * u
        d.label(c, "RPM", r.left + pad, base)
        val over = slot.known && slot.value >= red
        d.value(c, slot.text, "", r.right - pad, base, 38f, if (!slot.known) p.stale else if (over) p.critText else p.ink, p.ink3, r.width() * 0.6f, right = true)
        val n = 24
        val gap = 3 * u
        val w = (r.width() - 2 * pad - (n - 1) * gap) / n
        val top = base + 9 * u
        val bottom = r.bottom - 29 * u
        val lit = if (!slot.known) 0 else ceil(slot.value / maxR * n).toInt().coerceIn(0, n)
        for (k in 0 until n) {
            val v = (k + 1) * maxR / n
            val zone = if (v > red) p.crit else if (v > red * 0.8) p.warn else p.accent
            val x = r.left + pad + k * (w + gap)
            d.fill.color = if (k < lit) zone else p.track
            c.drawRoundRect(x, top, x + w, bottom, 2 * u, 2 * u, d.fill)
            // The red zone stays visible when it isn't lit
            if (k >= lit && v > red) {
                d.fill.color = p.crit
                c.drawRect(x, bottom - 3 * u, x + w, bottom, d.fill)
            }
        }
        d.type(Ui.medium, Brush.LABEL, p.ink3, Paint.Align.CENTER)
        val steps = (maxR / 1000).toInt()
        for (k in 0..steps) {
            d.txt.color = if (k * 1000 > red) p.critText else p.ink3
            val x = (r.left + pad + (r.width() - 2 * pad) * k / steps).coerceIn(r.left + pad + 5 * u, r.right - pad - 5 * u)
            c.drawText(Pieces.DIGITS[k.coerceAtMost(9)], x, r.bottom - 10 * u, d.txt)
        }
    }
}

/** Gear and coolant | rev dial with the speed | focus panel, grade and battery. */
class CockpitDash(d: Pieces) : Dash(d) {
    /** What the arc shows now; it follows the real rpm smoothly. NaN = unknown. */
    var shownRpm = Float.NaN

    override fun draw(c: Canvas, a: RectF, m: DriveModel, s: Snapshot) {
        val g = 12 * u
        val leftW = (a.width() - 2 * g) * 0.22f
        val rightW = (a.width() - 2 * g) * 0.32f
        val gearH = a.height() * 0.55f
        r.set(a.left, a.top, a.left + leftW, a.top + gearH)
        d.gear(c, r, m)
        r.set(a.left, a.top + gearH + g, a.left + leftW, a.bottom)
        d.coolantDial(c, r)
        r.set(a.left + leftW + g, a.top, a.right - rightW - g, a.bottom)
        d.revDial(c, r, s, shownRpm)
        val tile = 108 * u
        r.set(a.right - rightW, a.top, a.right, a.bottom - tile - g)
        m.focus?.let { d.focus(c, r, it, footer = false, hero = 60f) }
        val tw = (rightW - g) / 2
        r.set(a.right - rightW, a.bottom - tile, a.right - rightW + tw, a.bottom)
        d.tile(c, r, Sig.GRADE)
        r.set(a.right - tw, a.bottom - tile, a.right, a.bottom)
        d.tile(c, r, Sig.BATTERY)
    }
}

/** Gear and speed | 12 live tiles, each with its last minute as a line. */
class ClusterDash(d: Pieces) : Dash(d) {
    private val sigs = arrayOf(Sig.RPM, Sig.THROTTLE, Sig.LOAD, Sig.MAP, Sig.ECONOMY, Sig.FLOW, Sig.COOLANT, Sig.INTAKE, Sig.TRIM, Sig.GRADE, Sig.BRAKE, Sig.BATTERY)

    override fun draw(c: Canvas, a: RectF, m: DriveModel, s: Snapshot) {
        val g = 10 * u
        val leftW = (a.width() - g) * 0.19f
        val half = (a.height() - g) / 2
        r.set(a.left, a.top, a.left + leftW, a.top + half)
        d.gear(c, r, m)
        r.set(a.left, a.bottom - half, a.left + leftW, a.bottom)
        d.speed(c, r)
        val x0 = a.left + leftW + g
        val tw = (a.right - x0 - 3 * g) / 4
        val th = (a.height() - 2 * g) / 3
        for (i in sigs.indices) {
            val x = x0 + (i % 4) * (tw + g)
            val y = a.top + (i / 4) * (th + g)
            r.set(x, y, x + tw, y + th)
            d.trendTile(c, r, sigs[i])
        }
    }
}

/** Gear and speed | G-ball with a short trail | smoothness and peak g. */
class SportDash(d: Pieces) : Dash(d) {
    private val trailX = FloatArray(40)
    private val trailY = FloatArray(40)
    private val trailT = LongArray(40)
    private var head = 0
    private var count = 0

    override fun feed(s: Snapshot) {
        val gl = s.app.trip.gLong ?: return
        val last = (head - 1 + trailX.size) % trailX.size
        if (count > 0 && s.now - trailT[last] in 0 until 90) return
        trailX[head] = (s.app.trip.gLat ?: 0.0).toFloat()
        trailY[head] = gl.toFloat()
        trailT[head] = s.now
        head = (head + 1) % trailX.size
        if (count < trailX.size) count++
    }

    override fun draw(c: Canvas, a: RectF, m: DriveModel, s: Snapshot) {
        val p = Theme.p
        val g = 12 * u
        val leftW = (a.width() - 2 * g) * 0.21f
        val rightW = (a.width() - 2 * g) * 0.29f
        val half = (a.height() - g) / 2
        val tr = s.app.trip
        r.set(a.left, a.top, a.left + leftW, a.top + half)
        d.gear(c, r, m)
        r.set(a.left, a.bottom - half, a.left + leftW, a.bottom)
        d.speed(c, r)
        r.set(a.left + leftW + g, a.top, a.right - rightW - g, a.bottom)
        ball(c, r, s)

        // Smoothness this trip, then the three peaks
        val x = a.right - rightW
        val th = 92 * u
        val gap = 10 * u
        r.set(x, a.top, a.right, a.bottom - 3 * (th + gap))
        d.card(c, r)
        val pad = 16 * u
        d.label(c, "SMOOTHNESS", r.left + pad, r.top + 26 * u)
        val sm = tr.smooth
        d.value(c, sm?.toString() ?: Fmt.DASH, if (sm != null) "of 100" else "", r.left + pad, r.centerY() + 26 * u, 72f,
            if (sm == null) p.stale else p.text(Levels.smooth(sm)), p.ink3, r.width() - 2 * pad)
        d.type(Ui.regular, Brush.LABEL, p.ink3)
        val hint = when {
            tr.gLong == null && s.t != null -> "Motion sensor silent"
            sm == null -> "Needs a few minutes"
            else -> "Gentle driving scores high"
        }
        c.drawText(d.ellip(hint, r.width() - 2 * pad), r.left + pad, r.bottom - 16 * u, d.txt)
        peak(c, x, a, 0, th, gap, "PEAK BRAKING", tr.peakBrakeG)
        peak(c, x, a, 1, th, gap, "PEAK CORNERING", tr.peakCornerG)
        peak(c, x, a, 2, th, gap, "PEAK ACCEL", tr.peakAccelG)
    }

    private fun peak(c: Canvas, x: Float, a: RectF, i: Int, h: Float, gap: Float, name: String, v: Double?) {
        val top = a.bottom - (3 - i) * h - (2 - i) * gap
        r.set(x, top, a.right, top + h)
        // A peak is a fact about the drive, not an alarm: only a hard one gets a warning card
        val t = Levels.gForce(v)
        d.tile(c, r, name, Fmt.two(v), "g", if (t == Tone.CRIT) Tone.WARN else Tone.NONE, v != null)
    }

    /** Rings at 0.25, 0.5 and 0.75 g; braking moves the dot up, a right turn moves it left. */
    private fun ball(c: Canvas, r: RectF, s: Snapshot) {
        val p = Theme.p
        d.card(c, r)
        val pad = 16 * u
        val gl = s.app.trip.gLong
        val gs = s.app.trip.gLat
        val total = gl?.let { sqrt(it * it + (gs ?: 0.0) * (gs ?: 0.0)) }
        d.label(c, "G-FORCE", r.left + pad, r.top + 26 * u)
        d.value(c, Fmt.two(total), if (total == null) "" else "g", r.right - pad, r.top + 38 * u, 34f, if (total == null) p.stale else p.ink, p.ink3, r.width() * 0.5f, right = true)
        val note = when {
            gl == null -> if (s.t != null) "Motion sensor not reporting" else null
            gs == null -> "Sideways g needs newer ESP32 firmware"
            else -> null
        }
        val top = r.top + 74 * u
        val bottom = r.bottom - pad - (if (note != null) 48 else 26) * u
        val cx = r.centerX()
        val cy = (top + bottom) / 2
        val rad = max(20 * u, min(r.width() / 2 - pad, (bottom - top) / 2))
        val scale = rad / G_MAX
        d.line(c, cx - rad, cy, cx + rad, cy)
        d.line(c, cx, cy - rad, cx, cy + rad)
        d.stroke.strokeWidth = max(1f, 1.4f * u)
        for (k in 1..3) {
            d.stroke.color = if (k == 2) p.lineStrong else p.line
            c.drawCircle(cx, cy, k * 0.25f * scale, d.stroke)
        }
        d.type(Ui.medium, Brush.LABEL, p.ink3)
        c.drawText("0.5", cx + 0.5f * scale + 5 * u, cy - 5 * u, d.txt)
        d.txt.textAlign = Paint.Align.CENTER
        c.drawText("BRAKE", cx, cy - rad - 8 * u, d.txt)
        c.drawText("ACCEL", cx, cy + rad + 20 * u, d.txt)

        val lim = rad + 6 * u
        for (i in 0 until count) {
            val k = (head - count + i + trailX.size * 2) % trailX.size
            val age = s.now - trailT[k]
            if (age > TRAIL_MS || age < 0) continue
            val f = 1f - age.toFloat() / TRAIL_MS
            d.fill.color = p.accent
            d.fill.alpha = (f * 90).toInt()
            c.drawCircle((cx + trailX[k] * scale).coerceIn(cx - lim, cx + lim), (cy + trailY[k] * scale).coerceIn(cy - lim, cy + lim), (4 + 4 * f) * u, d.fill)
        }
        d.fill.alpha = 255
        if (gl != null) {
            val x = (cx + (gs ?: 0.0).toFloat() * scale).coerceIn(cx - lim, cx + lim)
            val y = (cy + gl.toFloat() * scale).coerceIn(cy - lim, cy + lim)
            // Bigger as well as redder when the force is high, so colour isn't the only sign
            val size = (13f + 9f * ((total ?: 0.0) / 0.6).coerceIn(0.0, 1.0).toFloat()) * u
            d.fill.color = p.mark(Levels.gForce(total))
            c.drawCircle(x, y, size, d.fill)
            d.stroke.color = p.surface
            d.stroke.strokeWidth = 3 * u
            c.drawCircle(x, y, size, d.stroke)
        }
        if (note != null) {
            d.type(Ui.regular, 17f, p.ink2, Paint.Align.CENTER)
            c.drawText(d.ellip(note, r.width() - 2 * pad), cx, r.bottom - 14 * u, d.txt)
        }
    }

    private companion object {
        /** The outer edge of the circle, and how long the trail lasts. */
        const val G_MAX = 0.8f
        const val TRAIL_MS = 3000L
    }
}

/** A very big speed, the gear, one focus panel and one quiet line. */
class CalmDash(d: Pieces) : Dash(d) {
    override fun draw(c: Canvas, a: RectF, m: DriveModel, s: Snapshot) {
        val p = Theme.p
        val g = 14 * u
        val leftW = (a.width() - g) * 0.42f
        val box = 104 * u
        val sp = d.signals[Sig.SPEED]
        val speedH = a.height() - box - g
        r2.set(a.left, a.top, a.left + leftW, a.top + speedH)
        d.hit(r2, Sig.SPEED)
        d.type(Ui.num, 210f, if (sp.known) p.ink else p.stale, Paint.Align.CENTER)
        d.fit(sp.text, leftW - 20 * u)
        val cy = a.top + speedH * 0.46f
        c.drawText(sp.text, a.left + leftW / 2, d.mid(cy), d.txt)
        val below = cy + d.capHeight() / 2
        d.type(Ui.medium, 24f, p.ink3, Paint.Align.CENTER)
        c.drawText("km/h", a.left + leftW / 2, min(below + 42 * u, a.top + speedH - 6 * u), d.txt)

        // Gear, then the shift hint or the revs
        r.set(a.left, a.bottom - box, a.left + leftW, a.bottom)
        d.card(c, r)
        val pad = 20 * u
        d.type(Ui.medium, Brush.LABEL, p.ink3)
        c.drawText("GEAR", r.left + pad, d.mid(r.centerY()), d.txt)
        d.type(Ui.num, 68f, if (m.gearKnown) p.ink else p.stale, Paint.Align.CENTER)
        c.drawText(m.gear, r.left + r.width() * 0.40f, d.mid(r.centerY()), d.txt)
        val h = m.shift
        if (h != null) {
            d.shift(c, h, r.right - pad - 44 * u, r.centerY(), 30f)
        } else {
            val rpm = d.signals[Sig.RPM]
            d.type(Ui.num, 28f, 0)
            d.value(c, rpm.text, "rpm", r.right - pad, d.mid(r.centerY()), 28f, if (rpm.known) p.ink2 else p.stale, p.ink3, r.width() * 0.42f, right = true)
        }

        val quiet = 64 * u
        r.set(a.left + leftW + g, a.top, a.right, a.bottom - quiet - g)
        m.focus?.let { d.focus(c, r, it, footer = false) }
        r.set(r.left, a.bottom - quiet, a.right, a.bottom)
        quietLine(c, r)
    }

    /** Anything wrong first, then the two readings that matter. */
    private fun quietLine(c: Canvas, r: RectF) {
        val p = Theme.p
        val cool = d.signals[Sig.COOLANT]
        val batt = d.signals[Sig.BATTERY]
        val trim = d.signals[Sig.TRIM]
        val tone = when {
            cool.tone == Tone.CRIT || batt.tone == Tone.CRIT -> Tone.CRIT
            cool.tone == Tone.WARN || batt.tone == Tone.WARN || trim.tone == Tone.WARN -> Tone.WARN
            else -> Tone.NONE
        }
        val look = p.look(tone)
        d.card(c, r, look, 14f)
        val word = when {
            cool.tone == Tone.CRIT -> "Coolant critical"
            cool.tone == Tone.WARN -> "Coolant hot"
            batt.tone != Tone.NONE -> "Battery low"
            trim.tone != Tone.NONE -> "Fuel trim off"
            else -> "All normal"
        }
        val pad = 18 * u
        Icons.draw(c, if (tone == Tone.NONE) Icon.CHECK else Icon.ALERT, r.left + pad + 11 * u, r.centerY(), 24 * u, if (tone == Tone.NONE) p.good else look.ink)
        d.type(Ui.medium, 20f, look.ink)
        val base = d.mid(r.centerY())
        c.drawText(word, r.left + pad + 32 * u, base, d.txt)
        d.type(Ui.regular, 18f, if (tone == Tone.NONE) p.ink2 else look.ink2, Paint.Align.RIGHT)
        c.drawText("Coolant ${cool.text} °C  ·  ${batt.text} V", r.right - pad, base, d.txt)
    }
}

/** Economy dial | this trip | driving habits. */
class EcoDash(d: Pieces) : Dash(d) {
    override fun draw(c: Canvas, a: RectF, m: DriveModel, s: Snapshot) {
        val p = Theme.p
        val g = 12 * u
        val hab = 88 * u
        val mainB = a.bottom - hab - g
        val leftW = (a.width() - g) * 0.47f
        val t = s.t
        val tr = s.app.trip
        val f = m.focus
        val pad = 18 * u

        r.set(a.left, a.top, a.left + leftW, mainB)
        d.card(c, r)
        val hb = r.top + 46 * u
        val gw = d.label(c, "GEAR", r.left + pad, hb)
        d.type(Ui.num, 44f, if (m.gearKnown) p.ink else p.stale)
        c.drawText(m.gear, r.left + pad + gw + 10 * u, hb, d.txt)
        m.shift?.let { d.shift(c, it, r.left + pad + gw + 92 * u, hb - 15 * u, 24f) }
        val sp = d.signals[Sig.SPEED]
        d.value(c, sp.text, "km/h", r.right - pad, hb, 44f, if (sp.known) p.ink else p.stale, p.ink3, r.width() * 0.45f, right = true)
        r2.set(r.centerX(), r.top, r.right, hb + 8 * u)
        d.hit(r2, Sig.SPEED)

        if (f != null && f.mode != FocusMode.EFFICIENCY && f.mode != FocusMode.CLIMB) {
            // Coolant, idle, road ahead and descent keep their own panel here
            r2.set(r.left, hb + 14 * u, r.right, r.bottom)
            d.focus(c, r2, f, footer = false, hero = 60f)
        } else {
            dial(c, r, hb, s)
            r2.set(r.left, hb + 8 * u, r.right, r.bottom)
            d.hit(r2, Sig.ECONOMY)
        }

        // This trip
        r.set(a.left + leftW + g, a.top, a.right, mainB)
        d.card(c, r)
        d.label(c, "THIS TRIP", r.left + pad, r.top + 26 * u)
        d.type(Ui.num, 52f, if (t?.tripRs == null) p.stale else p.ink)
        var y = r.top + 40 * u + d.capHeight()
        c.drawText(Fmt.money(t?.tripRs), r.left + pad, y, d.txt)
        d.type(Ui.regular, 19f, p.ink2)
        y += 30 * u
        c.drawText(d.ellip("${Fmt.km(t?.tripKm)} km  ·  ${Fmt.clock(tr.tripSeconds)}  ·  ${Fmt.one(t?.tripL)} L", r.width() - 2 * pad), r.left + pad, y, d.txt)
        y += 12 * u
        val idleCost = if (tr.idleLitres > 0) " · ${Fmt.money(tr.idleLitres * s.price)}" else ""
        val h = (r.bottom - 8 * u - y) / 5
        row(c, 0, y, h, "Average", "${d.signals[Sig.AVERAGE].text} km/L", d.signals[Sig.AVERAGE].known)
        row(c, 1, y, h, "Cost per km", Fmt.rupeesPerKm(s.price, s.tripAvgKml), s.tripAvgKml != null)
        row(c, 2, y, h, "On zero fuel", "${Fmt.km(t?.cutKm)} km", t?.cutKm != null)
        row(c, 3, y, h, "Idling", "${Fmt.duration(t?.idleS)}$idleCost", t?.idleS != null)
        row(c, 4, y, h, "Since fill-up", "${Fmt.km(tr.kmSinceFill)} km · ${Fmt.one(tr.fuelSinceFillL)} L", true)

        // Habits this trip
        val tw = (a.width() - 5 * g) / 6
        habit(c, a, 0, tw, g, hab, "HARD GAS", tr.harshAccel.toString(), "", Levels.count(tr.harshAccel), true)
        habit(c, a, 1, tw, g, hab, "HARD STOPS", tr.harshBrake.toString(), "", Levels.count(tr.harshBrake), true)
        habit(c, a, 2, tw, g, hab, "LUGGING", tr.lugging.toString(), "", Levels.count(tr.lugging), true)
        habit(c, a, 3, tw, g, hab, "CLUTCH", d.signals[Sig.CLUTCH].text, "kJ", Tone.NONE, d.signals[Sig.CLUTCH].known)
        habit(c, a, 4, tw, g, hab, "MAX TEMP", Fmt.celsius(tr.maxCoolant), "°C", Levels.coolantMax(tr.maxCoolant), tr.maxCoolant != null)
        val sm = tr.smooth
        habit(c, a, 5, tw, g, hab, "SMOOTH", sm?.toString() ?: Fmt.DASH, "", Levels.smooth(sm), sm != null)
    }

    private fun row(c: Canvas, i: Int, y: Float, h: Float, name: String, value: String, known: Boolean) {
        val p = Theme.p
        val pad = 18 * u
        val top = y + i * h
        d.line(c, r.left + pad, top, r.right - pad, top)
        d.type(Ui.regular, 19f, p.ink2)
        val base = d.mid(top + h / 2)
        c.drawText(name, r.left + pad, base, d.txt)
        val nw = d.txt.measureText(name)
        d.type(Ui.bold, 20f, if (known) p.ink else p.stale, Paint.Align.RIGHT)
        d.fit(value, r.width() - 2 * pad - nw - 14 * u)
        c.drawText(value, r.right - pad, base, d.txt)
    }

    private fun habit(c: Canvas, a: RectF, i: Int, w: Float, g: Float, h: Float, name: String, value: String, unit: String, tone: Tone, known: Boolean) {
        val x = a.left + i * (w + g)
        r2.set(x, a.bottom - h, x + w, a.bottom)
        d.tile(c, r2, name, value, unit, tone, known)
    }

    /** Half dial 0 to 30 km/L; the tick is this trip's average. */
    private fun dial(c: Canvas, r: RectF, hb: Float, s: Snapshot) {
        val p = Theme.p
        val e = d.signals[Sig.ECONOMY]
        val cut = s.t?.cut == true
        val cy = r.bottom - 52 * u
        val radius = min(r.width() * 0.42f, cy - hb - 34 * u)
        if (radius < 30 * u) return
        val cx = r.centerX()
        val sw = 20 * u
        d.arc(c, cx, cy, radius, sw, 180f, 180f, if (e.known) (e.value / 30).toFloat() else Float.NaN, p.mark(if (e.tone == Tone.GOOD) Tone.GOOD else Tone.NONE))
        if (!e.marker.isNaN()) {
            val ang = Math.toRadians(180.0 + e.marker.coerceIn(0.0, 30.0) / 30 * 180)
            val ca = cos(ang).toFloat()
            val sa = sin(ang).toFloat()
            d.line(c, cx + ca * (radius - sw / 2 - 4 * u), cy + sa * (radius - sw / 2 - 4 * u),
                cx + ca * (radius + sw / 2 + 4 * u), cy + sa * (radius + sw / 2 + 4 * u), p.ink, 3f)
            d.type(Ui.regular, Brush.LABEL, p.ink3, Paint.Align.CENTER)
            val lr = radius - sw / 2 - 26 * u
            c.drawText("avg", cx + ca * lr, d.mid(cy + sa * lr), d.txt)
        }
        d.type(Ui.regular, Brush.LABEL, p.ink3, Paint.Align.CENTER)
        c.drawText("0", cx - radius, cy + 28 * u, d.txt)
        c.drawText("30", cx + radius, cy + 28 * u, d.txt)
        if (cut) {
            d.type(Ui.num, min(48f, radius / u * 0.30f), p.good, Paint.Align.CENTER)
            c.drawText("FUEL CUT", cx, cy - 18 * u, d.txt)
        } else {
            d.type(Ui.num, min(84f, radius / u * 0.50f), if (e.known) p.ink else p.stale, Paint.Align.CENTER)
            c.drawText(e.text, cx, cy - 18 * u, d.txt)
        }
        d.type(Ui.medium, 19f, p.ink2, Paint.Align.CENTER)
        c.drawText(if (cut) "0.0 L/h" else "km/L", cx, cy + 10 * u, d.txt)
        d.type(Ui.regular, 18f, if (cut) p.good else p.ink3, Paint.Align.CENTER)
        c.drawText(if (cut) "Rolling on zero fuel" else "${Fmt.rupeesPerKm(s.price, s.t?.kml)} per km", cx, cy + 36 * u, d.txt)
    }
}

/** Gear | adaptive focus panel | coolant, trip average, grade and battery. */
class ClassicDash(d: Pieces) : Dash(d) {
    private val rows = arrayOf(Sig.AVERAGE, Sig.GRADE, Sig.BATTERY)

    override fun draw(c: Canvas, a: RectF, m: DriveModel, s: Snapshot) {
        val g = 12 * u
        val gearW = 218 * u
        val tilesW = 292 * u
        r.set(a.left, a.top, a.left + gearW, a.bottom)
        d.gear(c, r, m)
        r.set(a.left + gearW + g, a.top, a.right - tilesW - g, a.bottom)
        m.focus?.let { d.focus(c, r, it, footer = true) }
        val x = a.right - tilesW
        val cool = 146 * u
        r.set(x, a.top, a.right, a.top + cool)
        d.coolant(c, r)
        val h = (a.height() - cool - 3 * g) / 3
        for (i in rows.indices) {
            val top = a.top + cool + g + i * (h + g)
            r.set(x, top, a.right, top + h)
            d.rowTile(c, r, rows[i])
        }
    }
}
