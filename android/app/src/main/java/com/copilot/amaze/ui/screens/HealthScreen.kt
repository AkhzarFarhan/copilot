package com.copilot.amaze.ui.screens

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.widget.LinearLayout
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.ServiceSchedule
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.num
import com.copilot.amaze.engine.Store
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Icons
import com.copilot.amaze.ui.Levels
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Tone
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.BarView
import com.copilot.amaze.ui.widgets.Chip
import com.copilot.amaze.ui.widgets.Dialogs
import com.copilot.amaze.ui.widgets.Kit
import com.copilot.amaze.ui.widgets.Spark
import com.copilot.amaze.ui.widgets.Tile
import java.util.Locale

/** Health screen (plan 9.6, spec 5.5) with service ledger and mechanic report (phase C). */
@SuppressLint("ViewConstructor")
class HealthScreen(host: Host) : Screen(host) {
    override val title = "Health"

    private val summary = Kit.body(ctx, "")
    private val summaryChips = Kit.row(ctx)
    private val parkedOnly = Kit.col(ctx)
    private val codes = Kit.col(ctx)
    private val misfire = Kit.col(ctx)
    private val trimIdle = Tile(ctx, "Idle trim", 34f, 108)
    private val trimCruise = Tile(ctx, "Cruise trim", 34f, 108)
    private val trimSpark = Spark(ctx)
    private val trimLive = Kit.caption(ctx, "")
    private val battNow = Tile(ctx, "Battery now", 34f, 108)
    private val crank = Tile(ctx, "Last start", 34f, 108)
    private val crankSpark = Spark(ctx)
    private val vent = Tile(ctx, "Vent", 34f, 108)
    private val cabin = Tile(ctx, "Cabin", 34f, 108)
    private val outside = Tile(ctx, "Outside", 34f, 108)
    private val ac = Chip(ctx)
    private val lifetime = Kit.col(ctx)
    private val service = Kit.col(ctx)
    private val alerts = Kit.col(ctx)

    init {
        val sum = cardWithTitle("Summary")
        sum.addView(summary, Kit.lp(topDp = 8))
        sum.addView(summaryChips, Kit.lp(topDp = 12))
        addCard(sum)
        addCard(parkedOnly)

        // Engine codes
        val codeCard = cardWithTitle("Engine codes")
        codeCard.addView(codes, Kit.lp(topDp = 8))
        val read = commandButton("Read codes", Commands.READ_DTC) { it.dtc != null && it.dtc.rxMs > (lastSent ?: 0) }
        val clear = button("Clear codes", ActionButton.Style.DANGER, lock = true) { b ->
            Dialogs.confirm(ctx, "Clear engine codes?", "Clearing erases evidence the mechanic may need. The freeze frame is saved first.",
                "Clear codes", danger = true) {
                val sent = android.os.SystemClock.elapsedRealtime()
                host.command(b, Commands.CLEAR_DTC) { it.dtc != null && it.dtc.rxMs > sent }
            }
        }
        read.onTap = { lastSent = android.os.SystemClock.elapsedRealtime(); host.command(read, Commands.READ_DTC) { s -> s.dtc != null && s.dtc.rxMs > (lastSent ?: 0) } }
        codeCard.addView(buttonRow(read, lockable(clear)), Kit.lp(topDp = 16))

        val misCard = cardWithTitle("Misfire counters")
        misCard.addView(misfire, Kit.lp(topDp = 8))
        parkedOnly.addView(twoColumns(codeCard, misCard))

        // Trims and battery
        val trimCard = cardWithTitle("Fuel trims")
        val trimRow = twoColumns(trimIdle, trimCruise)
        trimCard.addView(trimRow, Kit.lp(topDp = 12))
        trimCard.addView(trimSpark, Kit.lp(topDp = 12))
        trimCard.addView(trimLive, Kit.lp(topDp = 8))
        val battCard = cardWithTitle("Battery")
        battCard.addView(twoColumns(battNow, crank), Kit.lp(topDp = 12))
        battCard.addView(crankSpark, Kit.lp(topDp = 12))
        parkedOnly.addView(twoColumns(trimCard, battCard), Kit.lp(topDp = 16))

        // Temperatures and lifetime
        val tempCard = cardWithTitle("Temperatures and AC", ac)
        tempCard.addView(grid(listOf(vent, cabin, outside), 3), Kit.lp(topDp = 12))
        val lifeCard = cardWithTitle("Lifetime")
        lifeCard.addView(lifetime, Kit.lp(topDp = 8))
        parkedOnly.addView(twoColumns(tempCard, lifeCard), Kit.lp(topDp = 16))

        // Service ledger and alerts
        val serviceCard = cardWithTitle("Service")
        serviceCard.addView(Kit.caption(ctx, "Typical Honda Amaze intervals; your service booklet is the authority."), Kit.lp(topDp = 4))
        serviceCard.addView(service, Kit.lp(topDp = 8))
        val alertCard = cardWithTitle("Recent alerts")
        alertCard.addView(alerts, Kit.lp(topDp = 8))
        parkedOnly.addView(twoColumns(serviceCard, alertCard), Kit.lp(topDp = 16))

        // Report
        val report = cardWithTitle("Mechanic report")
        report.addView(Kit.caption(ctx, "Codes with plain-English names, freeze frame, misfires, trims, battery and recent alerts."), Kit.lp(topDp = 4))
        val share = button("Share report") { host.shareText("Amaze Co-Pilot report", Report.build(host.snapshot(), host.engine)) ; it.done() }
        val save = button("Save as file") {
            host.exportText("amaze_report_" + Store.dayKey(host.engine.clock.now()) + ".txt", Report.build(host.snapshot(), host.engine))
        }
        report.addView(buttonRow(share, save), Kit.lp(topDp = 16))
        parkedOnly.addView(report, Kit.lp(topDp = 16))

        setupDynamic()
    }

    private var lastSent: Long? = null

    private fun setupDynamic() {
        dynamic(codes, { s -> s.dtc?.let { it.stored to it.pending } to (s.freeze?.toString()) }) { s, box ->
            val d = s.dtc
            if (d == null) {
                box.addView(Kit.caption(ctx, if (s.espConnected) "Codes are read when the OBDII adapter connects." else "Connect the ESP32 to read codes."))
                return@dynamic
            }
            if (d.stored.isEmpty() && d.pending.isEmpty()) {
                val c = Chip(ctx).apply { set(if (d.ok) "No codes" else "Last read failed", if (d.ok) Chip.Kind.GOOD else Chip.Kind.WARN) }
                box.addView(c, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            for ((code, stored) in d.stored.map { it to true } + d.pending.filter { it !in d.stored }.map { it to false }) {
                val row = Kit.row(ctx).apply { minimumHeight = Ui.dp(56) }
                row.addView(Chip(ctx).apply { set(code, if (stored) Chip.Kind.CRIT else Chip.Kind.WARN) })
                row.addView(Kit.text(ctx, host.engine.dtc.phrase(code) + if (stored) "" else " (pending)", 20f, Theme.p.ink, lines = 2),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(12) })
                box.addView(row)
            }
            s.freeze?.let { f ->
                box.addView(Kit.heading(ctx, "Freeze frame" + (f.optString("dtc").takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "")), Kit.lp(topDp = 12))
                val pairs = listOf(
                    Triple("rpm", "Engine speed", "rpm"), Triple("spd", "Road speed", "km/h"), Triple("ect", "Coolant", "\u00B0C"),
                    Triple("lod", "Load", "%"), Triple("thr", "Throttle", "%"), Triple("map", "Intake pressure", "kPa"),
                    Triple("stft", "Short fuel trim", "%"), Triple("ltft", "Long fuel trim", "%"))
                for ((k, name, unit) in pairs) {
                    val v = f.num(k) ?: continue
                    val text = when (k) { "rpm", "spd", "ect", "map" -> Fmt.int(v); "stft", "ltft" -> Fmt.signedOne(v); else -> Fmt.one(v) }
                    val (row, _) = listRow(name, "$text $unit")
                    row.minimumHeight = Ui.dp(40)
                    box.addView(row)
                }
            }
        }
        dynamic(misfire, { s -> s.misfire }) { s, box ->
            if (s.misfire.isEmpty()) {
                box.addView(Kit.caption(ctx, "Shown when the car's computer reports misfire counts (Mode 06)."))
                return@dynamic
            }
            for (c in s.misfire) {
                val others = s.misfire.filter { it.n != c.n }.mapNotNull { it.cur }
                val avgOthers = if (others.isEmpty()) 0.0 else others.average()
                val cur = c.cur ?: 0.0
                val bad = cur > 2 * avgOthers && cur > 5
                val row = Kit.row(ctx).apply { minimumHeight = Ui.dp(48) }
                row.addView(Kit.text(ctx, "Cyl ${c.n}", 18f, Theme.p.ink2, Ui.medium, 1), Kit.lp(Ui.dp(72)))
                val max = s.misfire.maxOf { maxOf(it.cur ?: 0.0, it.ewma ?: 0.0) }.coerceAtLeast(10.0)
                row.addView(BarView(ctx).apply {
                    alertRoom = true
                    alert = bad
                    set((cur / max).toFloat(), if (bad) Theme.p.crit else Theme.p.good, "${Fmt.int(c.cur)}/${Fmt.int(c.ewma)}")
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(row)
            }
            box.addView(Kit.caption(ctx, "This drive / average of the last 10 drives."), Kit.lp(topDp = 4))
        }
        dynamic(lifetime, { s -> s.lifetime?.toString() }) { s, box ->
            val l = s.lifetime
            if (l == null) {
                box.addView(Kit.caption(ctx, "Arrives from the ESP32 when it connects."))
                return@dynamic
            }
            val eng = l.num("eng_h")
            val idle = l.num("idle_h")
            val rows = listOf(
                "Engine hours" to Fmt.one(eng),
                "Idle" to if (eng != null && idle != null && eng > 0) "${Fmt.one(idle)} h (${Fmt.int(idle / eng * 100)} %)" else Fmt.DASH,
                "Total distance" to "${Fmt.int(l.num("total_km"))} km",
                "Cold starts" to Fmt.int(l.num("cold_starts")),
                "Short trips" to Fmt.int(l.num("short_trips")),
                "Clutch heat" to "${Fmt.int(l.num("clutch_kj_life")?.div(1000))} MJ"
            )
            rows.forEachIndexed { i, (k, v) ->
                if (i > 0) box.addView(Kit.divider(ctx))
                box.addView(listRow(k, v).first.apply { minimumHeight = Ui.dp(52) })
            }
        }
        dynamic(service, { s -> Triple(s.lifetime?.num("total_km")?.toInt(), host.engine.service.toString(), driving) }) { s, box ->
            val l = s.lifetime
            val total = l?.num("total_km")
            val severe = ServiceSchedule.severe(l?.num("eng_h"), l?.num("idle_h"), l?.num("cold_starts"), l?.num("short_trips"))
            ServiceSchedule.ITEMS.forEachIndexed { i, item ->
                if (i > 0) box.addView(Kit.divider(ctx))
                val rec = host.engine.service[item.key]
                val st = ServiceSchedule.status(item, rec?.first, rec?.second, host.engine.clock.now(), total, severe)
                val row = Kit.row(ctx).apply { minimumHeight = Ui.dp(72) }
                val left = Kit.col(ctx)
                left.addView(Kit.text(ctx, item.title, 20f, Theme.p.ink))
                left.addView(Kit.caption(ctx, st.text + if (severe && item.severeKm != null) " (severe use)" else ""), Kit.lp(topDp = 2))
                row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val chip = Chip(ctx).apply {
                    when (st.level) {
                        ServiceSchedule.Level.DUE -> set("Due", Chip.Kind.CRIT)
                        ServiceSchedule.Level.SOON -> set("Soon", Chip.Kind.WARN)
                        ServiceSchedule.Level.OK -> set("OK", Chip.Kind.GOOD)
                        ServiceSchedule.Level.UNKNOWN -> set("Not set", Chip.Kind.NEUTRAL)
                    }
                }
                row.addView(chip, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
                val done = ActionButton(ctx, "Done today", ActionButton.Style.SECONDARY, heightDp = 64)
                done.locked = driving
                done.onLockedTap = { host.toast("Available when parked") }
                done.onTap = {
                    Dialogs.confirm(ctx, item.title, "Mark as done today${if (total != null) " at ${Fmt.int(total)} km" else ""}?", "Mark done") {
                        host.engine.markServiceDone(item.key, total)
                        host.toast("${item.title}: marked done")
                    }
                }
                row.addView(done, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
                box.addView(row)
            }
        }
        dynamic(alerts, { s -> s.alerts.lastOrNull()?.rxMs to s.alerts.size }) { s, box ->
            val list = s.alerts.filter { it.audio }.takeLast(15).reversed()
            if (list.isEmpty()) {
                box.addView(Kit.caption(ctx, "No alerts yet."))
                return@dynamic
            }
            for (e in list) {
                val row = Kit.row(ctx).apply { minimumHeight = Ui.dp(48) }
                row.addView(Mark(ctx, e.prio))
                row.addView(Kit.text(ctx, Store.time(e.wallMs), 17f, Theme.p.ink3), Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
                row.addView(Kit.text(ctx, e.msg ?: e.id, 18f, Theme.p.ink, lines = 1),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(12) })
                box.addView(row)
            }
        }
    }

    override fun bind(s: Snapshot) {
        super.bind(s)
        parkedOnly.visibility = if (s.isDriving) GONE else VISIBLE
        val n = (s.dtc?.stored?.size ?: 0) + (s.dtc?.pending?.filter { it !in (s.dtc.stored) }?.size ?: 0)
        val acState = acState(s)
        Kit.setIfChanged(summary, buildString {
            append("Engine: ")
            append(if (s.dtc == null) "codes not read yet" else if (n == 0) "no codes" else "$n code${if (n > 1) "s" else ""}")
            append(" · Battery ${Fmt.one(s.batteryV)} V")
            acState?.let { append(" · AC ${it.first.lowercase(Locale.US)}") }
            if (s.isDriving) append("\nMore details when parked.")
        })
        if (summaryChips.childCount == 0) {
            summaryChips.addView(Chip(ctx))
            summaryChips.addView(Chip(ctx), Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
        }
        (summaryChips.getChildAt(0) as Chip).set(
            if (n == 0) "Engine OK" else "$n code${if (n > 1) "s" else ""}",
            if (s.dtc == null) Chip.Kind.NEUTRAL else if (n == 0) Chip.Kind.GOOD else if (s.dtc.stored.isNotEmpty()) Chip.Kind.CRIT else Chip.Kind.WARN
        )
        val v = s.batteryV
        (summaryChips.getChildAt(1) as Chip).set("Battery ${Fmt.one(v)} V", when {
            v == null -> Chip.Kind.NEUTRAL
            (s.rpm ?: 0.0) > 400 && v < 12.4 -> Chip.Kind.WARN
            (s.rpm ?: 0.0) > 400 && v > 15.0 -> Chip.Kind.WARN
            else -> Chip.Kind.GOOD
        })
        if (s.isDriving) return

        val last = s.trims.lastOrNull()
        trimIdle.set(Fmt.signedOne(last?.idle), "%", "", trimTone(last?.idle))
        trimCruise.set(Fmt.signedOne(last?.cruise), "%", "", trimTone(last?.cruise))
        trimSpark.set(s.trims.mapNotNull { it.cruise ?: it.idle }, -5.0 to 5.0)
        Kit.setIfChanged(trimLive, "Live: short ${Fmt.signedOne(s.stft)} % · long ${Fmt.signedOne(s.ltft)} % · total ${Fmt.signedOne(s.trimTotal)} %. " +
            "±5 % is healthy.")
        val running = (s.rpm ?: 0.0) > 400
        battNow.set(Fmt.one(v), "V", if (running) "charging" else "engine off", when {
            v == null -> Tone.NONE
            running && v > 15.0 -> Tone.WARN
            else -> Levels.battery(v, running)
        })
        val c = s.cranks.lastOrNull()
        crank.set(Fmt.one(c?.vmin), "V", c?.ms?.let { "minimum · $it ms crank" } ?: "needs the INA226 module",
            if (c?.vmin != null && c.vmin < 9.6) Tone.WARN else Tone.NONE)
        crankSpark.set(s.cranks.mapNotNull { it.vmin })
        val t = s.t
        vent.set(Fmt.celsius(t?.ventC), "°C")
        cabin.set(Fmt.celsius(t?.cabinC), "°C")
        outside.set(Fmt.celsius(t?.ambC), "°C")
        if (acState != null) ac.set("AC ${acState.first}", acState.second) else ac.set("AC --", Chip.Kind.NEUTRAL)
    }

    private fun acState(s: Snapshot): Pair<String, Chip.Kind>? {
        val v = s.t?.ventC ?: return null
        val c = s.t.cabinC ?: return null
        val delta = s.cfgThr("ac_delta") ?: 4.0
        val ventMax = s.cfgThr("ac_vent_max") ?: 14.0
        val cabinMin = s.cfgThr("ac_cabin_min") ?: 27.0
        return when {
            c - v < delta -> "Off" to Chip.Kind.NEUTRAL
            v > ventMax && c > cabinMin -> "Weak" to Chip.Kind.WARN
            else -> "Cooling" to Chip.Kind.GOOD
        }
    }

    private fun trimTone(v: Double?): Tone {
        val a = kotlin.math.abs(v ?: return Tone.NONE)
        return if (a > 10) Tone.CRIT else if (a > 5) Tone.WARN else Tone.GOOD
    }

    @SuppressLint("ViewConstructor")
    private class Mark(ctx: android.content.Context, private val prio: Int) : android.view.View(ctx) {
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(Ui.dp(24), Ui.dp(24))
        override fun onDraw(c: android.graphics.Canvas) {
            val p = Theme.p
            Icons.draw(c, if (prio <= 2) Icon.ALERT else Icon.INFO, width / 2f, height / 2f, Ui.dp(22f),
                if (prio == 1) p.critText else if (prio == 2) p.warnText else p.info)
        }
    }
}
