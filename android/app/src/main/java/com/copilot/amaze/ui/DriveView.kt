package com.copilot.amaze.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.FocusMode
import com.copilot.amaze.core.LinkState
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.widgets.Chip
import kotlin.math.max
import kotlin.math.min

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

    interface Actions {
        fun oledNext()
        fun playDemo()
        fun allowUsb()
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
        val trip: String, val brake: Double?, val oled: String
    )

    private var model: Model? = null
    var oledPage = 0

    fun bind(s: Snapshot) {
        val m = build(s)
        if (m != model) {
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
            oled = oled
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
    private val path = Path()

    private var u = 1f
    private val gearR = RectF()
    private val focusR = RectF()
    private val tilesR = RectF()
    private val bottomR = RectF()
    private val oledR = RectF()
    private val emptyBtnR = RectF()
    private var pressed = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val d = Ui.density
        u = min(w / (880f * d), h / (496f * d)).coerceIn(0.45f, 1.5f) * d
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
        val bw = 168 * u
        oledR.set(bottomR.right - 16 * u - bw, bottomR.top + 16 * u, bottomR.right - 16 * u, bottomR.bottom - 16 * u)
    }

    override fun onDraw(c: Canvas) {
        val m = model ?: return
        val p = Theme.p
        val e = m.empty
        if (e != null) {
            drawEmpty(c, e)
            return
        }
        card(c, gearR)
        card(c, focusR)
        drawGear(c, m)
        m.focus?.let { drawFocus(c, it) }
        drawTiles(c, m)
        card(c, bottomR)
        // Bottom strip: trip summary, brake bar, OLED button
        txt.typeface = Ui.medium
        txt.textSize = 22 * u
        txt.color = p.ink
        txt.textAlign = Paint.Align.LEFT
        var right = oledR.left - 24 * u
        if (m.brake != null) {
            val bw = 200 * u
            val left = right - bw
            label(c, "BRAKE", left, bottomR.centerY() - 14 * u)
            bar(c, left, bottomR.centerY() + 2 * u, bw - 56 * u, 16 * u, (m.brake / 100).toFloat(), brakeColor(m.brake), null)
            txt.typeface = Ui.bold; txt.textSize = 20 * u; txt.color = p.ink; txt.textAlign = Paint.Align.RIGHT
            c.drawText(Fmt.int(m.brake), left + bw, bottomR.centerY() + 10 * u + 2 * u, txt)
            right = left - 24 * u
        }
        txt.typeface = Ui.medium; txt.textSize = 22 * u; txt.textAlign = Paint.Align.LEFT
        txt.color = if (m.trip.contains("--")) p.ink3 else p.ink
        val tripText = TextUtils.ellipsize(m.trip, txt, right - bottomR.left - 48 * u, TextUtils.TruncateAt.END).toString()
        c.drawText(tripText, bottomR.left + 24 * u, centerBase(bottomR.centerY()), txt)
        button(c, oledR, m.oled, pressed == 1, primary = false)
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

    private fun button(c: Canvas, r: RectF, s: String, down: Boolean, primary: Boolean, icon: Icon? = null) {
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
        txt.textSize = 20 * u
        txt.color = if (primary) p.onAccent else p.ink
        txt.textAlign = Paint.Align.CENTER
        var cx = r.centerX()
        if (icon != null) {
            val tw = txt.measureText(s)
            Icons.draw(c, icon, cx - tw / 2 - 6 * u, r.centerY(), 22 * u, txt.color)
            cx += 12 * u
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

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val m = model
        val target = when {
            m?.empty != null && emptyBtnR.contains(e.x, e.y) -> 2
            m?.empty == null && oledR.contains(e.x, e.y) -> 1
            else -> 0
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressed = target; invalidate() }
            MotionEvent.ACTION_CANCEL -> { pressed = 0; invalidate() }
            MotionEvent.ACTION_UP -> {
                val was = pressed
                pressed = 0
                invalidate()
                if (was != 0 && was == target) {
                    when (target) {
                        1 -> actions.oledNext()
                        2 -> if (m?.empty?.buttonAction == 2) actions.allowUsb() else actions.playDemo()
                    }
                }
            }
        }
        return true
    }
}
