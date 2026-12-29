package com.copilot.amaze.ui.drive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.format.DateFormat
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.TripReport
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Icons
import com.copilot.amaze.ui.Levels
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Tone
import com.copilot.amaze.ui.Ui
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** The trip report card: grade, cost, distance, time and eight details. Used on Drive and for past drives. */
class ReportCard(private val ctx: Context, private val b: Brush) {
    private val r = RectF()

    private class Item(val name: String, val value: String, val tone: Tone = Tone.NONE)

    /** Draws the card centred in [area]. When [drawCard] is false, draws frameless inside an existing modal card. */
    fun draw(
        c: Canvas,
        rep: TripReport,
        area: RectF,
        title: String,
        showCloseHint: Boolean = true,
        drawCard: Boolean = true,
        subtitleExtra: String? = null
    ) {
        val p = Theme.p
        val u = b.u
        val row = rep.row
        val w = min(area.width(), WIDTH * u)
        val h = min(area.height(), HEIGHT * u)
        if (drawCard) {
            r.set(area.centerX() - w / 2, area.centerY() - h / 2, area.centerX() + w / 2, area.centerY() + h / 2)
            b.card(c, r, radius = 24f)
        } else {
            r.set(area)
        }
        val pad = (if (drawCard) 26 else 4) * u
        val left = r.left + pad
        val right = r.right - pad

        // Grade badge, title, date
        val badge = 34 * u
        val bx = left + badge
        val by = r.top + pad + badge
        val gt = Levels.grade(rep.grade)
        b.fill.color = p.mark(gt)
        c.drawCircle(bx, by, badge, b.fill)
        b.type(Ui.bold, 38f, if (gt == Tone.CRIT) p.onCrit else p.onAccent, Paint.Align.CENTER)
        c.drawText(rep.grade, bx, b.mid(by), b.txt)
        val tx = bx + badge + 18 * u
        b.type(Ui.bold, 28f, p.ink)
        val titleMaxW = right - tx - if (showCloseHint) 150 * u else 0f
        c.drawText(b.ellip(title, titleMaxW), tx, by - 4 * u, b.txt)
        b.type(Ui.regular, 18f, p.ink3)
        val sub = buildString {
            append(time(row.startWallMs))
            append("  ·  score ${rep.score} of 100")
            if (!subtitleExtra.isNullOrEmpty()) append("  ·  $subtitleExtra")
        }
        c.drawText(b.ellip(sub, right - tx), tx, by + 24 * u, b.txt)
        if (showCloseHint) {
            b.type(Ui.medium, 18f, p.ink2, Paint.Align.RIGHT)
            c.drawText("Close", right - 30 * u, by - 6 * u, b.txt)
            Icons.draw(c, Icon.CLOSE, right - 10 * u, by - 12 * u, 24 * u, p.ink2)
        }

        // Cost, distance, time
        var y = by + badge + 22 * u
        val col = (right - left) / 3
        big(c, "COST", Fmt.money(row.rupees), "", left, y, col)
        big(c, "DISTANCE", Fmt.km(row.km), "km", left + col, y, col)
        big(c, "TIME", Fmt.duration(row.durationS), "", left + 2 * col, y, col)
        y += 82 * u

        val list = items(rep)
        val gap = 30 * u
        val half = (right - left - gap) / 2
        val rows = (list.size + 1) / 2
        val rh = min(44 * u, (r.bottom - 14 * u - y) / rows)
        list.forEachIndexed { i, it ->
            val x = left + (i % 2) * (half + gap)
            val top = y + (i / 2) * rh
            b.line(c, x, top, x + half, top)
            b.type(Ui.regular, 18f, p.ink2)
            val base = b.mid(top + rh / 2)
            c.drawText(it.name, x, base, b.txt)
            val nw = b.txt.measureText(it.name)
            val warn = it.tone == Tone.WARN || it.tone == Tone.CRIT
            b.type(Ui.bold, 19f, if (it.value.startsWith(Fmt.DASH)) p.stale else p.text(it.tone), Paint.Align.RIGHT)
            b.fit(it.value, half - nw - 14 * u - if (warn) 26 * u else 0f)
            val vw = b.txt.measureText(it.value)
            c.drawText(it.value, x + half, base, b.txt)
            if (warn) Icons.draw(c, Icon.ALERT, x + half - vw - 15 * u, top + rh / 2, 20 * u, p.text(it.tone))
        }
    }

    private fun big(c: Canvas, name: String, value: String, unit: String, x: Float, y: Float, w: Float) {
        val u = b.u
        b.label(c, name, x, y + 12 * u)
        b.value(c, value, unit, x, y + 56 * u, 42f, Theme.p.ink, Theme.p.ink3, w - 12 * u)
    }

    private fun items(rep: TripReport): List<Item> {
        val row = rep.row
        val kml = row.kml
        val usual = rep.usualKml
        val diff = if (kml != null && usual != null && usual > 0.5) ((kml / usual - 1) * 100).roundToInt() else null
        val versus = when {
            diff == null -> ""
            diff >= 2 -> " (+$diff%)"
            diff <= -2 -> " (${Fmt.MINUS}${-diff}%)"
            else -> " (as usual)"
        }
        val idleCost = if (row.idleLitres > 0 && row.litres > 0) " · ${Fmt.moneySmall(row.idleLitres * row.rupees / row.litres)}" else ""
        val known = row.habitsKnown
        return listOf(
            Item("Mileage", "${Fmt.one(kml)} km/L$versus", if (diff != null && diff <= -5) Tone.WARN else if (diff != null && diff >= 5) Tone.GOOD else Tone.NONE),
            Item("Smoothness", row.smooth?.let { "$it of 100" } ?: Fmt.DASH, Levels.smooth(row.smooth)),
            Item("Idling", "${Fmt.duration(row.idleS)}$idleCost"),
            Item("Hard gas / stops", if (known) "${row.harshAccel} / ${row.harshBrake}" else Fmt.DASH, Levels.count(row.harshAccel + row.harshBrake)),
            Item("On zero fuel", "${Fmt.int(row.cutPct)}%"),
            Item("Lugging", if (known) row.lugging.toString() else Fmt.DASH, Levels.count(row.lugging)),
            Item("Hottest coolant", row.maxCoolant?.let { "${Fmt.celsius(it)} °C" } ?: Fmt.DASH, Levels.coolantMax(row.maxCoolant)),
            Item("Peak braking / cornering", if (row.peakBrakeG == null && row.peakCornerG == null) Fmt.DASH else "${Fmt.two(row.peakBrakeG)} / ${Fmt.two(row.peakCornerG)} g")
        )
    }

    private fun time(ms: Long): String {
        val pattern = if (DateFormat.is24HourFormat(ctx)) "EEE d MMM, HH:mm" else "EEE d MMM, h:mm a"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ms))
    }

    companion object {
        const val WIDTH = 760f
        const val HEIGHT = 400f
    }
}
