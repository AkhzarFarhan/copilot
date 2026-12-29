package com.copilot.amaze.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.drive.CalmDash
import com.copilot.amaze.ui.drive.ClassicDash
import com.copilot.amaze.ui.drive.ClusterDash
import com.copilot.amaze.ui.drive.CockpitDash
import com.copilot.amaze.ui.drive.Dash
import com.copilot.amaze.ui.drive.DriveModel
import com.copilot.amaze.ui.drive.EcoDash
import com.copilot.amaze.ui.drive.Pieces
import com.copilot.amaze.ui.drive.ReportCard
import com.copilot.amaze.ui.drive.Sig
import com.copilot.amaze.ui.drive.Signals
import com.copilot.amaze.ui.drive.SportDash
import com.copilot.amaze.ui.drive.TelemetryDash
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * The Drive screen (ANDROID_UI_SPEC 5.1): one of seven styles over the full
 * height, and a bar at the bottom that is the same for all of them.
 *
 * Laid out in design units of a 928×600 dp area (a 1024×600 head unit without
 * the rail) and scaled to the real size, so a phone in landscape shows the same
 * screen. Never scrolls. A tap on a reading shows its last minute; a swipe,
 * while the car stands, changes the style.
 */
@SuppressLint("ViewConstructor")
class DriveView(ctx: Context, private val actions: Actions) : View(ctx) {

    companion object {
        /** Styles in swipe order, as stored in Prefs.dashStyle. */
        val STYLES = listOf("telemetry", "cockpit", "sport", "cluster", "calm", "eco", "classic")
        val STYLE_LABELS = listOf("Telemetry", "Cockpit", "Sport", "Cluster", "Calm", "Eco", "Classic")
        val STYLE_NOTES = listOf(
            "16 bar meters, gear and speed in the middle",
            "Rev dial with the speed inside",
            "G-force ball, smoothness and peaks",
            "12 readings with one-minute lines",
            "Very big speed, little else",
            "Economy dial and this trip's costs",
            "Gear, one adaptive panel, four tiles"
        )

        private const val MARGIN = 14f
        private const val BAR = 60f
        private const val GAP = 10f
        private const val TOAST_MS = 1_600L
        private const val ZOOM_MS = 8_000L
        /** A swipe must be quick: slow drags (a hand resting on the screen) do nothing. */
        private const val SWIPE_MAX_MS = 700L
        /** Rev arc: how fast it follows, how often it redraws, and the most a redraw may cost. */
        private const val SMOOTH_TAU_MS = 90f
        private const val SMOOTH_FRAME_MS = 66L
        private const val SMOOTH_MAX_NS = 2_500_000L

        private const val T_OLED = 1
        private const val T_EMPTY = 2
        private const val T_REPORT = 3
        private const val T_STATUS = 4
        private const val T_SUMMARY = 5
        private const val T_ZOOM = 6
        private const val T_METER = 7
    }

    interface Actions {
        fun oledNext()
        fun playDemo()
        fun allowUsb()
        /** A swipe picked another style; save it like the Settings choice. */
        fun dashStyleChanged(style: String)
        /** The trip report card was tapped away. */
        fun dismissReport()
        /** The connection light was tapped (during the demo: stop the demo). */
        fun statusTapped(demoChip: Boolean) {}
        /** The Summary button or the trip line was tapped. */
        fun openTripSummary() {}
    }

    private val signals = Signals()
    private val d = Pieces(signals)
    private val cockpit = CockpitDash(d)
    private val dashes: Map<String, Dash> = mapOf(
        "telemetry" to TelemetryDash(d), "cockpit" to cockpit, "sport" to SportDash(d), "cluster" to ClusterDash(d),
        "calm" to CalmDash(d), "eco" to EcoDash(d), "classic" to ClassicDash(d)
    )
    private val report = ReportCard(ctx, d)

    /** One of [STYLES]. */
    var style: String = STYLES[0]
        set(v) {
            if (field == v) return
            field = v
            zoom = null
            invalidate()
        }

    /** The styles a swipe goes through; empty = all. */
    var favourites: Set<String> = emptySet()
    /** Right-hand drive: puts Summary on the far-right corner closest to the driver. */
    var driverRight = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var oledPage = 0
        set(v) { if (field != v) { field = v; invalidate() } }

    private var model: DriveModel? = null
    private var snap: Snapshot? = null

    private val area = RectF()
    private val barR = RectF()
    private val statusR = RectF()
    private val summaryR = RectF()
    private val oledR = RectF()
    private val tripR = RectF()
    private val emptyBtnR = RectF()
    private val pop = RectF()
    private val u: Float get() = d.u

    fun bind(s: Snapshot) {
        snap = s
        signals.update(s)
        for (x in dashes.values) x.feed(s)
        model = DriveModel.of(s)
        // A new alert needs the meters: the last-minute chart gets out of the way
        s.app.banner?.let {
            if (it.prio <= 2 && it.shownMs != bannerSeen) zoom = null
            bannerSeen = it.shownMs
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        d.u = min(w / (928f * Ui.density), h / (600f * Ui.density)).coerceIn(0.45f, 1.6f) * Ui.density
        val m = MARGIN * u
        area.set(m, m, w - m, h - m - (BAR + GAP) * u)
        barR.set(m, h - m - BAR * u, w - m, h - m)
    }

    override fun onDraw(c: Canvas) {
        val m = model ?: return
        val s = snap ?: return
        val t0 = System.nanoTime()
        d.clearHits()
        d.pressedSig = if (pressed == T_METER) downSig else null
        val e = m.empty
        if (e != null) {
            drawEmpty(c, e)
        } else {
            if (style == "cockpit") smoothRevs()
            (dashes[style] ?: dashes.getValue(STYLES[0])).draw(c, area, m, s)
        }
        drawBar(c, m)
        zoom?.let { drawZoom(c, it) }
        drawToast(c)
        m.report?.let {
            d.fill.color = Theme.p.scrim
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), d.fill)
            pop.set(MARGIN * u, MARGIN * u, width - MARGIN * u, height - MARGIN * u)
            report.draw(c, it, pop, if (it.finished) "Last trip" else "Trip report")
        }
        val spent = System.nanoTime() - t0
        drawNs = if (drawNs == 0L) spent else (drawNs * 7 + spent) / 8
    }

    // ------------------------------------------------------------------ rev arc

    private var drawNs = 0L
    private var smoothAt = 0L

    /** Moves the rev arc toward the real value about 15 times a second, but only while drawing stays cheap. */
    private fun smoothRevs() {
        val slot = signals[Sig.RPM]
        val now = SystemClock.uptimeMillis()
        val target = if (slot.known) slot.value.toFloat() else Float.NaN
        val shown = cockpit.shownRpm
        if (target.isNaN() || shown.isNaN() || drawNs > SMOOTH_MAX_NS || now - smoothAt > 1_000) {
            cockpit.shownRpm = target
        } else {
            val next = shown + (target - shown) * (1 - exp(-(now - smoothAt) / SMOOTH_TAU_MS))
            if (abs(target - next) < 15f) {
                cockpit.shownRpm = target
            } else {
                cockpit.shownRpm = next
                postInvalidateDelayed(SMOOTH_FRAME_MS)
            }
        }
        smoothAt = now
    }

    // ------------------------------------------------------------------ nothing connected yet

    private fun drawEmpty(c: Canvas, e: DriveModel.Empty) {
        val p = Theme.p
        val cx = area.centerX()
        val cy = area.top + area.height() * 0.42f
        Icons.draw(c, Icon.DRIVE, cx, cy - 76 * u, 96 * u, p.stale)
        d.type(Ui.bold, 30f, p.ink, Paint.Align.CENTER)
        c.drawText(d.ellip(e.title, area.width()), cx, cy + 20 * u, d.txt)
        d.type(Ui.regular, 20f, p.ink2, Paint.Align.CENTER)
        c.drawText(d.ellip(e.sub, area.width()), cx, cy + 56 * u, d.txt)
        if (e.button != null) {
            val bw = 300 * u
            emptyBtnR.set(cx - bw / 2, cy + 88 * u, cx + bw / 2, cy + 88 * u + 72 * u)
            d.button(c, emptyBtnR, e.button, pressed == T_EMPTY, primary = true, icon = if (e.action == 1) Icon.PLAY else null, size = 20f)
        } else {
            emptyBtnR.setEmpty()
        }
    }

    // ------------------------------------------------------------------ bottom bar

    /** Connection light in words | trip so far | Summary | OLED page. In RHD, Summary sits closest to the driver. */
    private fun drawBar(c: Canvas, m: DriveModel) {
        val p = Theme.p
        val g = GAP * u
        val r = barR

        // Connection light
        val st = m.status
        val warn = st.tone == Tone.WARN || st.tone == Tone.CRIT
        val look = p.look(st.tone)
        d.type(Ui.medium, 18f, 0)
        val lead = 34 * u
        val tail = if (st.demo) 34 * u else 0f
        val sw = d.txt.measureText(st.text) + lead + tail + 32 * u
        statusR.set(r.left, r.top, r.left + sw, r.bottom)
        d.card(c, statusR, look, 14f)
        if (pressed == T_STATUS && !warn) {
            d.fill.color = p.surfaceSunken
            c.drawRoundRect(statusR, 14 * u, 14 * u, d.fill)
        }
        val ix = r.left + 26 * u
        if (warn) {
            Icons.draw(c, Icon.ALERT, ix, r.centerY(), 24 * u, look.ink)
        } else {
            d.fill.color = if (st.tone == Tone.NONE) p.stale else p.mark(st.tone)
            c.drawCircle(ix, r.centerY(), 7 * u, d.fill)
        }
        d.type(Ui.medium, 18f, look.ink)
        c.drawText(st.text, r.left + 10 * u + lead, d.mid(r.centerY()), d.txt)
        if (st.demo) Icons.draw(c, Icon.CLOSE, statusR.right - 27 * u, r.centerY(), 22 * u, p.ink2)

        // Buttons on the right
        var right = r.right
        val oledLabel = if (oledPage == 0) "OLED 2" else if (oledPage == 1) "OLED 3" else "OLED 1"
        if (driverRight) {
            summaryR.set(right - 144 * u, r.top, right, r.bottom)
            d.button(c, summaryR, "Summary", pressed == T_SUMMARY, primary = m.empty == null, icon = Icon.TRIP)
            right = summaryR.left - g
            if (m.empty == null) {
                oledR.set(right - 116 * u, r.top, right, r.bottom)
                d.button(c, oledR, oledLabel, pressed == T_OLED, primary = false, icon = Icon.CHEVRON, trailing = true, size = 17f)
                right = oledR.left - g
            } else {
                oledR.setEmpty()
            }
        } else {
            if (m.empty == null) {
                oledR.set(right - 116 * u, r.top, right, r.bottom)
                d.button(c, oledR, oledLabel, pressed == T_OLED, primary = false, icon = Icon.CHEVRON, trailing = true, size = 17f)
                right = oledR.left - g
            } else {
                oledR.setEmpty()
            }
            summaryR.set(right - 144 * u, r.top, right, r.bottom)
            d.button(c, summaryR, "Summary", pressed == T_SUMMARY, primary = m.empty == null, icon = Icon.TRIP)
            right = summaryR.left - g
        }

        // Trip line: the longest version that fits
        tripR.set(statusR.right + g, r.top, right, r.bottom)
        d.type(Ui.medium, 20f, if (m.tripKnown) p.ink else p.ink3)
        val room = tripR.width() - 20 * u
        var s = m.trip[m.trip.size - 1]
        for (i in m.trip.indices) if (d.txt.measureText(m.trip[i]) <= room) { s = m.trip[i]; break }
        d.fit(s, room)
        c.drawText(s, tripR.left + 10 * u, d.mid(r.centerY()), d.txt)
    }

    // ------------------------------------------------------------------ last minute of one reading

    private var zoom: Sig? = null
    private var zoomUntil = 0L
    private var bannerSeen = Long.MIN_VALUE

    private fun openZoom(sig: Sig) {
        zoom = sig
        zoomUntil = SystemClock.uptimeMillis() + ZOOM_MS
        invalidate()
        postInvalidateDelayed(ZOOM_MS + 50)
    }

    private fun drawZoom(c: Canvas, sig: Sig) {
        val now = SystemClock.uptimeMillis()
        if (now >= zoomUntil) {
            zoom = null
            return
        }
        val p = Theme.p
        d.fill.color = p.scrim
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), d.fill)
        val w = min(area.width(), 760 * u)
        val h = 408 * u
        val cy = height / 2f
        pop.set(width / 2f - w / 2, cy - h / 2, width / 2f + w / 2, cy + h / 2)
        d.card(c, pop, radius = 24f)
        val slot = signals[sig]
        val tr = slot.trend
        val pad = 26 * u
        val l = pop.left + pad
        val r = pop.right - pad
        val base = pop.top + 68 * u
        d.type(Ui.bold, 24f, p.ink)
        c.drawText(sig.label, l, base - 20 * u, d.txt)
        val sub = if (tr.min.isNaN()) "Last minute" else
            "Last minute  ·  Low ${sig.format(tr.min.toDouble())}  ·  High ${sig.format(tr.max.toDouble())}"
        d.type(Ui.medium, 17f, p.ink2)
        c.drawText(d.ellip(sub, w * 0.56f), l, base + 8 * u, d.txt)
        d.value(c, slot.text, slot.unit, r, base, 60f, if (!slot.known) p.stale else p.text(slot.tone), p.ink3, w * 0.42f, right = true)

        // Chart: scaled to what happened, but never tighter than a quarter of the meter's range
        val top = pop.top + 106 * u
        val bottom = pop.bottom - 58 * u
        val axis = 74 * u
        if (tr.min.isNaN()) {
            d.type(Ui.regular, 20f, p.ink3, Paint.Align.CENTER)
            c.drawText("No reading in the last minute", pop.centerX(), (top + bottom) / 2, d.txt)
            return
        }
        val range = (sig.hi - sig.lo).toFloat()
        val spread = max(tr.max - tr.min, range * 0.25f)
        val centre = (tr.max + tr.min) / 2
        val lo = centre - spread * 0.62f
        val hi = centre + spread * 0.62f
        for (z in sig.zones) {
            val y1 = bottom - ((z.from.toFloat() - lo) / (hi - lo)).coerceIn(0f, 1f) * (bottom - top)
            val y2 = bottom - ((z.to.toFloat() - lo) / (hi - lo)).coerceIn(0f, 1f) * (bottom - top)
            if (y1 - y2 < 1f) continue
            d.fill.color = p.mark(z.tone)
            d.fill.alpha = 46
            c.drawRect(l + axis, y2, r, y1, d.fill)
            d.fill.alpha = 255
            c.drawRect(l + axis, y2, l + axis + 4 * u, y1, d.fill)
        }
        for (k in 0..2) {
            val y = bottom - k * (bottom - top) / 2
            d.line(c, l + axis, y, r, y, p.line)
            d.type(Ui.medium, 17f, p.ink3, Paint.Align.RIGHT)
            c.drawText(sig.format((lo + (hi - lo) * k / 2).toDouble()), l + axis - 12 * u, d.mid(y), d.txt)
        }
        d.drawZoomTrend(c, tr, l + axis, top, r, bottom, lo, hi, p.mark(slot.tone))
        d.type(Ui.regular, 17f, p.ink3)
        c.drawText("60 s ago", l + axis, bottom + 28 * u, d.txt)
        d.txt.textAlign = Paint.Align.CENTER
        c.drawText("30 s ago", (l + axis + r) / 2, bottom + 28 * u, d.txt)
        d.txt.textAlign = Paint.Align.RIGHT
        c.drawText("now", r, bottom + 28 * u, d.txt)

        // Subtle remaining-time hairline along the bottom inside edge
        val rem = ((zoomUntil - now).toFloat() / ZOOM_MS).coerceIn(0f, 1f)
        d.bar(c, l, pop.bottom - 14 * u, r - l, 3.5f * u, rem, p.accent)
    }

    // ------------------------------------------------------------------ short message at the top

    private var toast = ""
    private var toastUntil = 0L

    private fun say(s: String) {
        toast = s
        toastUntil = SystemClock.uptimeMillis() + TOAST_MS
        invalidate()
        postInvalidateDelayed(TOAST_MS + 50)
    }

    private fun drawToast(c: Canvas) {
        if (SystemClock.uptimeMillis() >= toastUntil) return
        val p = Theme.p
        d.type(Ui.medium, 22f, p.bg, Paint.Align.CENTER)
        val w = d.txt.measureText(toast) + 56 * u
        pop.set(width / 2f - w / 2, 20 * u, width / 2f + w / 2, 80 * u)
        d.fill.color = p.ink
        c.drawRoundRect(pop, 30 * u, 30 * u, d.fill)
        c.drawText(toast, pop.centerX(), d.mid(pop.centerY()), d.txt)
    }

    private fun cycleStyle(step: Int) {
        val s = snap
        // The demo is played at a standstill, so only a moving GPS locks it
        val gps = s?.app?.gps?.speedKmh ?: 0.0
        if (s != null && (if (s.demo) gps > 5 else s.isDriving)) {
            say("Stop to change the style")
            return
        }
        val ring = STYLES.filter { favourites.isEmpty() || it in favourites || it == style }
        if (ring.size < 2) {
            say("Only one style is switched on in Settings")
            return
        }
        val i = (ring.indexOf(style) + step + ring.size) % ring.size
        style = ring[i]
        actions.dashStyleChanged(style)
        say("${STYLE_LABELS[STYLES.indexOf(style)]}  ·  ${i + 1} of ${ring.size}")
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    // ------------------------------------------------------------------ touch

    private var pressed = 0
    private var downTarget = 0
    private var downSig: Sig? = null
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var multi = false
    private var dragging = false

    /** The bar reaches to the edge of the screen for a finger, although it is drawn with a margin. */
    private fun inBar(r: RectF, x: Float, y: Float) = !r.isEmpty && x >= r.left - 5 * u && x <= r.right + 5 * u && y >= barR.top - 5 * u

    private fun targetAt(x: Float, y: Float): Int {
        val m = model ?: return 0
        return when {
            m.report != null -> T_REPORT
            zoom != null -> T_ZOOM
            inBar(statusR, x, y) -> T_STATUS
            inBar(oledR, x, y) -> T_OLED
            inBar(summaryR, x, y) || inBar(tripR, x, y) -> T_SUMMARY
            m.empty != null -> if (emptyBtnR.contains(x, y)) T_EMPTY else 0
            d.hitAt(x, y) != null -> T_METER
            else -> 0
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; downAt = e.eventTime
                multi = false; dragging = false
                downTarget = targetAt(e.x, e.y)
                downSig = if (downTarget == T_METER) d.hitAt(e.x, e.y) else null
                pressed = downTarget
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> { multi = true; pressed = 0; invalidate() }
            MotionEvent.ACTION_MOVE -> if (!dragging && (abs(e.x - downX) > 24 * u || abs(e.y - downY) > 24 * u)) {
                // Moving the finger turns a tap into a swipe, so the button under it doesn't fire
                dragging = true
                pressed = 0
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { pressed = 0; dragging = false; invalidate() }
            MotionEvent.ACTION_UP -> {
                val was = pressed
                pressed = 0
                invalidate()
                if (dragging) swipe(e) else if (was != 0 && was == targetAt(e.x, e.y)) tap(was, e)
            }
        }
        return true
    }

    /** Only a quick, clearly sideways, one-finger swipe across a good part of the screen counts. */
    private fun swipe(e: MotionEvent) {
        val m = model ?: return
        val dx = e.x - downX
        val quick = e.eventTime - downAt <= SWIPE_MAX_MS
        val far = abs(dx) >= max(140 * u, width * 0.22f)
        val sideways = abs(e.y - downY) <= abs(dx) * 0.5f
        if (!multi && quick && far && sideways && m.empty == null && m.report == null && zoom == null) cycleStyle(if (dx < 0) 1 else -1)
    }

    private fun tap(target: Int, e: MotionEvent) {
        when (target) {
            T_OLED -> actions.oledNext()
            T_EMPTY -> if (model?.empty?.action == 2) actions.allowUsb() else actions.playDemo()
            T_REPORT -> actions.dismissReport()
            T_STATUS -> actions.statusTapped(model?.status?.demo == true)
            T_SUMMARY -> actions.openTripSummary()
            T_ZOOM -> { zoom = null; invalidate() }
            T_METER -> downSig?.takeIf { it == d.hitAt(e.x, e.y) }?.let { openZoom(it) }
        }
    }
}
