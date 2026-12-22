package com.copilot.amaze.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.FocusMode
import com.copilot.amaze.core.LinkState
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.TripReport
import com.copilot.amaze.ui.widgets.Chip
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Drive screen (ANDROID_UI_SPEC 5.1): gear card, adaptive Focus panel,
 * tiles column and bottom strip, drawn on one Canvas.
 *
 * Everything is laid out in design units of an 880×496 dp area and scaled to
 * the real size, so the screen looks the same on a 1024×600 head unit and a
 * phone in landscape. Extra width goes to the Focus panel. Never scrolls.
 *
 * [bind] turns a snapshot into a small display model; the view redraws only
 * when that model changes.
 */
@SuppressLint("ViewConstructor")
class DriveView(ctx: Context, private val actions: Actions) : View(ctx) {

    companion object {
        /** Dashboard styles in swipe order, as stored in Prefs.dashStyle. */
        val STYLES = listOf("telemetry", "cockpit", "sport", "cluster", "calm", "eco", "classic")
        val STYLE_LABELS = listOf("Telemetry", "Cockpit", "Sport", "Cluster", "Calm", "Eco", "Classic")

        /** Styles that draw their own status row and use the screen's full height. */
        val FULL_HEIGHT = setOf("telemetry")
        /** G-ball: the outer edge of the circle, and how long the trail lasts. */
        private const val G_MAX = 0.8
        private const val TRAIL_MS = 3000L
        private const val TOAST_MS = 1400L
        /** A swipe must be quick: slow drags (a hand resting on the screen) do nothing. */
        private const val SWIPE_MAX_MS = 700L
    }

    interface Actions {
        fun oledNext()
        fun playDemo()
        fun allowUsb()
        /** A swipe on the Drive screen picked another dashboard style; save it like the Settings choice. */
        fun dashStyleChanged(style: String)
        /** The trip report card was tapped away. */
        fun dismissReport()
        /** The status lights drawn inside a full-height style were tapped (demo chip = stop the demo). */
        fun statusTapped(demoChip: Boolean) {}
        /** The Trip Summary button or trip strip was tapped. */
        fun openTripSummary() {}
    }

    // ------------------------------------------------------------------ model

    data class Line(val text: String, val size: Float, val color: Int, val bold: Boolean = false)

    data class BarM(
        val fraction: Float, val color: Int, val marker: Float?, val markerLabel: String?,
        val label: String?, val value: String?, val scale: Boolean
    )

    data class FocusM(
        val mode: FocusMode, val label: String, val labelColor: Int,
        val hero: String, val heroColor: Int, val heroSize: Float, val unit: String, val glyph: Int,
        val lines: List<Line>, val bar: BarM?, val chip: Pair<String, Chip.Kind>?, val note: Line?,
        val speed: String?, val rpm: String?, val gauge: Double?, val fanPeak: Double?
    )

    data class EmptyM(val title: String, val sub: String, val button: String?, val buttonAction: Int)

    data class Model(
        val night: Boolean,
        val empty: EmptyM?,
        val gear: String, val gearColor: Int, val shift: Pair<String, Chip.Kind>?,
        val focus: FocusM?,
        val ect: Double?, val ectText: String, val ectColor: Int, val ectState: String, val ectStateColor: Int, val fanPeak: Double?,
        val avg: String, val avgColor: Int, val grade: String, val gradeColor: Int, val batt: String, val battColor: Int,
        val trip: String, val brake: Double?, val oled: String,
        val report: TripReport? = null
    )

    private var model: Model? = null
    var oledPage = 0

    fun bind(s: Snapshot) {
        snap = s
        sample(s)
        trail(s)
        val m = build(s)
        // The styles show live numbers and trends beyond the model, so they redraw on every snapshot.
        if (m != model || style != "classic") {
            model = m
            invalidate()
        }
    }

    private fun build(s: Snapshot): Model {
        val p = Theme.p
        val oled = "OLED ▸ ${(oledPage + 1) % 3 + 1}"
        val empty = when {
            !s.espConnected && !s.demo -> when (s.link) {
                LinkState.PERMISSION_NEEDED -> EmptyM("Waiting for ESP32…", "USB access for the ESP32 was not allowed.", "Allow USB", 2)
                LinkState.PERMISSION_PENDING -> EmptyM("Waiting for ESP32…", "Tap OK on the USB permission question.", null, 0)
                LinkState.OPEN -> EmptyM("ESP32 connected — no data yet", "Check the ESP32 is powered and running.", null, 0)
                else -> EmptyM("Waiting for ESP32…", "Plug the ESP32 into the head unit's USB port. Or try the demo drive.", "Play demo drive", 1)
            }
            !s.obdConnected && s.t?.spd == null -> EmptyM(
                "ESP32 connected — waiting for engine data",
                when (s.elm) {
                    "connecting" -> "Connecting to OBDII…"
                    "connect_failed" -> "Could not reach the OBDII adapter. Is the ignition on?"
                    "ecu_no_reply" -> "Car's computer not answering. Turn the ignition on."
                    "lost" -> "OBDII connection lost. Reconnecting…"
                    else -> "Turn the ignition on."
                }, null, 0
            )
            else -> null
        }
        val t = s.t
        val gear = t?.gear
        val shift = when {
            t?.shift == "UP" && t.recGear != null -> "▲ ${t.recGear} eco" to Chip.Kind.GOOD
            t?.shift == "DOWN" && t.recGear != null -> "▼ ${t.recGear}" to Chip.Kind.WARN
            else -> null
        }
        val ect = s.ect
        val (state, stateColor) = when {
            ect == null -> "--" to p.stale
            ect >= 103 -> "Overheat" to p.critText
            ect >= 100 -> "Hot" to p.warnText
            ect < 60 -> "Cold" to p.info
            else -> "Normal" to p.good
        }
        val v = s.batteryV
        val running = (s.rpm ?: 0.0) > 400
        val battColor = when {
            v == null -> p.stale
            running && v < 12.0 -> p.critText
            running && v < 12.4 -> p.warnText
            else -> p.ink
        }
        val avg = s.tripAvgKml
        val brake = t?.brakeIdx?.takeIf { it >= 20 && s.app.focus != FocusMode.DESCENT }
        return Model(
            night = p.night,
            empty = empty,
            gear = Fmt.gear(gear),
            gearColor = if (gear == null || gear == 0) p.stale else p.ink,
            shift = shift,
            focus = if (empty == null) focus(s) else null,
            ect = ect, ectText = Fmt.celsius(ect), ectColor = if (ect == null) p.stale else p.ink,
            ectState = state, ectStateColor = stateColor,
            fanPeak = s.cfgNum("fan_peak")?.takeIf { it > 0 },
            avg = Fmt.one(avg), avgColor = if (avg == null) p.stale else p.ink,
            grade = Fmt.grade(t?.grade), gradeColor = if (t?.grade == null) p.stale else p.ink,
            batt = Fmt.one(v), battColor = battColor,
            trip = if (t?.tripKm == null) "TRIP  --" else
                "${Fmt.money(t.tripRs)} · ${Fmt.km(t.tripKm)} km · ${Fmt.clock(s.app.trip.tripSeconds)}",
            brake = brake,
            oled = oled,
            report = s.app.report
        )
    }

    private fun focus(s: Snapshot): FocusM {
        val p = Theme.p
        val t = s.t
        val mode = s.app.focus
        val speed = t?.spd?.let { Fmt.int(it) } ?: Fmt.DASH
        val rpm = s.rpm?.let { Fmt.rpm(it) }
        fun base(hero: String, heroColor: Int, unit: String, size: Float = 72f, glyph: Int = 0) =
            FocusM(mode, mode.label, p.ink3, hero, heroColor, size, unit, glyph, emptyList(), null, null, null, speed, rpm, null, null)

        return when (mode) {
            FocusMode.COOLANT -> {
                val ect = s.ect
                val cause = s.alerts.lastOrNull { it.id in setOf("FAN_NOT_RUNNING", "OVERHEAT_HIGHWAY", "COOLANT_OVERHEAT") && s.now - it.rxMs < 120_000 }
                val chip = when {
                    cause?.id == "FAN_NOT_RUNNING" -> "Fan may not be running" to Chip.Kind.CRIT
                    cause?.id == "OVERHEAT_HIGHWAY" -> "Overheating at speed" to Chip.Kind.CRIT
                    ect != null && ect >= 103 -> "Coolant critical" to Chip.Kind.CRIT
                    ect == null -> "Coolant reading lost" to Chip.Kind.WARN
                    else -> "Coolant hot" to Chip.Kind.WARN
                }
                base(Fmt.celsius(ect), zoneColor(ect), "°C").copy(
                    labelColor = p.critText, chip = chip, speed = null, rpm = null, gauge = ect,
                    fanPeak = s.cfgNum("fan_peak")?.takeIf { it > 0 }
                )
            }
            FocusMode.ROAD_AHEAD -> {
                val r = s.app.roadAhead
                val type = when (r?.type) { "POTHOLE" -> "Pothole"; "BUMP" -> "Bump"; else -> "Speed breaker" }
                base(r?.let { Fmt.int(it.distanceM) } ?: Fmt.DASH, if (r == null) p.stale else p.ink, "m").copy(
                    lines = listOf(Line(type, 22f, p.ink, bold = true), Line("Slow to 15 km/h", 20f, p.ink2)),
                    chip = if (r?.scrape == true) "Scrapes when loaded" to Chip.Kind.WARN else null
                )
            }
            FocusMode.DESCENT -> {
                val g = t?.grade
                val b = t?.brakeIdx
                val gear = t?.gear
                val chip = when {
                    gear != null && (gear >= 4 || gear == -1) -> "Use ${Fmt.ordinal(3)} gear" to Chip.Kind.WARN
                    gear != null && gear in 1..3 -> "Engine braking in ${Fmt.ordinal(gear)}" to Chip.Kind.GOOD
                    else -> "Use a lower gear" to Chip.Kind.NEUTRAL
                }
                base(Fmt.signedOne(g) + if (g != null) "°" else "", if (g == null) p.stale else p.ink, "", glyph = -1).copy(
                    bar = BarM(((b ?: 0.0) / 100).toFloat(), brakeColor(b), null, null, "BRAKE HEAT", b?.let { Fmt.int(it) } ?: Fmt.DASH, false),
                    chip = chip
                )
            }
            FocusMode.CLIMB -> {
                val g = t?.grade
                val chip = if (t?.shift == "DOWN") "▼ ${t.recGear ?: ""} · lugging" to Chip.Kind.WARN
                else t?.gear?.takeIf { it > 0 }?.let { "${Fmt.ordinal(it)} · right gear" to Chip.Kind.GOOD }
                base(Fmt.signedOne(g) + if (g != null) "°" else "", if (g == null) p.stale else p.ink, "", glyph = 1).copy(
                    lines = listOfNotNull(s.app.steepestClimb?.let { Line("Steepest so far ${Fmt.grade(it)}", 20f, p.ink2) }),
                    chip = chip
                )
            }
            FocusMode.IDLE -> {
                val tr = s.app.trip
                val perMin = tr.idleRupeesPerMin
                base(Fmt.moneySmall(tr.stopRupees), p.ink, "").copy(
                    lines = listOf(
                        Line("this stop · ${Fmt.minSec(tr.stopSeconds)} · ${Fmt.int(tr.stopLitres * 1000)} mL", 20f, p.ink2),
                        Line(if (perMin != null) "${Fmt.RUPEE}${String.format(java.util.Locale.US, "%.2f", perMin)} per minute at idle" else "Idle cost per minute --", 20f, p.ink2)
                    ),
                    note = Line("Today: ${Fmt.duration(tr.todayIdleSeconds)} idling · ${Fmt.money(tr.todayIdleRupees)}", 15f, p.ink3)
                )
            }
            FocusMode.EFFICIENCY -> {
                val kml = t?.kml
                val avg = s.tripAvgKml
                val zero = t?.cutKm?.takeIf { it >= 0.05 }?.let { Line("+${Fmt.one(it)} km on zero fuel this trip", 15f, p.good) }
                if (t?.cut == true) {
                    base("FUEL CUT", p.good, "", size = 48f).copy(lines = listOf(Line("0.0 L/h", 20f, p.ink2)), note = zero)
                } else {
                    base(Fmt.one(kml), if (kml == null) p.stale else p.ink, "km/L").copy(
                        lines = listOf(Line("${Fmt.rupeesPerKm(s.price, kml)} per km", 20f, p.ink2)),
                        bar = if (kml != null) BarM(
                            (kml / 30.0).toFloat().coerceIn(0f, 1f),
                            if (avg != null && kml >= avg) p.good else p.ink2,
                            avg?.let { (it / 30.0).toFloat().coerceIn(0f, 1f) },
                            avg?.let { "trip avg ${Fmt.one(it)}" }, null, null, true
                        ) else null,
                        note = zero
                    )
                }
            }
        }
    }

    private fun zoneColor(ect: Double?): Int {
        val p = Theme.p
        return when {
            ect == null -> p.stale
            ect >= 103 -> p.crit
            ect >= 100 -> p.warn
            ect < 60 -> p.info
            else -> p.good
        }
    }

    private fun brakeColor(b: Double?): Int {
        val p = Theme.p
        return when {
            b == null -> p.stale
            b >= 80 -> p.crit
            b >= 60 -> p.warn
            else -> p.good
        }
    }

    // ------------------------------------------------------------------ drawing

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val txt = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { fontFeatureSettings = "tnum" }
    private val rect = RectF()
    private val tmp = RectF()
    private val tmp2 = RectF()
    private val battR = RectF()
    private val path = Path()

    private var u = 1f
    private val gearR = RectF()
    private val focusR = RectF()
    private val tilesR = RectF()
    private val bottomR = RectF()
    private val oledR = RectF()
    private val summaryR = RectF()
    private val tripHitR = RectF()
    private val emptyBtnR = RectF()
    private var pressed = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val d = Ui.density
        u = min(w / (880f * d), h / (496f * d)).coerceIn(0.45f, 1.5f) * d
        layoutClassic(w, h)
    }

    /** The Classic layout's rectangles. The other styles reuse some of them, so this runs before Classic draws. */
    private fun layoutClassic(w: Int, h: Int) {
        val g = 16 * u
        val bh = 104 * u
        val mainH = h - bh - g
        val gearW = 0.26f * 848 * u
        val tilesW = 0.34f * 848 * u
        val focusW = w - 2 * g - gearW - tilesW
        gearR.set(0f, 0f, gearW, mainH)
        focusR.set(gearW + g, 0f, gearW + g + focusW, mainH)
        tilesR.set(focusR.right + g, 0f, w.toFloat(), mainH)
        bottomR.set(0f, h - bh, w.toFloat(), h.toFloat())
        val bw = 144 * u
        val sw = 156 * u
        val bp = 16 * u
        oledR.set(bottomR.right - bp - bw, bottomR.top + bp, bottomR.right - bp, bottomR.bottom - bp)
        summaryR.set(oledR.left - 12 * u - sw, bottomR.top + bp, oledR.left - 12 * u, bottomR.bottom - bp)
        tripHitR.set(bottomR.left, bottomR.top, summaryR.left - 8 * u, bottomR.bottom)
    }

    override fun onDraw(c: Canvas) {
        drawContent(c)
        drawStyleToast(c)
        model?.report?.let { drawReport(c, it) }
    }

    private fun drawContent(c: Canvas) {
        val m = model ?: return
        val p = Theme.p
        val e = m.empty
        if (e != null) {
            drawEmpty(c, e)
            return
        }
        val s = snap
        if (s != null) {
            when (style) {
                "telemetry" -> { drawTelemetry(c, m, s); return }
                "cockpit" -> { drawCockpit(c, m, s); return }
                "sport" -> { drawSport(c, m, s); return }
                "cluster" -> { drawCluster(c, m, s); return }
                "calm" -> { drawCalm(c, m, s); return }
                "eco" -> { drawEco(c, m, s); return }
            }
        }
        layoutClassic(width, height)
        card(c, gearR)
        card(c, focusR)
        drawGear(c, m)
        m.focus?.let { drawFocus(c, it) }
        drawTiles(c, m)
        card(c, bottomR)
        // Bottom strip: trip summary, brake bar, Summary button, OLED button
        txt.typeface = Ui.medium
        txt.textSize = 22 * u
        txt.color = p.ink
        txt.textAlign = Paint.Align.LEFT
        var right = summaryR.left - 20 * u
        if (m.brake != null) {
            val bw = 180 * u
            val left = right - bw
            label(c, "BRAKE", left, bottomR.centerY() - 14 * u)
            bar(c, left, bottomR.centerY() + 2 * u, bw - 52 * u, 16 * u, (m.brake / 100).toFloat(), brakeColor(m.brake), null)
            txt.typeface = Ui.bold; txt.textSize = 20 * u; txt.color = p.ink; txt.textAlign = Paint.Align.RIGHT
            c.drawText(Fmt.int(m.brake), left + bw, bottomR.centerY() + 10 * u + 2 * u, txt)
            right = left - 20 * u
        }
        tripHitR.set(bottomR.left, bottomR.top, right, bottomR.bottom)
        txt.typeface = Ui.medium; txt.textSize = 22 * u; txt.textAlign = Paint.Align.LEFT
        txt.color = if (m.trip.contains("--")) p.ink3 else p.ink
        val tripText = TextUtils.ellipsize(m.trip, txt, max(0f, right - bottomR.left - 40 * u), TextUtils.TruncateAt.END).toString()
        c.drawText(tripText, bottomR.left + 24 * u, centerBase(bottomR.centerY()), txt)
        button(c, summaryR, "Summary", pressed == 5, primary = true, icon = Icon.TRIP, fontSizeDp = 18f)
        button(c, oledR, m.oled, pressed == 1, primary = false, fontSizeDp = 18f)
    }

    private fun drawEmpty(c: Canvas, e: EmptyM) {
        val p = Theme.p
        val cx = width / 2f
        val cy = height * 0.40f
        Icons.draw(c, Icon.DRIVE, cx, cy - 64 * u, 72 * u, p.stale)
        txt.textAlign = Paint.Align.CENTER
        txt.typeface = Ui.regular
        txt.textSize = 24 * u
        txt.color = p.ink2
        c.drawText(ellip(e.title, width - 64 * u), cx, cy + 16 * u, txt)
        txt.textSize = 17 * u
        txt.color = p.ink3
        c.drawText(ellip(e.sub, width - 64 * u), cx, cy + 52 * u, txt)
        if (e.button != null) {
            txt.textSize = 20 * u
            val bw = max(260 * u, txt.measureText(e.button) + 72 * u)
            emptyBtnR.set(cx - bw / 2, cy + 84 * u, cx + bw / 2, cy + 84 * u + 72 * u)
            button(c, emptyBtnR, e.button, pressed == 2, primary = e.buttonAction == 2, icon = if (e.buttonAction == 1) Icon.PLAY else null)
        } else {
            emptyBtnR.setEmpty()
        }
    }

    private fun drawGear(c: Canvas, m: Model) {
        val p = Theme.p
        val r = gearR
        txt.textAlign = Paint.Align.CENTER
        txt.typeface = Ui.bold
        txt.textSize = min(168 * u, r.height() * 0.55f) * (if (m.gear == Fmt.gear(null)) 0.55f else 1f)
        Ui.fit(txt, m.gear, r.width() - 32 * u, txt.textSize)
        txt.color = m.gearColor
        val fm = txt.fontMetrics
        val digitCenter = r.top + r.height() * 0.40f
        c.drawText(m.gear, r.centerX(), digitCenter - (fm.ascent + fm.descent) / 2, txt)
        m.shift?.let { chip(c, it.first, it.second, r.centerX(), r.top + r.height() * 0.80f, center = true) }
    }

    private fun drawFocus(c: Canvas, f: FocusM) {
        val p = Theme.p
        val r = focusR
        val pad = 24 * u
        label(c, f.label, r.left + pad, r.top + pad + 12 * u, f.labelColor)
        val left = r.left + pad
        val maxW = r.width() - 2 * pad

        if (f.mode == FocusMode.COOLANT) {
            drawGauge(c, f, r)
            f.chip?.let { chip(c, it.first, it.second, r.centerX(), r.bottom - pad - 18 * u, center = true) }
            return
        }

        // Hero
        val heroBase = r.top + pad + 24 * u + f.heroSize * 0.78f * u + 8 * u
        txt.textAlign = Paint.Align.LEFT
        txt.typeface = Ui.bold
        val unitSize = max(15f, f.heroSize * 0.4f) * u
        txt.textSize = unitSize
        txt.typeface = Ui.medium
        val unitW = if (f.unit.isNotEmpty()) txt.measureText(f.unit) + 8 * u else 0f
        val glyphW = if (f.glyph != 0) 40 * u else 0f
        txt.typeface = Ui.bold
        Ui.fit(txt, f.hero, maxW - unitW - glyphW, f.heroSize * u)
        txt.color = f.heroColor
        c.drawText(f.hero, left, heroBase, txt)
        var x = left + txt.measureText(f.hero)
        if (f.unit.isNotEmpty()) {
            txt.typeface = Ui.medium
            txt.textSize = unitSize
            txt.color = p.ink2
            c.drawText(f.unit, x + 8 * u, heroBase, txt)
            x += unitW
        }
        if (f.glyph != 0) slope(c, x + 16 * u, heroBase - 26 * u, 28 * u, f.glyph)

        var y = heroBase + 14 * u
        for (line in f.lines) {
            y += line.size * u * 1.3f
            text(c, line, left, y, maxW)
        }
        f.bar?.let { b ->
            y += 20 * u
            if (b.label != null) {
                label(c, b.label, left, y + 4 * u)
                y += 14 * u
            } else if (b.markerLabel != null) {
                // label above the trip-average tick
                txt.typeface = Ui.regular; txt.textSize = 15 * u; txt.color = p.ink3
                val mx = left + (maxW - (if (b.value != null) 56 * u else 0f)) * (b.marker ?: 0f)
                txt.textAlign = Paint.Align.CENTER
                val lw = txt.measureText(b.markerLabel)
                val cx = mx.coerceIn(left + lw / 2, left + maxW - lw / 2)
                c.drawText(b.markerLabel, cx, y + 6 * u, txt)
                txt.textAlign = Paint.Align.LEFT
                y += 14 * u
            }
            val barW = if (b.value != null) maxW - 64 * u else maxW
            bar(c, left, y, barW, 16 * u, b.fraction, b.color, b.marker)
            if (b.value != null) {
                txt.typeface = Ui.bold; txt.textSize = 20 * u; txt.color = p.ink; txt.textAlign = Paint.Align.RIGHT
                c.drawText(b.value, left + maxW, y + 15 * u, txt)
                txt.textAlign = Paint.Align.LEFT
            }
            y += 16 * u
            if (b.scale) {
                txt.typeface = Ui.regular; txt.textSize = 15 * u; txt.color = p.ink3
                c.drawText("0", left, y + 20 * u, txt)
                txt.textAlign = Paint.Align.RIGHT
                c.drawText("30", left + barW, y + 20 * u, txt)
                txt.textAlign = Paint.Align.LEFT
                y += 20 * u
            }
        }
        f.chip?.let {
            y += 16 * u
            chip(c, it.first, it.second, left, y + 18 * u, center = false)
            y += 36 * u
        }
        f.note?.let {
            y += it.size * u * 1.6f
            text(c, it, left, y, maxW)
        }
        // Footer: speed + rpm on the bottom line
        if (f.speed != null) {
            val base = r.bottom - pad
            if (base > y + 24 * u) {
                txt.typeface = Ui.bold; txt.textSize = 32 * u; txt.color = if (f.speed == Fmt.DASH) p.stale else p.ink
                txt.textAlign = Paint.Align.LEFT
                c.drawText(f.speed, left, base, txt)
                var fx = left + txt.measureText(f.speed) + 6 * u
                txt.typeface = Ui.medium; txt.textSize = 15 * u; txt.color = p.ink3
                c.drawText("km/h", fx, base, txt)
                fx += txt.measureText("km/h")
                if (f.rpm != null) {
                    txt.typeface = Ui.regular; txt.textSize = 20 * u; txt.color = p.ink2
                    c.drawText("  ·  ${f.rpm} rpm", fx, base, txt)
                }
            }
        }
    }

    private fun drawGauge(c: Canvas, f: FocusM, r: RectF) {
        val p = Theme.p
        val sw = 18 * u
        val top = r.top + 56 * u
        val bottomLimit = r.bottom - 72 * u
        val radius = min(r.width() * 0.34f, (bottomLimit - top) * 0.58f)
        val cx = r.centerX()
        val cy = top + radius + 12 * u
        rect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        fun angle(v: Double) = 150f + ((v.coerceIn(40.0, 120.0) - 40) / 80 * 240).toFloat()
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = sw
        stroke.color = p.line
        c.drawArc(rect, 150f, 240f, false, stroke)
        // zone ticks just outside the arc
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeWidth = 4 * u
        tmp.set(rect)
        tmp.inset(-(sw / 2 + 5 * u), -(sw / 2 + 5 * u))
        stroke.color = p.info; c.drawArc(tmp, angle(40.0), angle(60.0) - angle(40.0), false, stroke)
        stroke.color = p.warn; c.drawArc(tmp, angle(100.0), angle(103.0) - angle(100.0), false, stroke)
        stroke.color = p.crit; c.drawArc(tmp, angle(103.0), angle(120.0) - angle(103.0), false, stroke)
        f.fanPeak?.let {
            stroke.color = p.ink3
            stroke.strokeWidth = 3 * u
            c.drawArc(tmp, angle(it) - 0.8f, 1.6f, false, stroke)
        }
        f.gauge?.let { v ->
            stroke.strokeCap = Paint.Cap.ROUND
            stroke.strokeWidth = sw
            stroke.color = f.heroColor
            c.drawArc(rect, 150f, angle(v) - 150f, false, stroke)
        }
        txt.textAlign = Paint.Align.CENTER
        txt.typeface = Ui.bold
        txt.textSize = min(72 * u, radius * 0.8f)
        txt.color = f.heroColor
        val fm = txt.fontMetrics
        c.drawText(f.hero, cx, cy - (fm.ascent + fm.descent) / 2, txt)
        txt.typeface = Ui.medium
        txt.textSize = 22 * u
        txt.color = p.ink2
        c.drawText("°C", cx, cy + radius * 0.55f, txt)
    }

    private fun drawTiles(c: Canvas, m: Model) {
        val p = Theme.p
        val g = 16 * u
        val r = tilesR
        val coolH = max(116 * u, r.height() * 0.31f)
        val rowH = (r.height() - coolH - 3 * g) / 3
        // Coolant tile
        tmp.set(r.left, r.top, r.right, r.top + coolH)
        card(c, tmp, 16 * u)
        val pad = 18 * u
        val lb = tmp.top + pad + 11 * u
        label(c, "COOLANT", tmp.left + pad, lb)
        txt.typeface = Ui.medium; txt.textSize = 15 * u; txt.color = m.ectStateColor; txt.textAlign = Paint.Align.RIGHT
        c.drawText(m.ectState, tmp.right - pad, lb, txt)
        txt.textAlign = Paint.Align.LEFT
        txt.typeface = Ui.bold
        txt.textSize = min(48 * u, coolH * 0.38f)
        txt.color = m.ectColor
        val vb = lb + 8 * u + txt.textSize * 0.76f
        c.drawText(m.ectText, tmp.left + pad, vb, txt)
        val vw = txt.measureText(m.ectText)
        txt.typeface = Ui.medium; txt.textSize = 19 * u; txt.color = p.ink3
        c.drawText("°C", tmp.left + pad + vw + 6 * u, vb, txt)
        val coolBottom = tmp.bottom
        band(c, tmp.left + pad, tmp.right - pad, min(vb + 20 * u, tmp.bottom - 14 * u), m.ect, m.fanPeak)

        var y = coolBottom + g
        rowTile(c, r.left, y, r.right, rowH, "TRIP AVG", m.avg, "km/L", m.avgColor); y += rowH + g
        rowTile(c, r.left, y, r.right, rowH, "GRADE", m.grade, "", m.gradeColor); y += rowH + g
        rowTile(c, r.left, y, r.right, rowH, "BATTERY", m.batt, "V", m.battColor)
    }

    private fun rowTile(c: Canvas, l: Float, t: Float, r: Float, h: Float, name: String, value: String, unit: String, color: Int) {
        val p = Theme.p
        tmp.set(l, t, r, t + h)
        card(c, tmp, 16 * u)
        val pad = 18 * u
        val cy = tmp.centerY()
        txt.typeface = Ui.medium; txt.textSize = 15 * u; txt.letterSpacing = 0.08f
        txt.color = p.ink3; txt.textAlign = Paint.Align.LEFT
        c.drawText(name, l + pad, centerBase(cy), txt)
        val labelW = txt.measureText(name)
        txt.letterSpacing = 0f
        txt.textAlign = Paint.Align.RIGHT
        var x = r - pad
        if (unit.isNotEmpty()) {
            txt.typeface = Ui.medium; txt.textSize = 15 * u; txt.color = p.ink3
            c.drawText(unit, x, centerBase(cy) + 6 * u, txt)
            x -= txt.measureText(unit) + 6 * u
        }
        txt.typeface = Ui.bold
        txt.color = if (value == Fmt.DASH) p.stale else color
        Ui.fit(txt, value, x - (l + pad + labelW + 12 * u), min(32 * u, h * 0.62f))
        c.drawText(value, x, centerBase(cy) + 6 * u, txt)
        txt.textAlign = Paint.Align.LEFT
    }

    /** Coolant mini band: 40–120 °C, warn 100–103, crit 103–120, marker dot. */
    private fun band(c: Canvas, l: Float, r: Float, cy: Float, ect: Double?, fanPeak: Double?) {
        val p = Theme.p
        val h = 8 * u
        fun x(v: Double) = l + ((v.coerceIn(40.0, 120.0) - 40) / 80 * (r - l)).toFloat()
        tmp.set(l, cy - h / 2, r, cy + h / 2)
        fill.color = p.line
        c.drawRoundRect(tmp, h / 2, h / 2, fill)
        fill.color = p.warn
        c.drawRect(x(100.0), cy - h / 2, x(103.0), cy + h / 2, fill)
        fill.color = p.crit
        tmp.set(x(103.0), cy - h / 2, r, cy + h / 2)
        c.drawRoundRect(tmp, h / 2, h / 2, fill)
        c.drawRect(x(103.0), cy - h / 2, x(110.0), cy + h / 2, fill)
        fanPeak?.let {
            fill.color = p.ink3
            c.drawRect(x(it) - 1 * u, cy - h, x(it) + 1 * u, cy + h, fill)
        }
        if (ect != null) {
            fill.color = p.surface
            c.drawCircle(x(ect), cy, 8 * u + 2.5f * u, fill)
            fill.color = when {
                ect >= 103 -> p.crit
                ect >= 100 -> p.warn
                ect < 60 -> p.info
                else -> p.ink
            }
            c.drawCircle(x(ect), cy, 8 * u, fill)
        }
    }

    // ------------------------------------------------------------------ dashboard styles

    /** Drive screen layout chosen in Settings: one of [STYLES]. */
    var style: String = "cockpit"
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The dashboard fills the screen with its own status lights: the activity hides its top bar. */
    val fullHeight: Boolean get() = style in FULL_HEIGHT && model?.empty == null

    private var snap: Snapshot? = null

    /** When a swipe changed the style, its name shows briefly at the top until this time. */
    private var toastUntil = 0L

    private fun cycleStyle(step: Int) {
        val i = STYLES.indexOf(style).coerceAtLeast(0)
        val next = STYLES[(i + step + STYLES.size) % STYLES.size]
        style = next
        actions.dashStyleChanged(next)
        toastUntil = android.os.SystemClock.uptimeMillis() + TOAST_MS
        invalidate()
        postInvalidateDelayed(TOAST_MS + 50)
        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun drawStyleToast(c: Canvas) {
        if (android.os.SystemClock.uptimeMillis() >= toastUntil) return
        val p = Theme.p
        val i = STYLES.indexOf(style).coerceAtLeast(0)
        val text = "${STYLE_LABELS[i]}  ·  ${i + 1} of ${STYLES.size}"
        txt.typeface = Ui.medium
        txt.textSize = 20 * u
        val w = txt.measureText(text) + 48 * u
        val h = 52 * u
        rc.set(width / 2f - w / 2, 16 * u, width / 2f + w / 2, 16 * u + h)
        fill.color = p.ink
        c.drawRoundRect(rc, h / 2, h / 2, fill)
        txt.color = p.bg
        txt.textAlign = Paint.Align.CENTER
        c.drawText(text, rc.centerX(), centerBase(rc.centerY()), txt)
        txt.textAlign = Paint.Align.LEFT
    }
    private val sysLight: Typeface by lazy { Typeface.create("sans-serif-light", Typeface.NORMAL) }
    private val light: Typeface get() = if (Ui.customFont) Ui.regular else sysLight
    private val ra = RectF()
    private val rb = RectF()
    private val rc = RectF()

    /** One minute of a signal, sampled twice a second, for the Cluster sparklines. */
    private class Spark(val cap: Int) {
        private val v = FloatArray(cap)
        private var head = 0
        var count = 0
            private set

        fun add(x: Double?) {
            v[head] = x?.toFloat() ?: Float.NaN
            head = (head + 1) % cap
            if (count < cap) count++
        }

        /** Oldest first, i in 0 until count. */
        operator fun get(i: Int): Float = v[(head - count + i + cap * 2) % cap]
    }

    private class Sig(val name: String, val unit: String, val lo: Float, val hi: Float, val fmt: (Double?) -> String)

    private val sigs = listOf(
        Sig("RPM", "rpm", 0f, 7000f) { Fmt.rpm(it) },
        Sig("THROTTLE", "%", 0f, 100f) { Fmt.int(it) },
        Sig("LOAD", "%", 0f, 100f) { Fmt.int(it) },
        Sig("MAP", "kPa", 20f, 105f) { Fmt.int(it) },
        Sig("ECONOMY", "km/L", 0f, 30f) { Fmt.one(it) },
        Sig("FUEL FLOW", "L/h", 0f, 6f) { Fmt.one(it) },
        Sig("COOLANT", "°C", 40f, 120f) { Fmt.celsius(it) },
        Sig("INTAKE AIR", "°C", 0f, 70f) { Fmt.celsius(it) },
        Sig("FUEL TRIM", "%", -20f, 20f) { Fmt.signedOne(it) },
        Sig("GRADE", "", -10f, 10f) { Fmt.grade(it) },
        Sig("BRAKE HEAT", "", 0f, 100f) { Fmt.int(it) },
        Sig("BATTERY", "V", 11f, 15f) { Fmt.one(it) }
    )
    private val sparks = Array(sigs.size) { Spark(120) }
    private var lastSample = 0L

    private fun clusterValues(s: Snapshot): List<Double?> = listOf(
        s.rpm, s.thr, s.lod, s.map, s.t?.kml, s.t?.lph, s.ect, s.iat, s.trimTotal, s.t?.grade, s.t?.brakeIdx, s.batteryV
    )

    private fun sample(s: Snapshot) {
        if (s.now >= lastSample && s.now - lastSample < 500) return
        lastSample = s.now
        val vals = clusterValues(s)
        for (i in sparks.indices) sparks[i].add(vals[i])
    }

    private fun redline(s: Snapshot): Double = s.cfgNum("redline")?.takeIf { it > 1000 } ?: 5700.0

    /** 0 normal, 1 warn, 2 critical, for the Cluster tile at [i]. */
    private fun level(i: Int, x: Double?, s: Snapshot): Int {
        if (x == null) return 0
        val running = (s.rpm ?: 0.0) > 400
        return when (i) {
            0 -> if (x >= redline(s)) 1 else 0
            6 -> if (x >= 103) 2 else if (x >= 100) 1 else 0
            7 -> if (x >= 60) 1 else 0
            8 -> if (abs(x) >= 15) 1 else 0
            10 -> if (x >= 80) 2 else if (x >= 60) 1 else 0
            11 -> if (running && x < 12.0) 2 else if (running && x < 12.4) 1 else 0
            else -> 0
        }
    }

    private fun alertOn(s: Snapshot) = s.app.focus == FocusMode.COOLANT || (s.ect ?: 0.0) >= 103

    private fun obdText(s: Snapshot) = "OBD ${Fmt.one(s.obdHz)} Hz"

    // ---- Telemetry: gear, speed and a rev bar on top; 15 bar meters; trip strip

    private val statusR = RectF()
    private var statusDemo = false

    /** One bar meter: [value] on [lo]..[hi]; [center] bars grow from zero both ways. */
    private class Meter(
        val name: String, val value: Double?, val text: String, val unit: String,
        val lo: Double, val hi: Double, val center: Boolean = false,
        val level: Int = 0, val spark: Int = -1, val marker: Double? = null, val color: Int? = null
    )

    private fun drawTelemetry(c: Canvas, m: Model, s: Snapshot) {
        val p = Theme.p
        val g = 10 * u
        val w = width.toFloat()
        val h = height.toFloat()
        val t = s.t
        val headH = max(78 * u, min(108 * u, h * 0.19f))
        val stripH = max(44 * u, min(60 * u, h * 0.10f))

        // Header: rev bar | gear | speed | status + battery — gear and speed in the middle
        val gearW = headH * 1.05f
        val speedW = headH * 1.55f
        val side = (w - gearW - speedW - 3 * g) / 2
        ra.set(side + g, 0f, side + g + gearW, headH)
        card(c, ra, 16 * u)
        txt.textAlign = Paint.Align.CENTER
        txt.typeface = Ui.bold
        txt.textSize = headH * (if (m.gear == Fmt.gear(null)) 0.45f else 0.74f)
        txt.color = m.gearColor
        c.drawText(m.gear, ra.centerX(), centerBase(ra.centerY() - (if (m.shift != null) 8 * u else 0f)), txt)
        m.shift?.let { (text, kind) ->
            txt.typeface = Ui.bold; txt.textSize = 15 * u
            txt.color = Chip.colors(kind).second
            c.drawText(text.removeSuffix(" eco"), ra.centerX(), ra.bottom - 9 * u, txt)
        }
        rb.set(ra.right + g, 0f, ra.right + g + speedW, headH)
        card(c, rb, 16 * u)
        val sp = t?.spd
        txt.typeface = Ui.bold
        txt.textSize = headH * 0.56f
        txt.color = if (sp == null) p.stale else p.ink
        c.drawText(Fmt.int(sp), rb.centerX(), rb.top + headH * 0.62f, txt)
        txt.typeface = Ui.medium; txt.textSize = 14 * u; txt.color = p.ink3
        c.drawText("km/h", rb.centerX(), rb.bottom - 10 * u, txt)
        txt.textAlign = Paint.Align.LEFT

        rc.set(0f, 0f, side, headH)
        revBar(c, rc, s)

        // Right: status lights over the battery meter
        tmp2.set(rb.right + g, 0f, w, headH)
        card(c, tmp2, 16 * u)
        statusLights(c, tmp2.left + 14 * u, tmp2.right - 14 * u, tmp2.top + 26 * u, s)
        battR.set(tmp2.left, tmp2.top + 34 * u, tmp2.right, tmp2.bottom)
        meter(c, battR, Meter("BATTERY", s.batteryV, Fmt.one(s.batteryV), "V", 11.0, 15.0, spark = 11, level = level(11, s.batteryV, s)), bare = true)

        // 15 meters in three columns
        val top = headH + g
        val bottom = h - stripH - g
        val cols = 3
        val rows = 5
        val cw = (w - (cols - 1) * g) / cols
        val ch = (bottom - top - (rows - 1) * g) / rows
        val avg = s.tripAvgKml
        val kml = t?.kml
        val ect = s.ect
        val fx = t?.fx
        val meters = listOf(
            // Engine
            Meter("THROTTLE", s.thr, Fmt.int(s.thr), "%", 0.0, 100.0, spark = 1),
            Meter("ENGINE LOAD", s.lod, Fmt.int(s.lod), "%", 0.0, 100.0, spark = 2, level = if ((s.lod ?: 0.0) >= 90) 1 else 0),
            Meter("MANIFOLD", s.map, Fmt.int(s.map), "kPa", 20.0, 105.0, spark = 3),
            Meter("INTAKE AIR", s.iat, Fmt.celsius(s.iat), "°C", 0.0, 70.0, spark = 7, level = level(7, s.iat, s)),
            Meter("FUEL TRIM", s.trimTotal, Fmt.signedOne(s.trimTotal), "%", -20.0, 20.0, center = true, spark = 8, level = level(8, s.trimTotal, s)),
            // Economy and motion
            Meter("ECONOMY", if (t?.cut == true) 30.0 else kml, if (t?.cut == true) "CUT" else Fmt.one(kml), "km/L", 0.0, 30.0, spark = 4, marker = avg,
                color = if (t?.cut == true || (kml != null && avg != null && kml >= avg)) p.good else null),
            Meter("FUEL FLOW", t?.lph, Fmt.one(t?.lph), "L/h", 0.0, 6.0, spark = 5),
            Meter("TRIP AVERAGE", avg, Fmt.one(avg), "km/L", 0.0, 30.0),
            Meter("ACCELERATION", fx, if (fx == null) Fmt.DASH else String.format(java.util.Locale.US, "%+.2f", fx).replace("-", Fmt.MINUS), "g", -0.6, 0.6, center = true,
                level = if (fx != null && abs(fx) >= 0.5) 2 else if (fx != null && abs(fx) >= 0.35) 1 else 0),
            Meter("GRADE", t?.grade, Fmt.grade(t?.grade), "", -10.0, 10.0, center = true, spark = 9),
            // Heat
            Meter("COOLANT", ect, Fmt.celsius(ect), "°C", 40.0, 120.0, spark = 6, level = level(6, ect, s), marker = m.fanPeak,
                color = if (ect != null && ect < 60) p.info else null),
            Meter("BRAKE HEAT", t?.brakeIdx, Fmt.int(t?.brakeIdx), "", 0.0, 100.0, spark = 10, level = level(10, t?.brakeIdx, s)),
            Meter("CLUTCH HEAT", t?.clutchKj, Fmt.int(t?.clutchKj), "kJ", 0.0, 200.0),
            acVentMeter(s),
            // last row of the heat column: two half-width meters
            Meter("OUTSIDE", t?.ambC, Fmt.celsius(t?.ambC), "°C", 0.0, 50.0),
            Meter("CABIN", t?.cabinC, Fmt.celsius(t?.cabinC), "°C", 0.0, 50.0)
        )
        for ((i, mt) in meters.withIndex()) {
            val half = i >= cols * rows - 1
            val col = if (half) cols - 1 else i / rows
            val row = if (half) rows - 1 else i % rows
            var l = col * (cw + g)
            val tp = top + row * (ch + g)
            val wd = if (half) (cw - g) / 2 else cw
            if (half && i == meters.size - 1) l += wd + g
            ra.set(l, tp, l + wd, tp + ch)
            meter(c, ra, mt)
        }

        // Trip strip
        val tr = s.app.trip
        val left = if (t?.tripKm == null) "TRIP  --" else buildString {
            append(Fmt.money(t.tripRs)).append("  ·  ").append(Fmt.km(t.tripKm)).append(" km  ·  ")
            t.tripL?.let { append(String.format(java.util.Locale.US, "%.2f L", it)).append("  ·  ") }
            append(Fmt.clock(tr.tripSeconds))
            t.idleS?.let { append("  ·  idle ").append(Fmt.duration(it)) }
            t.cutKm?.takeIf { it >= 0.05 }?.let { append("  ·  zero fuel ").append(Fmt.one(it)).append(" km") }
        }
        ra.set(0f, h - stripH, w, h)
        strip(c, ra, left, if (left.contains("--")) p.ink3 else p.ink, null, m.oled, true)
    }

    /**
     * Air from the AC vent: blue when properly cold, amber when the AC is cooling (vent clearly
     * below cabin) but the air stays warmer than the "AC weak" limit.
     */
    private fun acVentMeter(s: Snapshot): Meter {
        val p = Theme.p
        val v = s.t?.ventC
        val cabin = s.t?.cabinC
        val ventMax = s.cfgThr("ac_vent_max") ?: 14.0
        val weak = v != null && cabin != null && v < cabin - 2 && v > ventMax
        return Meter("AC VENT", v, Fmt.celsius(v), "°C", 0.0, 40.0, level = if (weak) 1 else 0,
            color = if (v != null && v <= ventMax) p.info else null)
    }

    /** Rev bar: 36 segments up to the next 1,000 above redline, amber from 80 % of redline, red past it. */
    private fun revBar(c: Canvas, r: RectF, s: Snapshot) {
        val p = Theme.p
        card(c, r, 16 * u)
        val pad = 14 * u
        val red = redline(s)
        val maxR = (ceil((red + 500) / 1000) * 1000).coerceAtLeast(7000.0)
        val rpm = s.rpm
        val alert = alertOn(s)
        // Top line: label, status lights, value
        val line = r.top + pad + 12 * u
        label(c, "RPM", r.left + pad, line)
        txt.typeface = Ui.bold
        txt.textSize = min(30 * u, r.height() * 0.30f)
        txt.textAlign = Paint.Align.RIGHT
        txt.color = if (rpm == null) p.stale else if (alert || rpm >= red) p.critText else p.ink
        val valueBase = r.top + pad + txt.textSize * 0.80f
        c.drawText(Fmt.rpm(rpm), r.right - pad, valueBase, txt)
        txt.textAlign = Paint.Align.LEFT
        // Segments
        val n = 24
        val gap = 3 * u
        val segTop = valueBase + 10 * u
        val segBottom = r.bottom - pad - 16 * u
        val segW = (r.width() - 2 * pad - (n - 1) * gap) / n
        val lit = if (rpm == null) 0 else ceil(rpm / maxR * n).toInt().coerceIn(0, n)
        for (k in 0 until n) {
            val v = (k + 1) * maxR / n
            val zone = when {
                v > red -> p.crit
                v > red * 0.8 -> p.warn
                else -> if (alert) p.crit else p.accent
            }
            fill.color = if (k < lit) zone else p.line
            val x = r.left + pad + k * (segW + gap)
            tmp.set(x, segTop, x + segW, segBottom)
            c.drawRoundRect(tmp, 2 * u, 2 * u, fill)
        }
        // Scale 0..max in thousands
        txt.typeface = Ui.medium; txt.textSize = 12 * u; txt.textAlign = Paint.Align.CENTER
        val steps = (maxR / 1000).toInt()
        for (k in 0..steps) {
            val x = r.left + pad + (r.width() - 2 * pad) * k / steps
            txt.color = if (k * 1000 > red) p.critText else p.ink3
            c.drawText(k.toString(), x.coerceIn(r.left + pad + 4 * u, r.right - pad - 4 * u), r.bottom - pad + 2 * u, txt)
        }
        txt.textAlign = Paint.Align.LEFT
    }

    /** ESP32 · OBD · IMU · REC lights (and DEMO) inside the header; tapping them opens Diagnostics. */
    private fun statusLights(c: Canvas, l: Float, r: Float, base: Float, s: Snapshot) {
        val p = Theme.p
        val items = ArrayList<Pair<String, Int>>()
        if (s.demo) items += "DEMO ✕" to p.info
        items += "ESP32" to when {
            s.espConnected -> p.good
            s.link == LinkState.OPEN || s.espEverSeen -> p.crit
            else -> p.stale
        }
        items += (if (s.obdConnected && s.obdHz != null) "OBD ${Fmt.one(s.obdHz)}" else "OBD") to when {
            !s.espConnected -> p.stale
            !s.obdConnected -> p.crit
            (s.obdHz ?: 0.0) < 3.0 -> p.warn
            else -> p.good
        }
        items += "IMU" to when (s.imuState) {
            com.copilot.amaze.core.CarState.IMU_OK -> p.good
            com.copilot.amaze.core.CarState.IMU_LOST -> p.crit
            else -> p.stale
        }
        items += (if (s.app.phoneLive) "PHONE LIVE" else "PHONE") to when {
            s.app.phoneLive || s.app.phoneConnected > 0 -> p.good
            s.app.phonePaired > 0 -> p.warn
            else -> p.stale
        }
        items += "REC" to if (s.recording) p.crit else p.stale
        txt.typeface = Ui.medium; txt.textSize = 13 * u; txt.textAlign = Paint.Align.LEFT
        var total = 0f
        for ((name, _) in items) total += 12 * u + txt.measureText(name) + 14 * u
        var x = max(l, r - total)
        statusR.set(x - 8 * u, base - 22 * u, r + 8 * u, base + 10 * u)
        statusDemo = s.demo
        for ((name, col) in items) {
            fill.color = col
            c.drawCircle(x + 4 * u, base - 4.5f * u, 4 * u, fill)
            txt.color = if (name.startsWith("DEMO")) p.info else p.ink2
            c.drawText(name, x + 12 * u, base, txt)
            x += 12 * u + txt.measureText(name) + 14 * u
        }
    }

    /** One bar meter: name and value on top, a bar with its last-minute range and an optional marker. */
    private fun meter(c: Canvas, r: RectF, mt: Meter, bare: Boolean = false) {
        val p = Theme.p
        if (!bare) card(c, r, 14 * u)
        val pad = 12 * u
        val stale = mt.value == null
        val col = when {
            stale -> p.stale
            mt.level >= 2 -> p.crit
            mt.level == 1 -> p.warn
            else -> mt.color ?: p.accent
        }
        // Bar geometry first, so text fits above it
        val barH = max(6 * u, min(11 * u, r.height() * 0.13f))
        val barTop = r.bottom - pad - barH
        // Name (left) and value + unit (right) on one line
        val textBottom = barTop - max(5 * u, r.height() * 0.08f)
        txt.typeface = Ui.medium
        txt.textSize = min(14 * u, r.height() * 0.20f)
        txt.letterSpacing = 0.07f
        txt.color = p.ink3
        txt.textAlign = Paint.Align.LEFT
        val nameBase = min(r.top + pad + txt.textSize * 0.8f, textBottom)
        c.drawText(mt.name, r.left + pad, nameBase, txt)
        val nameW = txt.measureText(mt.name)
        txt.letterSpacing = 0f
        txt.typeface = Ui.medium
        txt.textSize = min(14 * u, r.height() * 0.20f)
        val unitW = if (mt.unit.isNotEmpty()) txt.measureText(mt.unit) + 4 * u else 0f
        txt.textAlign = Paint.Align.RIGHT
        if (mt.unit.isNotEmpty()) {
            txt.color = p.ink3
            c.drawText(mt.unit, r.right - pad, textBottom, txt)
        }
        txt.typeface = Ui.bold
        val avail = r.width() - 2 * pad - unitW - nameW - 10 * u
        val big = min(34 * u, (textBottom - r.top - pad) * 1.05f)
        Ui.fit(txt, mt.text, max(avail, r.width() * 0.25f), big)
        txt.color = if (stale) p.stale else when {
            mt.level >= 2 -> p.critText
            mt.level == 1 -> p.warnText
            else -> mt.color ?: p.ink
        }
        c.drawText(mt.text, r.right - pad - unitW, textBottom, txt)
        txt.textAlign = Paint.Align.LEFT

        // Bar
        val l = r.left + pad
        val bw = r.width() - 2 * pad
        fun x(v: Double) = l + (((v - mt.lo) / (mt.hi - mt.lo)).coerceIn(0.0, 1.0) * bw).toFloat()
        tmp.set(l, barTop, l + bw, barTop + barH)
        fill.color = p.line
        c.drawRoundRect(tmp, barH / 2, barH / 2, fill)
        // Last minute's range, as a soft band behind the value
        if (mt.spark >= 0) {
            val sp = sparks[mt.spark]
            var lo = Float.NaN
            var hi = Float.NaN
            for (k in 0 until sp.count) {
                val v = sp[k]
                if (v.isNaN()) continue
                if (lo.isNaN() || v < lo) lo = v
                if (hi.isNaN() || v > hi) hi = v
            }
            if (!lo.isNaN() && hi - lo > 1e-3) {
                fill.color = p.lineStrong
                tmp.set(x(lo.toDouble()), barTop, max(x(hi.toDouble()), x(lo.toDouble()) + 2 * u), barTop + barH)
                c.drawRoundRect(tmp, barH / 2, barH / 2, fill)
            }
        }
        val v = mt.value
        if (v != null) {
            fill.color = col
            if (mt.center) {
                val z = x(0.0)
                val e = x(v)
                tmp.set(min(z, e), barTop, max(max(z, e), min(z, e) + 3 * u), barTop + barH)
                c.drawRoundRect(tmp, barH / 2, barH / 2, fill)
                fill.color = p.ink3
                c.drawRect(z - 1 * u, barTop - 3 * u, z + 1 * u, barTop + barH + 3 * u, fill)
            } else {
                tmp.set(l, barTop, max(x(v), l + barH), barTop + barH)
                c.drawRoundRect(tmp, barH / 2, barH / 2, fill)
            }
        }
        mt.marker?.let {
            fill.color = p.ink
            val mx = x(it)
            c.drawRect(mx - 1.25f * u, barTop - 4 * u, mx + 1.25f * u, barTop + barH + 4 * u, fill)
        }
    }

    // ---- A · Cockpit: gear and coolant | rev dial with speed | focus, grade, battery

    private fun drawCockpit(c: Canvas, m: Model, s: Snapshot) {
        val p = Theme.p
        val g = 14 * u
        val w = width.toFloat()
        val h = height.toFloat()
        val bh = 80 * u
        val mainH = h - bh - g
        val leftW = (w - 2 * g) * 0.22f
        val rightW = (w - 2 * g) * 0.32f
        val dialW = w - 2 * g - leftW - rightW
        val alert = alertOn(s)

        gearR.set(0f, 0f, leftW, mainH * 0.56f)
        card(c, gearR)
        drawGear(c, m)
        ra.set(0f, gearR.bottom + g, leftW, mainH)
        coolantMini(c, ra, m)

        rb.set(leftW + g, 0f, leftW + g + dialW, mainH)
        revDial(c, rb, s, alert)

        val tileH = max(96 * u, mainH * 0.27f)
        focusR.set(rb.right + g, 0f, w, mainH - tileH - g)
        card(c, focusR)
        m.focus?.let { drawFocus(c, it.copy(speed = null, heroSize = min(it.heroSize, 56f))) }
        val tw = (focusR.width() - g) / 2
        rc.set(focusR.left, mainH - tileH, focusR.left + tw, mainH)
        miniTile(c, rc, "GRADE", m.grade, "", m.gradeColor)
        rc.set(focusR.left + tw + g, mainH - tileH, w, mainH)
        miniTile(c, rc, "BATTERY", m.batt, "V", m.battColor)

        ra.set(0f, h - bh, w, h)
        strip(c, ra, m.trip, if (m.trip.contains("--")) p.ink3 else p.ink, obdText(s), m.oled, true)
    }

    private fun coolantMini(c: Canvas, r: RectF, m: Model) {
        val p = Theme.p
        card(c, r)
        val pad = 16 * u
        val lb = r.top + pad + 11 * u
        label(c, "COOLANT", r.left + pad, lb)
        txt.typeface = Ui.medium; txt.textSize = 15 * u; txt.color = m.ectStateColor; txt.textAlign = Paint.Align.RIGHT
        c.drawText(m.ectState, r.right - pad, lb, txt)
        txt.textAlign = Paint.Align.LEFT
        val top = lb + 14 * u
        val radius = min(r.width() * 0.30f, (r.bottom - pad - top) * 0.55f)
        if (radius < 16 * u) return
        val cx = r.centerX()
        val cy = top + radius + 9 * u
        val frac = m.ect?.let { ((it.coerceIn(40.0, 120.0) - 40) / 80).toFloat() }
        arc(c, cx, cy, radius, 12 * u, 150f, 240f, frac, zoneColor(m.ect))
        txt.textAlign = Paint.Align.CENTER
        txt.typeface = Ui.bold
        txt.textSize = min(34 * u, radius * 0.62f)
        txt.color = m.ectColor
        c.drawText(m.ectText, cx, centerBase(cy), txt)
        txt.typeface = Ui.medium; txt.textSize = 14 * u; txt.color = p.ink3
        c.drawText("°C", cx, cy + radius * 0.72f, txt)
        txt.textAlign = Paint.Align.LEFT
    }

    private fun revDial(c: Canvas, r: RectF, s: Snapshot, alert: Boolean) {
        val p = Theme.p
        card(c, r)
        val pad = 20 * u
        label(c, "RPM ×1000", r.left + pad, r.top + pad + 11 * u)
        val red = redline(s)
        val n = max(7, ceil((red + 1000) / 1000).toInt())
        val maxR = n * 1000.0
        val sw = 20 * u
        val radius = min(r.width(), r.height()) * 0.40f
        val cx = r.centerX()
        val cy = r.centerY() + radius * 0.06f
        fun ang(v: Double) = 135f + (v.coerceIn(0.0, maxR) / maxR * 270).toFloat()
        val rpm = s.rpm
        val col = if (alert || (rpm != null && rpm >= red)) p.crit else p.accent
        arc(c, cx, cy, radius, sw, 135f, 270f, rpm?.let { (it / maxR).toFloat() }, col)
        // Redline band just outside the track
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeWidth = 5 * u
        stroke.color = p.crit
        tmp.set(cx - radius, cy - radius, cx + radius, cy + radius)
        tmp.inset(-(sw / 2 + 7 * u), -(sw / 2 + 7 * u))
        c.drawArc(tmp, ang(red), 405f - ang(red), false, stroke)
        // Ticks and numbers every 1000 rpm
        txt.typeface = Ui.medium
        txt.textSize = 15 * u
        txt.textAlign = Paint.Align.CENTER
        val r1 = radius - sw / 2 - 6 * u
        val r2 = r1 - 10 * u
        val r3 = r2 - 14 * u
        for (k in 0..n) {
            val a = Math.toRadians(ang(k * 1000.0).toDouble())
            val ca = cos(a).toFloat()
            val sa = sin(a).toFloat()
            val hot = k * 1000.0 >= red
            stroke.strokeWidth = 2 * u
            stroke.color = if (hot) p.crit else p.lineStrong
            c.drawLine(cx + ca * r1, cy + sa * r1, cx + ca * r2, cy + sa * r2, stroke)
            txt.color = if (hot) p.critText else p.ink3
            c.drawText(k.toString(), cx + ca * r3, centerBase(cy + sa * r3), txt)
        }
        // Speed in the middle, rpm in the gap at the bottom
        val sp = s.t?.spd
        txt.typeface = Ui.bold
        txt.textSize = min(96 * u, radius * 0.58f)
        txt.color = if (sp == null) p.stale else p.ink
        val sb = centerBase(cy) - 8 * u
        c.drawText(Fmt.int(sp), cx, sb, txt)
        txt.typeface = Ui.medium; txt.textSize = 18 * u; txt.color = p.ink3
        c.drawText("km/h", cx, sb + 28 * u, txt)
        txt.typeface = Ui.regular; txt.textSize = 18 * u
        txt.color = if (rpm == null) p.stale else if (alert || rpm >= red) p.critText else p.ink2
        c.drawText("${Fmt.rpm(rpm)} rpm", cx, cy + radius * 0.82f, txt)
        txt.textAlign = Paint.Align.LEFT
    }

    // ---- B · Instrument cluster: gear and speed | 12 live tiles with one-minute trends

    private fun drawCluster(c: Canvas, m: Model, s: Snapshot) {
        val p = Theme.p
        val g = 14 * u
        val w = width.toFloat()
        val h = height.toFloat()
        val bh = 80 * u
        val mainH = h - bh - g
        val leftW = (w - g) * 0.20f

        gearR.set(0f, 0f, leftW, (mainH - g) / 2)
        card(c, gearR)
        drawGear(c, m)
        ra.set(0f, gearR.bottom + g, leftW, mainH)
        speedCard(c, ra, s)

        val gap = 10 * u
        val gx = leftW + g
        val tw = (w - gx - 3 * gap) / 4
        val th = (mainH - 2 * gap) / 3
        val vals = clusterValues(s)
        for (i in sigs.indices) {
            val col = i % 4
            val row = i / 4
            rb.set(gx + col * (tw + gap), row * (th + gap), gx + col * (tw + gap) + tw, row * (th + gap) + th)
            sparkTile(c, rb, sigs[i], vals[i], sparks[i], level(i, vals[i], s))
        }

        val t = s.t
        val left = buildString {
            append(m.trip)
            if (t?.tripKm != null) {
                append("  ·  avg ${m.avg}")
                t.idleS?.let { append("  ·  idle ${Fmt.duration(it)}") }
            }
        }
        ra.set(0f, h - bh, w, h)
        strip(c, ra, left, if (m.trip.contains("--")) p.ink3 else p.ink, obdText(s), m.oled, true)
    }

    // ---- B · Sport: gear and speed | G-ball with a short trail | smoothness and peak g

    /** The last few seconds of the G-ball dot, for its fading trail. */
    private val trailX = FloatArray(40)
    private val trailY = FloatArray(40)
    private val trailT = LongArray(40)
    private var trailHead = 0
    private var trailCount = 0

    private fun trail(s: Snapshot) {
        val gl = s.app.trip.gLong ?: return
        val last = (trailHead - 1 + trailX.size) % trailX.size
        if (trailCount > 0 && s.now - trailT[last] < 90) return
        trailX[trailHead] = (s.app.trip.gLat ?: 0.0).toFloat()
        trailY[trailHead] = gl.toFloat()
        trailT[trailHead] = s.now
        trailHead = (trailHead + 1) % trailX.size
        if (trailCount < trailX.size) trailCount++
    }

    private fun gColor(g: Double): Int {
        val p = Theme.p
        return when {
            g < 0.25 -> p.good
            g < 0.45 -> p.warn
            else -> p.crit
        }
    }

    private fun smoothColor(v: Int?): Int {
        val p = Theme.p
        return when {
            v == null -> p.stale
            v >= 80 -> p.good
            v >= 60 -> p.warnText
            else -> p.critText
        }
    }

    private fun drawSport(c: Canvas, m: Model, s: Snapshot) {
        val p = Theme.p
        val g = 14 * u
        val w = width.toFloat()
        val h = height.toFloat()
        val bh = 80 * u
        val mainH = h - bh - g
        val leftW = (w - 2 * g) * 0.22f
        val rightW = (w - 2 * g) * 0.30f
        val tr = s.app.trip

        gearR.set(0f, 0f, leftW, (mainH - g) / 2)
        card(c, gearR)
        drawGear(c, m)
        ra.set(0f, gearR.bottom + g, leftW, mainH)
        speedCard(c, ra, s)

        rb.set(leftW + g, 0f, w - rightW - g, mainH)
        gBall(c, rb, s)

        // Smoothness this trip
        val rx = w - rightW
        val gap = 10 * u
        val tileH = min(84 * u, (mainH - 2 * gap) * 0.2f)
        rc.set(rx, 0f, w, mainH - 3 * (tileH + gap))
        card(c, rc)
        val pad = 18 * u
        label(c, "SMOOTHNESS", rc.left + pad, rc.top + pad + 11 * u)
        val sm = tr.smooth
        val big = sm?.toString() ?: Fmt.DASH
        txt.typeface = Ui.bold
        txt.textAlign = Paint.Align.LEFT
        Ui.fit(txt, big, rc.width() - 2 * pad, min(84 * u, rc.height() * 0.42f))
        txt.color = smoothColor(sm)
        val base = rc.centerY() + txt.textSize * 0.40f
        c.drawText(big, rc.left + pad, base, txt)
        val bw = txt.measureText(big)
        txt.typeface = Ui.medium; txt.textSize = 17 * u; txt.color = p.ink3
        if (sm != null) c.drawText("of 100", rc.left + pad + bw + 10 * u, base, txt)
        val hint = when {
            tr.gLong == null && s.t != null -> "Motion sensor not reporting"
            sm == null -> "Shows after a few minutes of driving"
            else -> "This trip, gentle driving scores high"
        }
        txt.typeface = Ui.regular; txt.textSize = 15 * u; txt.color = p.ink3
        c.drawText(ellip(hint, rc.width() - 2 * pad), rc.left + pad, rc.bottom - pad, txt)

        val tiles = listOf(
            "PEAK BRAKING" to tr.peakBrakeG,
            "PEAK CORNERING" to tr.peakCornerG,
            "PEAK ACCEL" to tr.peakAccelG
        )
        tiles.forEachIndexed { i, (name, v) ->
            val top = rc.bottom + gap + i * (tileH + gap)
            ra.set(rx, top, w, top + tileH)
            miniTile(c, ra, name, Fmt.two(v), "g", if (v == null) p.stale else gColor(v))
        }

        ra.set(0f, h - bh, w, h)
        strip(c, ra, m.trip, if (m.trip.contains("--")) p.ink3 else p.ink, obdText(s), m.oled, true)
    }

    /** Rings at 0.25, 0.5 and 0.75 g; braking moves the dot up, a right turn moves it left. */
    private fun gBall(c: Canvas, r: RectF, s: Snapshot) {
        val p = Theme.p
        card(c, r)
        val pad = 18 * u
        val tr = s.app.trip
        val gl = tr.gLong
        val gs = tr.gLat
        label(c, "G-FORCE", r.left + pad, r.top + pad + 11 * u)
        val total = gl?.let { sqrt(it * it + (gs ?: 0.0) * (gs ?: 0.0)) }
        txt.typeface = Ui.bold; txt.textSize = 26 * u; txt.textAlign = Paint.Align.RIGHT
        txt.color = if (total == null) p.stale else p.ink
        c.drawText(if (total == null) Fmt.DASH else "${Fmt.two(total)} g", r.right - pad, r.top + pad + 20 * u, txt)
        txt.textAlign = Paint.Align.LEFT

        val note = when {
            gl == null -> if (s.t != null) "Motion sensor not reporting" else null
            gs == null -> "Sideways g needs the new ESP32 firmware"
            else -> null
        }
        val top = r.top + pad + 34 * u
        val bottom = r.bottom - pad - if (note != null) 26 * u else 4 * u
        val cx = r.centerX()
        val cy = (top + bottom) / 2
        val rad = max(20 * u, min(r.width() / 2 - pad, (bottom - top) / 2))
        val scale = (rad / G_MAX).toFloat()

        // Rings and crosshair
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeWidth = max(1f, 1.2f * u)
        stroke.color = p.line
        c.drawLine(cx - rad, cy, cx + rad, cy, stroke)
        c.drawLine(cx, cy - rad, cx, cy + rad, stroke)
        for (ring in listOf(0.25, 0.5, 0.75)) {
            stroke.color = if (ring == 0.5) p.lineStrong else p.line
            c.drawCircle(cx, cy, (ring * scale).toFloat(), stroke)
        }
        txt.typeface = Ui.medium; txt.textSize = 12 * u; txt.color = p.ink3; txt.textAlign = Paint.Align.LEFT
        c.drawText("0.5", cx + (0.5 * scale).toFloat() + 4 * u, cy - 4 * u, txt)
        txt.textAlign = Paint.Align.CENTER
        c.drawText("BRAKE", cx, cy - rad - 6 * u, txt)
        c.drawText("ACCEL", cx, cy + rad + 16 * u, txt)
        txt.textAlign = Paint.Align.LEFT

        fun px(lat: Float) = cx + lat.coerceIn(-1.2f, 1.2f) * scale
        fun py(long: Float) = cy + long.coerceIn(-1.2f, 1.2f) * scale
        val lim = rad + 6 * u

        // Fading trail, oldest first
        val now = s.now
        for (i in 0 until trailCount) {
            val k = (trailHead - trailCount + i + trailX.size * 2) % trailX.size
            val age = now - trailT[k]
            if (age > TRAIL_MS || age < 0) continue
            val a = 1f - age.toFloat() / TRAIL_MS
            val x = px(trailX[k]).coerceIn(cx - lim, cx + lim)
            val y = py(trailY[k]).coerceIn(cy - lim, cy + lim)
            fill.color = p.accent
            fill.alpha = (a * 90).toInt()
            c.drawCircle(x, y, (4 + 4 * a) * u, fill)
        }
        fill.alpha = 255

        // The dot
        if (gl != null) {
            val x = px((gs ?: 0.0).toFloat()).coerceIn(cx - lim, cx + lim)
            val y = py(gl.toFloat()).coerceIn(cy - lim, cy + lim)
            fill.color = gColor(total ?: 0.0)
            c.drawCircle(x, y, 14 * u, fill)
            stroke.color = p.surface; stroke.strokeWidth = 3 * u
            c.drawCircle(x, y, 14 * u, stroke)
        }

        if (note != null) {
            txt.typeface = Ui.regular; txt.textSize = 15 * u; txt.color = p.ink3; txt.textAlign = Paint.Align.CENTER
            c.drawText(ellip(note, r.width() - 2 * pad), cx, r.bottom - pad, txt)
            txt.textAlign = Paint.Align.LEFT
        }
    }

    // ------------------------------------------------------------------ trip report

    private val reportR = RectF()

    private fun reportWhen(ms: Long): String {
        val pattern = if (android.text.format.DateFormat.is24HourFormat(context)) "EEE d MMM, HH:mm" else "EEE d MMM, h:mm a"
        return java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(java.util.Date(ms))
    }

    /** The trip report card over the whole Drive screen; any tap closes it. */
    private fun drawReport(c: Canvas, rep: TripReport) {
        val p = Theme.p
        val row = rep.row
        val w = width.toFloat()
        val h = height.toFloat()
        fill.color = p.scrim
        c.drawRect(0f, 0f, w, h, fill)
        val cw = min(w - 32 * u, 680 * u)
        val ch = min(h - 32 * u, 420 * u)
        reportR.set(w / 2 - cw / 2, h / 2 - ch / 2, w / 2 + cw / 2, h / 2 + ch / 2)
        card(c, reportR, 24 * u)
        val pad = 24 * u
        val l = reportR.left + pad
        val r = reportR.right - pad

        // Header: grade badge, title, date
        val badge = 30 * u
        val bcx = l + badge
        val bcy = reportR.top + pad + badge
        fill.color = when (rep.grade) {
            "A", "B" -> p.good
            "C", "D" -> p.warn
            else -> p.crit
        }
        c.drawCircle(bcx, bcy, badge, fill)
        txt.typeface = Ui.bold; txt.textSize = 32 * u; txt.color = p.onAccent; txt.textAlign = Paint.Align.CENTER
        c.drawText(rep.grade, bcx, centerBase(bcy), txt)
        txt.textAlign = Paint.Align.LEFT
        val tx = bcx + badge + 16 * u
        txt.typeface = Ui.bold; txt.textSize = 26 * u; txt.color = p.ink
        c.drawText(if (rep.finished) "Last trip" else "Trip report", tx, bcy - 4 * u, txt)
        txt.typeface = Ui.regular; txt.textSize = 16 * u; txt.color = p.ink3
        c.drawText(ellip("${reportWhen(row.startWallMs)}  ·  score ${rep.score}", r - tx - 140 * u), tx, bcy + 20 * u, txt)
        txt.textAlign = Paint.Align.RIGHT
        c.drawText("Tap to close", r, bcy - 4 * u, txt)
        txt.textAlign = Paint.Align.LEFT

        // Big numbers: cost, distance, time
        var y = bcy + badge + 22 * u
        val colW = (r - l) / 3
        val bigs = listOf(
            "COST" to Fmt.money(row.rupees),
            "DISTANCE" to "${Fmt.km(row.km)} km",
            "TIME" to Fmt.duration(row.durationS)
        )
        bigs.forEachIndexed { i, (name, value) ->
            val x = l + i * colW
            label(c, name, x, y + 11 * u)
            txt.typeface = Ui.bold; txt.textAlign = Paint.Align.LEFT
            Ui.fit(txt, value, colW - 12 * u, 36 * u)
            txt.color = p.ink
            c.drawText(value, x, y + 22 * u + txt.textSize * 0.76f, txt)
        }
        y += 22 * u + 36 * u + 18 * u

        // Details in two columns
        val kml = row.kml
        val usual = rep.usualKml
        val vsUsual = if (kml != null && usual != null && usual > 0.5) {
            val d = ((kml / usual - 1) * 100).roundToIntSafe()
            when {
                d >= 2 -> "  ($d% better than usual)"
                d <= -2 -> "  (${-d}% below usual)"
                else -> "  (about usual)"
            }
        } else ""
        val idleCost = if (row.idleLitres > 0 && row.km > 0 && row.litres > 0) " · ${Fmt.moneySmall(row.idleLitres * row.rupees / row.litres)}" else ""
        val items = listOf(
            Triple("Mileage", "${Fmt.one(kml)} km/L$vsUsual", if (vsUsual.contains("below")) p.warnText else p.ink),
            Triple("Smoothness", row.smooth?.let { "$it of 100" } ?: Fmt.DASH, smoothColor(row.smooth)),
            Triple("Idling", "${Fmt.duration(row.idleS)}$idleCost", p.ink),
            Triple("Harsh starts / stops", "${row.harshAccel} / ${row.harshBrake}",
                if (row.harshAccel + row.harshBrake > 0) p.warnText else p.ink),
            Triple("On zero fuel", "${Fmt.int(row.cutPct)}%", p.ink),
            Triple("Lugging", row.lugging.toString(), if (row.lugging > 0) p.warnText else p.ink),
            Triple("Peak braking", row.peakBrakeG?.let { "${Fmt.two(it)} g" } ?: Fmt.DASH, row.peakBrakeG?.let { gColor(it) } ?: p.stale),
            Triple("Peak cornering", row.peakCornerG?.let { "${Fmt.two(it)} g" } ?: Fmt.DASH, row.peakCornerG?.let { gColor(it) } ?: p.stale)
        )
        val gapX = 28 * u
        val half = (r - l - gapX) / 2
        val rows = (items.size + 1) / 2
        val rowH = min(40 * u, (reportR.bottom - pad - y) / rows)
        if (rowH < 18 * u) return
        items.forEachIndexed { i, (name, value, color) ->
            val x0 = l + (i % 2) * (half + gapX)
            val yy = y + (i / 2) * rowH
            stroke.strokeWidth = max(1f, 1 * u); stroke.color = p.line
            c.drawLine(x0, yy, x0 + half, yy, stroke)
            val cy = yy + rowH / 2
            txt.typeface = Ui.regular; txt.textSize = 16 * u; txt.color = p.ink2; txt.textAlign = Paint.Align.LEFT
            val nameText = ellip(name, half * 0.55f)
            c.drawText(nameText, x0, centerBase(cy), txt)
            val nw = txt.measureText(nameText)
            txt.typeface = Ui.bold; txt.textSize = 17 * u; txt.textAlign = Paint.Align.RIGHT
            txt.color = if (value.startsWith(Fmt.DASH)) p.stale else color
            c.drawText(ellip(value, half - nw - 12 * u), x0 + half, centerBase(cy), txt)
            txt.textAlign = Paint.Align.LEFT
        }
    }

    private fun Double.roundToIntSafe(): Int = if (isNaN() || isInfinite()) 0 else Math.round(this).toInt()

    private fun speedCard(c: Canvas, r: RectF, s: Snapshot) {
        val p = Theme.p
        card(c, r)
        val pad = 18 * u
        label(c, "SPEED", r.left + pad, r.top + pad + 11 * u)
        val sp = s.t?.spd
        txt.textAlign = Paint.Align.CENTER
        txt.typeface = Ui.bold
        Ui.fit(txt, Fmt.int(sp), r.width() - 2 * pad, min(80 * u, r.height() * 0.42f))
        txt.color = if (sp == null) p.stale else p.ink
        val base = r.centerY() + txt.textSize * 0.36f
        c.drawText(Fmt.int(sp), r.centerX(), base, txt)
        txt.typeface = Ui.medium; txt.textSize = 15 * u; txt.color = p.ink3
        c.drawText("km/h", r.centerX(), base + 22 * u, txt)
        txt.textAlign = Paint.Align.LEFT
    }

    private fun sparkTile(c: Canvas, r: RectF, sig: Sig, x: Double?, sp: Spark, lvl: Int) {
        val p = Theme.p
        cardFill(c, r, 14 * u, when (lvl) { 2 -> p.critTint; 1 -> p.warnTint; else -> p.surface })
        val pad = 12 * u
        txt.typeface = Ui.medium; txt.textSize = 13 * u; txt.letterSpacing = 0.08f
        txt.color = when (lvl) { 2 -> p.critText; 1 -> p.warnText; else -> p.ink3 }
        txt.textAlign = Paint.Align.LEFT
        c.drawText(ellip(sig.name, r.width() - 2 * pad), r.left + pad, r.top + pad + 10 * u, txt)
        txt.letterSpacing = 0f
        val value = sig.fmt(x)
        txt.typeface = Ui.medium; txt.textSize = 13 * u
        val unitW = if (sig.unit.isNotEmpty()) txt.measureText(sig.unit) + 4 * u else 0f
        txt.typeface = Ui.bold
        Ui.fit(txt, value, r.width() - 2 * pad - unitW, min(30 * u, r.height() * 0.26f))
        txt.color = when {
            value == Fmt.DASH -> p.stale
            lvl == 2 -> p.critText
            lvl == 1 -> p.warnText
            else -> p.ink
        }
        val vb = r.top + pad + 18 * u + txt.textSize * 0.76f
        c.drawText(value, r.left + pad, vb, txt)
        if (sig.unit.isNotEmpty()) {
            val vw = txt.measureText(value)
            txt.typeface = Ui.medium; txt.textSize = 13 * u; txt.color = p.ink3
            c.drawText(sig.unit, r.left + pad + vw + 4 * u, vb, txt)
        }
        val st = vb + 10 * u
        val sb = r.bottom - pad
        if (sb - st > 8 * u) {
            drawSpark(c, sp, r.left + pad, st, r.right - pad, sb, sig.lo, sig.hi,
                when (lvl) { 2 -> p.crit; 1 -> p.warn; else -> p.accent })
        }
    }

    private fun drawSpark(c: Canvas, sp: Spark, l: Float, t: Float, r: Float, b: Float, lo0: Float, hi0: Float, color: Int) {
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeWidth = max(1f, 1 * u)
        stroke.color = Theme.p.line
        c.drawLine(l, b, r, b, stroke)
        if (sp.count < 2) return
        var lo = lo0
        var hi = hi0
        for (i in 0 until sp.count) {
            val v = sp[i]
            if (!v.isNaN()) { if (v < lo) lo = v; if (v > hi) hi = v }
        }
        val span = max(hi - lo, 0.001f)
        path.reset()
        var pen = false
        for (i in 0 until sp.count) {
            val v = sp[i]
            if (v.isNaN()) { pen = false; continue }
            val x = r - (sp.count - 1 - i).toFloat() / (sp.cap - 1) * (r - l)
            val y = b - (v - lo) / span * (b - t)
            if (pen) path.lineTo(x, y) else path.moveTo(x, y)
            pen = true
        }
        stroke.strokeWidth = 2.5f * u
        stroke.color = color
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeJoin = Paint.Join.ROUND
        c.drawPath(path, stroke)
        stroke.strokeJoin = Paint.Join.MITER
    }

    // ---- C · Calm: big speed and gear | one focus card | one quiet status line

    private fun drawCalm(c: Canvas, m: Model, s: Snapshot) {
        val p = Theme.p
        val g = 16 * u
        val w = width.toFloat()
        val h = height.toFloat()
        val bh = 64 * u
        val mainH = h - bh - g
        val leftW = (w - g) * 0.40f

        // Huge, light speed straight on the background
        val boxH = 104 * u
        val sp = s.t?.spd
        val speedArea = mainH - boxH - g
        txt.textAlign = Paint.Align.CENTER
        txt.typeface = light
        Ui.fit(txt, Fmt.int(sp), leftW - 16 * u, min(180 * u, speedArea * 0.62f))
        txt.color = if (sp == null) p.stale else p.ink
        val base = speedArea * 0.50f + txt.textSize * 0.36f
        c.drawText(Fmt.int(sp), leftW / 2, base, txt)
        txt.typeface = Ui.medium; txt.textSize = 20 * u; txt.color = p.ink3
        c.drawText("km/h", leftW / 2, min(base + 34 * u, speedArea), txt)
        txt.textAlign = Paint.Align.LEFT

        // Gear box: gear, then the shift hint or rpm
        ra.set(0f, mainH - boxH, leftW, mainH)
        card(c, ra)
        val pad = 20 * u
        label(c, "GEAR", ra.left + pad, ra.top + pad + 11 * u)
        txt.typeface = Ui.bold
        txt.textSize = min(56 * u, boxH * 0.52f)
        txt.color = m.gearColor
        c.drawText(m.gear, ra.left + pad, ra.bottom - pad, txt)
        val shift = m.shift
        if (shift != null) {
            txt.typeface = Ui.medium; txt.textSize = 17 * u
            val cw = txt.measureText(shift.first) + 28 * u
            chip(c, shift.first, shift.second, ra.right - pad - cw, ra.centerY(), center = false)
        } else {
            txt.typeface = Ui.regular; txt.textSize = 20 * u; txt.color = if (s.rpm == null) p.stale else p.ink2
            txt.textAlign = Paint.Align.RIGHT
            c.drawText("${Fmt.rpm(s.rpm)} rpm", ra.right - pad, centerBase(ra.centerY()), txt)
            txt.textAlign = Paint.Align.LEFT
        }

        focusR.set(leftW + g, 0f, w, mainH)
        card(c, focusR)
        m.focus?.let { drawFocus(c, it.copy(speed = null)) }

        // One quiet line: anything wrong first, then the basics
        val issues = buildList {
            val e = s.ect
            if (e != null && e >= 103) add("Coolant critical") else if (e != null && e >= 100) add("Coolant hot")
            if (m.battColor == p.critText || m.battColor == p.warnText) add("Battery low")
            if (s.trimTotal?.let { abs(it) >= 15 } == true) add("Fuel trim off")
        }
        val head = if (issues.isEmpty()) "All normal" else issues.joinToString(" · ")
        val line = "$head  ·  Coolant ${m.ectText} °C  ·  Battery ${m.batt} V  ·  ${m.trip}"
        ra.set(0f, h - bh, w, h)
        strip(c, ra, line, if (issues.isEmpty()) p.ink2 else p.warnText, null, m.oled, false)
    }

    // ---- D · Eco coach: economy dial | this trip | driving habits

    private fun drawEco(c: Canvas, m: Model, s: Snapshot) {
        val p = Theme.p
        val g = 14 * u
        val w = width.toFloat()
        val h = height.toFloat()
        val bh = 72 * u
        val hab = 84 * u
        val mainH = h - bh - hab - 2 * g
        val leftW = (w - g) * 0.46f
        val t = s.t
        val tr = s.app.trip
        val f = m.focus

        ra.set(0f, 0f, leftW, mainH)
        card(c, ra)
        val pad = 20 * u
        // Header: gear on the left, speed on the right
        val hb = ra.top + pad + 26 * u
        txt.typeface = Ui.medium; txt.textSize = 15 * u; txt.letterSpacing = 0.08f; txt.color = p.ink3
        txt.textAlign = Paint.Align.LEFT
        c.drawText("GEAR", ra.left + pad, hb, txt)
        val gw = txt.measureText("GEAR")
        txt.letterSpacing = 0f
        txt.typeface = Ui.bold; txt.textSize = 34 * u; txt.color = m.gearColor
        c.drawText(m.gear, ra.left + pad + gw + 10 * u, hb, txt)
        txt.typeface = Ui.medium; txt.textSize = 15 * u; txt.color = p.ink3; txt.textAlign = Paint.Align.RIGHT
        c.drawText("km/h", ra.right - pad, hb, txt)
        val uw = txt.measureText("km/h")
        txt.typeface = Ui.bold; txt.textSize = 34 * u; txt.color = if (t?.spd == null) p.stale else p.ink
        c.drawText(Fmt.int(t?.spd), ra.right - pad - uw - 6 * u, hb, txt)
        txt.textAlign = Paint.Align.LEFT

        val dial = f == null || f.mode == FocusMode.EFFICIENCY || f.mode == FocusMode.CLIMB
        if (!dial && f != null) {
            // Coolant, idle, road ahead and descent keep their own focus panel here
            focusR.set(ra.left, hb + 4 * u, ra.right, ra.bottom)
            drawFocus(c, f.copy(speed = null, heroSize = min(f.heroSize, 56f)))
        } else {
            ecoDial(c, ra, hb, m, s)
        }

        // This trip
        rb.set(leftW + g, 0f, w, mainH)
        card(c, rb)
        var y = rb.top + pad + 11 * u
        label(c, "THIS TRIP", rb.left + pad, y)
        txt.typeface = Ui.bold; txt.textSize = 44 * u
        txt.color = if (t?.tripRs == null) p.stale else p.ink
        y += 8 * u + 44 * u * 0.76f
        c.drawText(Fmt.money(t?.tripRs), rb.left + pad, y, txt)
        y += 28 * u
        txt.typeface = Ui.regular; txt.textSize = 18 * u; txt.color = p.ink2
        val sub = "${Fmt.km(t?.tripKm)} km · ${Fmt.clock(tr.tripSeconds)} · ${Fmt.one(t?.tripL)} L"
        c.drawText(ellip(sub, rb.width() - 2 * pad), rb.left + pad, y, txt)
        val idleCost = if (tr.idleLitres > 0) " · ${Fmt.money(tr.idleLitres * s.price)}" else ""
        val rows = listOf(
            "Average" to "${m.avg} km/L",
            "Cost per km" to Fmt.rupeesPerKm(s.price, s.tripAvgKml),
            "On zero fuel" to "${Fmt.km(t?.cutKm)} km",
            "Idling" to "${Fmt.duration(t?.idleS)}$idleCost",
            "Since fill-up" to "${Fmt.km(tr.kmSinceFill)} km · ${Fmt.one(tr.fuelSinceFillL)} L"
        )
        y += 10 * u
        val rowH = min(34 * u, (rb.bottom - pad - y) / rows.size)
        if (rowH > 18 * u) {
            for ((name, value) in rows) {
                stroke.strokeWidth = max(1f, 1 * u); stroke.color = p.line
                c.drawLine(rb.left + pad, y, rb.right - pad, y, stroke)
                val cy = y + rowH / 2
                txt.typeface = Ui.regular; txt.textSize = 17 * u; txt.color = p.ink2; txt.textAlign = Paint.Align.LEFT
                c.drawText(name, rb.left + pad, centerBase(cy), txt)
                val nw = txt.measureText(name)
                txt.typeface = Ui.bold; txt.textSize = 18 * u; txt.textAlign = Paint.Align.RIGHT
                txt.color = if (value.startsWith(Fmt.DASH) || value.startsWith("${Fmt.RUPEE}${Fmt.DASH}")) p.stale else p.ink
                c.drawText(ellip(value, rb.width() - 2 * pad - nw - 16 * u), rb.right - pad, centerBase(cy), txt)
                txt.textAlign = Paint.Align.LEFT
                y += rowH
            }
        }

        // Habits this trip
        val hy = mainH + g
        val n = 6
        val tw = (w - (n - 1) * g) / n
        val habits = listOf(
            Triple("HARSH ACCEL", tr.harshAccel.toString(), if (tr.harshAccel > 0) p.warnText else p.ink),
            Triple("HARSH BRAKE", tr.harshBrake.toString(), if (tr.harshBrake > 0) p.warnText else p.ink),
            Triple("LUGGING", tr.lugging.toString(), if (tr.lugging > 0) p.warnText else p.ink),
            Triple("CLUTCH HEAT", Fmt.int(t?.clutchKj), p.ink),
            Triple("MAX COOLANT", Fmt.celsius(tr.maxCoolant), if ((tr.maxCoolant ?: 0.0) >= 100) p.warnText else p.ink),
            Triple("SMOOTH", tr.smooth?.toString() ?: Fmt.DASH, smoothColor(tr.smooth))
        )
        val units = listOf("", "", "", "kJ", "°C", if (tr.smooth != null) "/100" else "")
        habits.forEachIndexed { i, (name, value, color) ->
            rc.set(i * (tw + g), hy, i * (tw + g) + tw, hy + hab)
            miniTile(c, rc, name, value, units[i], color)
        }

        ra.set(0f, h - bh, w, h)
        strip(c, ra, m.trip, if (m.trip.contains("--")) p.ink3 else p.ink, obdText(s), m.oled, true)
    }

    private fun ecoDial(c: Canvas, r: RectF, hb: Float, m: Model, s: Snapshot) {
        val p = Theme.p
        val t = s.t
        val kml = t?.kml
        val avg = s.tripAvgKml
        val cut = t?.cut == true
        val cy = r.bottom - 84 * u
        val radius = min(r.width() * 0.38f, cy - (hb + 34 * u))
        if (radius < 30 * u) return
        val cx = r.centerX()
        val good = cut || (avg != null && kml != null && kml >= avg)
        val sw = 18 * u
        arc(c, cx, cy, radius, sw, 180f, 180f, if (cut) 1f else kml?.let { (it / 30).toFloat() }, if (good) p.good else p.accent)
        // Trip average tick, with its label just inside the arc
        avg?.let { a ->
            val ang = Math.toRadians(180.0 + a.coerceIn(0.0, 30.0) / 30 * 180)
            val ca = cos(ang).toFloat()
            val sa = sin(ang).toFloat()
            stroke.strokeCap = Paint.Cap.BUTT; stroke.strokeWidth = 3 * u; stroke.color = p.ink
            c.drawLine(cx + ca * (radius - sw / 2 - 4 * u), cy + sa * (radius - sw / 2 - 4 * u),
                cx + ca * (radius + sw / 2 + 4 * u), cy + sa * (radius + sw / 2 + 4 * u), stroke)
            txt.typeface = Ui.regular; txt.textSize = 14 * u; txt.color = p.ink3; txt.textAlign = Paint.Align.CENTER
            val lr = radius - sw / 2 - 22 * u
            c.drawText("avg ${Fmt.one(a)}", cx + ca * lr, centerBase(cy + sa * lr), txt)
        }
        txt.typeface = Ui.regular; txt.textSize = 15 * u; txt.color = p.ink3; txt.textAlign = Paint.Align.CENTER
        c.drawText("0", cx - radius, cy + 22 * u, txt)
        c.drawText("30", cx + radius, cy + 22 * u, txt)
        // Value in the middle
        txt.typeface = Ui.bold
        if (cut) {
            Ui.fit(txt, "FUEL CUT", radius * 1.3f, min(48 * u, radius * 0.34f))
            txt.color = p.good
            c.drawText("FUEL CUT", cx, cy - 10 * u, txt)
        } else {
            txt.textSize = min(64 * u, radius * 0.50f)
            txt.color = if (kml == null) p.stale else p.ink
            c.drawText(Fmt.one(kml), cx, cy - 10 * u, txt)
        }
        txt.typeface = Ui.medium; txt.textSize = 17 * u; txt.color = p.ink2
        c.drawText(if (cut) "0.0 L/h" else "km/L · ${Fmt.rupeesPerKm(s.price, kml)} per km", cx, cy + 20 * u, txt)
        txt.textAlign = Paint.Align.LEFT
        // Coaching chip: the shift hint, or a word on coasting
        val coach = m.shift ?: if (cut) "Coasting on zero fuel" to Chip.Kind.GOOD else null
        coach?.let { chip(c, it.first, it.second, cx, r.bottom - 30 * u, center = true) }
    }

    // ---- shared pieces for the styles

    private fun arc(c: Canvas, cx: Float, cy: Float, radius: Float, sw: Float, start: Float, sweep: Float, frac: Float?, color: Int) {
        rect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = sw
        stroke.color = Theme.p.line
        c.drawArc(rect, start, sweep, false, stroke)
        if (frac != null && frac > 0f) {
            stroke.color = color
            c.drawArc(rect, start, sweep * frac.coerceIn(0f, 1f), false, stroke)
        }
    }

    private fun cardFill(c: Canvas, r: RectF, radius: Float, color: Int) {
        card(c, r, radius)
        if (color != Theme.p.surface) {
            fill.color = color
            c.drawRoundRect(r, radius, radius, fill)
        }
    }

    /** Small tile: label at the top, value and unit along the bottom. */
    private fun miniTile(c: Canvas, r: RectF, name: String, value: String, unit: String, color: Int) {
        val p = Theme.p
        card(c, r, 16 * u)
        val pad = 14 * u
        txt.typeface = Ui.medium; txt.textSize = 13 * u; txt.letterSpacing = 0.08f; txt.color = p.ink3
        txt.textAlign = Paint.Align.LEFT
        c.drawText(ellip(name, r.width() - 2 * pad), r.left + pad, r.top + pad + 10 * u, txt)
        txt.letterSpacing = 0f
        txt.typeface = Ui.medium; txt.textSize = 14 * u
        val unitW = if (unit.isNotEmpty()) txt.measureText(unit) + 5 * u else 0f
        txt.typeface = Ui.bold
        Ui.fit(txt, value, r.width() - 2 * pad - unitW, min(34 * u, r.height() * 0.40f))
        txt.color = if (value == Fmt.DASH) p.stale else color
        val base = r.bottom - pad
        c.drawText(value, r.left + pad, base, txt)
        if (unit.isNotEmpty()) {
            val vw = txt.measureText(value)
            txt.typeface = Ui.medium; txt.textSize = 14 * u; txt.color = p.ink3
            c.drawText(unit, r.left + pad + vw + 5 * u, base, txt)
        }
    }

    /** Bottom strip for the styles: main text, an optional quiet note, Summary and OLED buttons. */
    private fun strip(c: Canvas, r: RectF, left: String, leftColor: Int, right: String?, oled: String, withCard: Boolean) {
        val p = Theme.p
        if (withCard) card(c, r)
        val inset = if (withCard) 12 * u else 6 * u
        val bw = 136 * u
        val sw = 140 * u
        oledR.set(r.right - inset - bw, r.top + inset, r.right - inset, r.bottom - inset)
        summaryR.set(oledR.left - 10 * u - sw, r.top + inset, oledR.left - 10 * u, r.bottom - inset)
        button(c, summaryR, "Summary", pressed == 5, primary = true, icon = Icon.TRIP, fontSizeDp = 17f)
        button(c, oledR, oled, pressed == 1, primary = false, fontSizeDp = 17f)
        var lim = summaryR.left - 16 * u
        tripHitR.set(r.left, r.top, lim, r.bottom)
        if (right != null) {
            txt.typeface = Ui.regular; txt.textSize = 17 * u; txt.color = p.ink3; txt.textAlign = Paint.Align.RIGHT
            c.drawText(right, lim, centerBase(r.centerY()), txt)
            lim -= txt.measureText(right) + 24 * u
            txt.textAlign = Paint.Align.LEFT
        }
        val x = r.left + if (withCard) 20 * u else 4 * u
        txt.typeface = Ui.medium; txt.textSize = 20 * u; txt.color = leftColor; txt.textAlign = Paint.Align.LEFT
        c.drawText(ellip(left, max(0f, lim - x)), x, centerBase(r.centerY()), txt)
    }

    // ------------------------------------------------------------------ primitives

    private fun card(c: Canvas, r: RectF, radius: Float = 20 * u) {
        val p = Theme.p
        fill.color = p.surface
        c.drawRoundRect(r, radius, radius, fill)
        stroke.strokeWidth = max(1f, 1 * u)
        stroke.color = p.line
        tmp.set(r)
        c.drawRoundRect(r, radius, radius, stroke)
    }

    private fun label(c: Canvas, s: String, x: Float, base: Float, color: Int = Theme.p.ink3) {
        txt.typeface = Ui.medium
        txt.textSize = 15 * u
        txt.letterSpacing = 0.08f
        txt.color = color
        txt.textAlign = Paint.Align.LEFT
        c.drawText(s, x, base, txt)
        txt.letterSpacing = 0f
    }

    private fun text(c: Canvas, line: Line, x: Float, base: Float, maxW: Float) {
        txt.typeface = if (line.bold) Ui.bold else Ui.regular
        txt.textSize = line.size * u
        txt.color = line.color
        txt.textAlign = Paint.Align.LEFT
        c.drawText(TextUtils.ellipsize(line.text, txt, maxW, TextUtils.TruncateAt.END).toString(), x, base, txt)
    }

    private fun bar(c: Canvas, l: Float, t: Float, w: Float, h: Float, frac: Float, color: Int, marker: Float?) {
        val p = Theme.p
        tmp.set(l, t, l + w, t + h)
        fill.color = p.line
        c.drawRoundRect(tmp, h / 2, h / 2, fill)
        if (frac > 0f) {
            tmp.right = l + max(h, w * frac.coerceIn(0f, 1f))
            fill.color = color
            c.drawRoundRect(tmp, h / 2, h / 2, fill)
        }
        marker?.let {
            fill.color = p.ink
            val mx = l + w * it
            c.drawRect(mx - 1.25f * u, t - 4 * u, mx + 1.25f * u, t + h + 4 * u, fill)
        }
    }

    private fun chip(c: Canvas, s: String, kind: Chip.Kind, x: Float, cy: Float, center: Boolean) {
        val (bg, fg) = Chip.colors(kind)
        txt.typeface = Ui.medium
        txt.textSize = 17 * u
        val w = txt.measureText(s) + 28 * u
        val h = 40 * u
        val l = if (center) x - w / 2 else x
        tmp.set(l, cy - h / 2, l + w, cy + h / 2)
        fill.color = bg
        c.drawRoundRect(tmp, h / 2, h / 2, fill)
        txt.color = fg
        txt.textAlign = Paint.Align.CENTER
        c.drawText(s, tmp.centerX(), centerBase(cy), txt)
        txt.textAlign = Paint.Align.LEFT
    }

    private fun button(c: Canvas, r: RectF, s: String, down: Boolean, primary: Boolean, icon: Icon? = null, fontSizeDp: Float = 20f) {
        val p = Theme.p
        val rad = 14 * u
        fill.color = if (primary) (if (down) p.accentPressed else p.accent) else if (down) p.surfaceSunken else p.surface
        c.drawRoundRect(r, rad, rad, fill)
        if (!primary) {
            stroke.strokeWidth = 1.5f * u
            stroke.color = p.lineStrong
            c.drawRoundRect(r, rad, rad, stroke)
        }
        txt.typeface = Ui.medium
        txt.textSize = fontSizeDp * u
        txt.color = if (primary) p.onAccent else p.ink
        txt.textAlign = Paint.Align.CENTER
        var cx = r.centerX()
        if (icon != null) {
            val iconSize = (fontSizeDp + 2f) * u
            val tw = txt.measureText(s)
            Icons.draw(c, icon, cx - tw / 2 - iconSize * 0.45f, r.centerY(), iconSize, txt.color)
            cx += iconSize * 0.52f
        }
        c.drawText(s, cx, centerBase(r.centerY()), txt)
        txt.textAlign = Paint.Align.LEFT
    }

    /** Small filled slope triangle: +1 uphill, -1 downhill. */
    private fun slope(c: Canvas, x: Float, cy: Float, size: Float, dir: Int) {
        val p = Theme.p
        path.reset()
        if (dir > 0) {
            path.moveTo(x, cy + size / 2); path.lineTo(x + size, cy + size / 2); path.lineTo(x + size, cy - size / 2)
        } else {
            path.moveTo(x, cy - size / 2); path.lineTo(x, cy + size / 2); path.lineTo(x + size, cy + size / 2)
        }
        path.close()
        fill.color = p.lineStrong
        c.drawPath(path, fill)
    }

    private fun centerBase(cy: Float): Float {
        val fm = txt.fontMetrics
        return cy - (fm.ascent + fm.descent) / 2
    }

    private fun ellip(s: String, w: Float) = TextUtils.ellipsize(s, txt, w, TextUtils.TruncateAt.END).toString()

    // ------------------------------------------------------------------ touch

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var multi = false
    private var dragging = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val m = model
        val target = when {
            m?.report != null -> 3
            m?.empty == null && style in FULL_HEIGHT && statusR.contains(e.x, e.y) -> 4
            m?.empty != null && emptyBtnR.contains(e.x, e.y) -> 2
            m?.empty == null && oledR.contains(e.x, e.y) -> 1
            m?.empty == null && (summaryR.contains(e.x, e.y) || tripHitR.contains(e.x, e.y)) -> 5
            else -> 0
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; downAt = e.eventTime
                multi = false; dragging = false
                pressed = target; invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> { multi = true; pressed = 0; invalidate() }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (abs(e.x - downX) > 24 * u || abs(e.y - downY) > 24 * u)) {
                    // Moving the finger turns a tap into a swipe, so the button under it doesn't fire
                    dragging = true
                    if (pressed != 0) { pressed = 0; invalidate() }
                }
            }
            MotionEvent.ACTION_CANCEL -> { pressed = 0; dragging = false; invalidate() }
            MotionEvent.ACTION_UP -> {
                val was = pressed
                pressed = 0
                invalidate()
                if (dragging) {
                    // Only a quick, clearly sideways, one-finger swipe across a good part of the screen
                    val dx = e.x - downX
                    val dy = e.y - downY
                    val quick = e.eventTime - downAt <= SWIPE_MAX_MS
                    val far = abs(dx) >= max(140 * u, width * 0.22f)
                    val sideways = abs(dy) <= abs(dx) * 0.5f
                    if (!multi && quick && far && sideways && m != null && m.empty == null && m.report == null) {
                        cycleStyle(if (dx < 0) 1 else -1)
                    }
                } else if (was != 0 && was == target) {
                    when (target) {
                        1 -> actions.oledNext()
                        2 -> if (m?.empty?.buttonAction == 2) actions.allowUsb() else actions.playDemo()
                        3 -> actions.dismissReport()
                        4 -> actions.statusTapped(statusDemo)
                        5 -> actions.openTripSummary()
                    }
                }
            }
        }
        return true
    }
}
