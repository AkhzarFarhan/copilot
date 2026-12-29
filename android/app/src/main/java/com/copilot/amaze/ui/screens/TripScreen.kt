package com.copilot.amaze.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.FuelLedger
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.TripGrade
import com.copilot.amaze.core.TripRow
import com.copilot.amaze.engine.Store
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Icons
import com.copilot.amaze.ui.Levels
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Tone
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.Chip
import com.copilot.amaze.ui.widgets.Dialogs
import com.copilot.amaze.ui.widgets.Kit
import com.copilot.amaze.ui.widgets.Tile

/** Trip screen (plan 9.5, spec 5.4) + single-sheet fill-up and graded trip history. */
@SuppressLint("ViewConstructor")
class TripScreen(host: Host) : Screen(host) {
    override val title = "Trip"

    private val distance = Tile(ctx, "Distance")
    private val fuel = Tile(ctx, "Fuel used")
    private val cost = Tile(ctx, "Cost")
    private val average = Tile(ctx, "Average")
    private val duration = Tile(ctx, "Duration")
    private val idle = Tile(ctx, "Idle")
    private val cut = Tile(ctx, "Fuel cut")
    private val clutch = Tile(ctx, "Clutch heat")
    private val maxEct = Tile(ctx, "Max coolant")
    private val lug = Chip(ctx)
    private val accel = Chip(ctx)
    private val brake = Chip(ctx)
    private val fillInfo = Kit.body(ctx, "")
    private val realKml = Kit.caption(ctx, "")
    private val history = Kit.col(ctx)
    /** Shown while the engine is off: the tiles hold the drive that ended. */
    private val lastNote = Kit.body(ctx, "").apply { visibility = View.GONE }

    init {
        val top = Kit.col(ctx)
        lastNote.setPadding(0, 0, 0, Ui.dp(12))
        top.addView(lastNote, Kit.lp())
        top.addView(grid(listOf(distance, fuel, cost, average, duration, idle, cut, clutch, maxEct), 3))
        addCard(top)
        val chips = Kit.row(ctx)
        chips.addView(lug)
        chips.addView(accel, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
        chips.addView(brake, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
        chips.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        val reset = button("Reset trip", lock = true) { b ->
            Dialogs.confirm(ctx, "Reset trip?", "Distance, fuel, cost and clutch heat start again from zero.", "Reset trip") {
                host.command(b, Commands.RESET_TRIP)
            }
        }
        chips.addView(lockable(reset))
        addCard(chips)

        val fill = cardWithTitle("Fill-up")
        fill.addView(fillInfo, Kit.lp(topDp = 8))
        fill.addView(realKml, Kit.lp(topDp = 6))
        val start = button("Record a fill-up", ActionButton.Style.PRIMARY, lock = true) { b -> fillWizard(b) }
        fill.addView(lockable(start), Kit.lp(topDp = 16))

        val hist = cardWithTitle("Recent drives")
        hist.addView(Kit.caption(ctx, "Tap a drive for its report card."), Kit.lp(topDp = 4))
        hist.addView(history, Kit.lp(topDp = 8))
        addCard(twoColumns(fill, hist))

        dynamic(history, { s -> s.app.tripHistory.size to s.app.tripHistory.firstOrNull()?.let { it.key to it.startWallMs } }) { s, box ->
            if (s.app.tripHistory.isEmpty()) {
                box.addView(Kit.caption(ctx, "Finished drives appear here."))
                return@dynamic
            }
            val fullHistory = host.engine.store.trips(120)
            val recent = s.app.tripHistory.take(30)
            val chartRows = recent.filter { it.kml != null }.take(14).reversed()
            if (chartRows.size >= 2) {
                val usual = TripGrade.usualKml(fullHistory, "")
                box.addView(MileageTrendView(ctx, chartRows, usual), Kit.lp(topDp = 4, bottomDp = 8))
            }

            val nowMs = host.engine.clock.now()
            val todayKey = Store.dayKey(nowMs)
            val yesterdayKey = Store.dayKey(nowMs - 86_400_000L)
            var currentGroup = ""

            for ((i, r) in recent.withIndex()) {
                val dk = Store.dayKey(r.startWallMs)
                val group = when (dk) {
                    todayKey -> "Today"
                    yesterdayKey -> "Yesterday"
                    else -> "Earlier"
                }
                if (group != currentGroup) {
                    currentGroup = group
                    box.addView(
                        Kit.text(ctx, group.uppercase(java.util.Locale.US), 13f, Theme.p.ink3, Ui.bold),
                        Kit.lp(topDp = if (i == 0) 4 else 14, bottomDp = 4)
                    )
                } else if (i > 0) {
                    box.addView(Kit.divider(ctx))
                }
                val letter = TripGrade.letter(TripGrade.score(r))
                val timeStr = if (group == "Today" || group == "Yesterday") Store.time(r.startWallMs) else Store.dateTime(r.startWallMs)
                val (row, _) = listRow(
                    "$timeStr · ${Fmt.km(r.km)} km",
                    "${Fmt.money(r.rupees)} · ${r.kml?.let { Fmt.one(it) } ?: Fmt.DASH} km/L",
                    "${Fmt.duration(r.durationS)} · idle ${Fmt.duration(r.idleS)}" +
                        (if (r.p1 + r.p2 > 0) " · ${r.p1 + r.p2} alerts" else "")
                )
                row.addView(GradeBadge(ctx, letter), 0, LinearLayout.LayoutParams(Ui.dp(34), Ui.dp(34)).apply { rightMargin = Ui.dp(12) })
                row.addView(Chevron(ctx), Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 8))
                row.minimumHeight = Ui.dp(72)
                row.setOnClickListener { showReport(r) }
                box.addView(row)
            }
        }
    }

    /** The report card of a past drive, compared with up to 20 earlier drives from the full store. */
    private fun showReport(r: TripRow) {
        val before = host.engine.store.trips(120).filter { it.startWallMs < r.startWallMs }
        Dialogs.report(ctx, TripGrade.report(r, true, before), "Drive report")
    }

    @SuppressLint("ViewConstructor")
    private class Chevron(ctx: Context) : View(ctx) {
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(Ui.dp(24), Ui.dp(24))
        override fun onDraw(c: Canvas) = Icons.draw(c, Icon.CHEVRON, width / 2f, height / 2f, Ui.dp(22f), Theme.p.ink3)
    }

    /** Compact circular A-E drive grade badge matching [com.copilot.amaze.ui.drive.ReportCard]. */
    @SuppressLint("ViewConstructor")
    private class GradeBadge(ctx: Context, private val letter: String) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Ui.bold
        }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(Ui.dp(34), Ui.dp(34))

        override fun onDraw(c: Canvas) {
            val p = Theme.p
            val tone = Levels.grade(letter)
            val rad = minOf(width, height) / 2f
            fill.color = p.mark(tone)
            c.drawCircle(width / 2f, height / 2f, rad, fill)
            txt.textSize = Ui.dp(18f)
            txt.color = if (tone == Tone.CRIT) p.onCrit else p.onAccent
            val fm = txt.fontMetrics
            c.drawText(letter, width / 2f, height / 2f - (fm.ascent + fm.descent) / 2f, txt)
        }
    }

    /** 14-drive km/L mini bar chart (oldest on the left, newest on the right) with usual km/L reference line. */
    @SuppressLint("ViewConstructor")
    private class MileageTrendView(
        ctx: Context,
        private val rows: List<TripRow>,
        private val usual: Double?
    ) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Ui.dp(72))
        }

        override fun onDraw(c: Canvas) {
            val p = Theme.p
            val w = width.toFloat()
            val h = height.toFloat()
            rect.set(0f, 0f, w, h)
            paint.style = Paint.Style.FILL
            paint.color = p.surfaceSunken
            c.drawRoundRect(rect, Ui.dp(10f), Ui.dp(10f), paint)

            val vals = rows.mapNotNull { it.kml }
            if (vals.size < 2) return
            val lo = (minOf(vals.min(), usual ?: vals.min()) - 2.0).coerceAtLeast(4.0)
            val hi = maxOf(vals.max(), (usual ?: vals.max()) + 2.0, lo + 6.0)

            val padH = Ui.dp(12f)
            val topY = Ui.dp(22f)
            val botY = h - Ui.dp(8f)
            val chartH = (botY - topY).coerceAtLeast(1f)

            txt.typeface = Ui.medium
            txt.textSize = Ui.dp(13f)
            txt.color = p.ink3
            txt.textAlign = Paint.Align.LEFT
            val head = if (usual != null) "Last ${vals.size} drives · usual ${Fmt.one(usual)} km/L" else "Last ${vals.size} drives (km/L)"
            c.drawText(head, padH, Ui.dp(16f), txt)

            if (usual != null) {
                val uy = (botY - ((usual - lo) / (hi - lo)).coerceIn(0.0, 1.0) * chartH).toFloat()
                paint.color = p.lineStrong
                c.drawRect(padH, uy - Ui.dp(0.75f), w - padH, uy + Ui.dp(0.75f), paint)
            }

            val gap = Ui.dp(4f)
            val availW = w - 2 * padH
            val barW = ((availW - gap * (vals.size - 1)) / vals.size).coerceIn(Ui.dp(6f), Ui.dp(28f))
            val totalBarsW = barW * vals.size + gap * (vals.size - 1)
            val startX = padH + (availW - totalBarsW) / 2f

            vals.forEachIndexed { idx, v ->
                val frac = ((v - lo) / (hi - lo)).coerceIn(0.08, 1.0).toFloat()
                val bx = startX + idx * (barW + gap)
                val by = botY - frac * chartH
                paint.color = when {
                    usual != null && v >= usual * 1.05 -> p.good
                    usual != null && v <= usual * 0.92 -> p.warn
                    else -> p.accent
                }
                rect.set(bx, by, bx + barW, botY)
                c.drawRoundRect(rect, Ui.dp(3f), Ui.dp(3f), paint)
            }
        }
    }

    override fun bind(s: Snapshot) {
        super.bind(s)
        val last = s.app.lastDrive?.takeIf { s.t == null }
        lastNote.visibility = if (last != null) View.VISIBLE else View.GONE
        if (last != null) {
            Kit.setIfChanged(lastNote, "Last drive · ${Store.dateTime(last.startWallMs)} to " +
                "${Store.time(last.endWallMs)} · engine off")
            bindLast(last)
            bindFill(s)
            return
        }
        val t = s.t
        val tr = s.app.trip
        val km = t?.tripKm
        val l = t?.tripL
        distance.set(Fmt.km(km), "km")
        fuel.set(if (l == null) Fmt.DASH else String.format(java.util.Locale.US, "%.2f", l), "L")
        cost.set(Fmt.money(t?.tripRs).removePrefix(Fmt.RUPEE).let { if (it == Fmt.DASH) it else Fmt.RUPEE + it }, "",
            if (km != null && km > 0.2 && t.tripRs != null) "${Fmt.RUPEE}${Fmt.one(t.tripRs / km)} per km" else "")
        val avg = s.tripAvgKml
        average.set(Fmt.one(avg), "km/L")
        duration.set(if (tr.tripSeconds > 0) Fmt.clock(tr.tripSeconds) else Fmt.DASH, "h:mm")
        idle.set(t?.idleS?.let { Fmt.duration(it) } ?: Fmt.DASH, "",
            if (tr.idleLitres > 0) "${String.format(java.util.Locale.US, "%.2f", tr.idleLitres)} L at idle" else "")
        cut.set(if (tr.movingSeconds > 30) Fmt.int(tr.cutMovingSeconds / tr.movingSeconds * 100) else Fmt.DASH, "%",
            if (t?.cutKm != null) "${Fmt.one(t.cutKm)} km on zero fuel" else "")
        clutch.set(Fmt.int(t?.clutchKj), "kJ",
            if (km != null && km > 0.5 && t.clutchKj != null) "${Fmt.one(t.clutchKj / km)} kJ/km" else "")
        val max = tr.maxCoolant
        maxEct.set(Fmt.celsius(max), "°C", "", Levels.coolantMax(max))
        lug.set("Lugging ${tr.lugging}", if (tr.lugging > 0) Chip.Kind.WARN else Chip.Kind.NEUTRAL)
        accel.set("Harsh accel ${tr.harshAccel}", if (tr.harshAccel > 0) Chip.Kind.WARN else Chip.Kind.NEUTRAL)
        brake.set("Harsh braking ${tr.harshBrake}", if (tr.harshBrake > 0) Chip.Kind.WARN else Chip.Kind.NEUTRAL)
        bindFill(s)
    }

    /** The drive that ended (head unit restarted with the engine off). */
    private fun bindLast(r: TripRow) {
        distance.set(Fmt.km(r.km), "km")
        fuel.set(String.format(java.util.Locale.US, "%.2f", r.litres), "L")
        cost.set(Fmt.RUPEE + Fmt.money(r.rupees).removePrefix(Fmt.RUPEE), "",
            if (r.km > 0.2) "${Fmt.RUPEE}${Fmt.one(r.rupees / r.km)} per km" else "")
        average.set(Fmt.one(r.kml), "km/L")
        duration.set(Fmt.clock(r.durationS), "h:mm")
        idle.set(Fmt.duration(r.idleS), "", if (r.idleLitres > 0) "${String.format(java.util.Locale.US, "%.2f", r.idleLitres)} L at idle" else "")
        cut.set(Fmt.int(r.cutPct), "%")
        clutch.set(Fmt.int(r.clutchKj), "kJ", if (r.km > 0.5) "${Fmt.one(r.clutchKj / r.km)} kJ/km" else "")
        val max = r.maxCoolant
        maxEct.set(Fmt.celsius(max), "°C", "", Levels.coolantMax(max))
        lug.set("Lugging ${r.lugging}", if (r.lugging > 0) Chip.Kind.WARN else Chip.Kind.NEUTRAL)
        accel.set("Harsh accel ${r.harshAccel}", if (r.harshAccel > 0) Chip.Kind.WARN else Chip.Kind.NEUTRAL)
        brake.set("Harsh braking ${r.harshBrake}", if (r.harshBrake > 0) Chip.Kind.WARN else Chip.Kind.NEUTRAL)
    }

    private fun bindFill(s: Snapshot) {
        val tr = s.app.trip
        Kit.setIfChanged(fillInfo, "Since the last fill: ${String.format(java.util.Locale.US, "%.1f", tr.fuelSinceFillL)} L · ${Fmt.km(tr.kmSinceFill)} km")
        val fills = fillsCache ?: host.engine.store.fills().also { fillsCache = it }
        val real = fills.mapNotNull { it.realKml }.takeLast(3)
        Kit.setIfChanged(realKml, if (real.isEmpty()) "Real km/L appears after two fills to full." else
            "Real km/L (last ${real.size} fills): " + real.joinToString(" · ") { Fmt.one(it) })
    }

    private var fillsCache: List<Store.Fill>? = null

    private fun fillWizard(b: ActionButton) {
        val s0 = host.snapshot()
        Dialogs.fillUp(ctx, s0.price, s0.app.trip.kmSinceFill) { litres, price, full ->
            val now = host.snapshot()
            val oldCal = now.cfgNum("fuel_cal") ?: 1.0
            val r = FuelLedger.compute(oldCal, litres, now.app.trip.fuelSinceFillL, now.app.trip.kmSinceFill, full, host.engine.previousFillFull)
            host.engine.recordFill(
                Store.Fill(host.engine.clock.now(), litres, price, now.app.trip.kmSinceFill, full, r.realKml, r.newCal),
                r.newCal, price
            )
            fillsCache = null
            b.done()
            val msg = buildString {
                append("Fill-up saved.")
                r.realKml?.let { append(" Real ${Fmt.one(it)} km/L.") }
                if (r.newCal != null) append(" Fuel correction updated to ${String.format(java.util.Locale.US, "%.3f", r.newCal)}.")
                else r.reason?.let { append(" $it.") }
                if (!host.engine.isLinkOpen) append(" It will be sent to the ESP32 when it connects.")
            }
            host.toast(msg)
        }
    }
}
