package com.copilot.amaze.ui.screens

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R
import com.copilot.amaze.data.DtcTable
import com.copilot.amaze.data.Ledger
import com.copilot.amaze.data.Reports
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.BarView
import com.copilot.amaze.ui.Fmt
import com.copilot.amaze.ui.SparkView
import com.copilot.amaze.ui.Ui
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import org.json.JSONArray

/** Health screen (§9.6): summary while moving; full cards while parked. */
class HealthScreen(context: Context) : ScreenHost(context, "Health") {
    private val movingCard: LinearLayout
    private val movingText: TextView
    private val parkedContent: LinearLayout
    private val codesCard: LinearLayout
    private val misfireCard: LinearLayout
    private val trimsCard: LinearLayout
    private val batteryCard: LinearLayout
    private val tempsCard: LinearLayout
    private val lifetimeCard: LinearLayout
    private val ledgerCard: LinearLayout
    private val alertsCard: LinearLayout
    private var lastSnapshot: Snapshot? = null
    private var ledger: Ledger? = null

    init {
        val (scroll, content) = ScreenKit.scrollPage(context)
        body.addView(scroll)

        movingCard = Ui.card(context)
        movingText = Ui.text(context, "--", 24f, R.color.ink, bold = true)
        movingCard.addView(movingText)
        content.addView(movingCard)

        parkedContent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        content.addView(parkedContent)

        codesCard = sectionCard("Engine codes")
        parkedContent.addView(codesCard)
        parkedContent.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        misfireCard = sectionCard("Misfire counters")
        parkedContent.addView(misfireCard)
        parkedContent.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        trimsCard = sectionCard("Fuel trims")
        parkedContent.addView(trimsCard)
        parkedContent.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        batteryCard = sectionCard("Battery")
        parkedContent.addView(batteryCard)
        parkedContent.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        tempsCard = sectionCard("Temperatures & AC")
        parkedContent.addView(tempsCard)
        parkedContent.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        lifetimeCard = sectionCard("Lifetime")
        parkedContent.addView(lifetimeCard)
        parkedContent.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        ledgerCard = sectionCard("Service ledger")
        parkedContent.addView(ledgerCard)
        parkedContent.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        alertsCard = sectionCard("Recent alerts")
        parkedContent.addView(alertsCard)
    }

    private fun sectionCard(title: String): LinearLayout {
        val card = Ui.card(context)
        card.addView(Ui.text(context, title, 24f, R.color.ink, bold = true))
        card.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        return card
    }

    fun bind(snapshot: Snapshot?, service: CopilotService?) {
        updateStatus(snapshot)
        lastSnapshot = snapshot
        val driving = ScreenKit.isDriving(snapshot)
        movingCard.visibility = if (driving) View.VISIBLE else View.GONE
        parkedContent.visibility = if (driving) View.GONE else View.VISIBLE
        if (driving) {
            movingText.text = summaryText(snapshot)
            return
        }
        if (service != null && ledger == null) {
            ledger = Ledger(service.store().ledgerFile).apply { load() }
        }
        bindCodes(snapshot, service)
        bindMisfire(snapshot)
        bindTrims(snapshot)
        bindBattery(snapshot)
        bindTemps(snapshot)
        bindLifetime(snapshot)
        bindLedger(snapshot, service)
        bindAlerts(snapshot)
    }

    private fun summaryText(snapshot: Snapshot?): String {
        val dtc = snapshot?.dtcSummary
        val stored = dtc?.optJSONArray("stored")?.length() ?: 0
        val pending = dtc?.optJSONArray("pending")?.length() ?: 0
        val voltage = snapshot?.batteryVoltage?.let { Fmt.oneDecimal(it) + " V" } ?: "--"
        val ac = acState(snapshot)
        return "Engine: $stored codes · Battery $voltage · AC $ac" +
            if (pending > 0) " · $pending pending" else ""
    }

    private fun acState(snapshot: Snapshot?): String {
        val vent = snapshot?.ventCelsius ?: return "—"
        val cabin = snapshot?.cabinCelsius
        return when {
            cabin == null -> "vent ${Fmt.oneDecimal(vent)} °C"
            vent < cabin - 4 -> "cooling"
            vent > 14 && cabin > 27 -> "weak"
            else -> "off"
        }
    }

    private fun clearCard(card: LinearLayout) {
        while (card.childCount > 2) card.removeViewAt(2)
    }

    private fun bindCodes(snapshot: Snapshot?, service: CopilotService?) {
        clearCard(codesCard)
        val dtc = snapshot?.dtcSummary
        val stored = codesFrom(dtc?.optJSONArray("stored"))
        val pending = codesFrom(dtc?.optJSONArray("pending"))
        if (stored.isEmpty() && pending.isEmpty()) {
            codesCard.addView(Ui.text(context, "No codes reported", 20f, R.color.ink2))
        } else {
            stored.forEach { code ->
                codesCard.addView(codeRow(code, "Stored: ${DtcTable.phrase(context, code)}", "crit"))
            }
            pending.forEach { code ->
                codesCard.addView(codeRow(code, "Pending: ${DtcTable.phrase(context, code)}", "warn"))
            }
        }
        val ff = snapshot?.freezeFrame
        if (ff != null) {
            codesCard.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
            codesCard.addView(Ui.label(context, "FREEZE FRAME — ${ff.optString("dtc")}"))
            for (key in listOf("lod", "ect", "stft", "ltft", "map", "rpm", "spd", "thr")) {
                if (ff.has(key)) codesCard.addView(kvRow(key.uppercase(Locale.US), ff.optString(key)))
            }
        }
        codesCard.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))
        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val readButton = Ui.button(context, "Read codes", primary = false).apply {
            setOnClickListener { service?.sendJson("""{"cmd":"read_dtc"}""") }
        }
        val clearButton = Ui.button(context, "Clear codes", primary = false, danger = true).apply {
            setOnClickListener {
                if (ScreenKit.isDriving(snapshot)) {
                    ScreenKit.showLockedToast(context)
                } else {
                    ScreenKit.confirmDialog(
                        context,
                        title = "Clear codes?",
                        message = "Clearing erases evidence. Freeze frame is saved first.",
                        confirmLabel = "Clear codes",
                        danger = true
                    ) { service?.sendJson(com.copilot.amaze.proto.Proto.cmdClearDtc()) }
                }
            }
        }
        buttons.addView(readButton)
        buttons.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_16)))
        buttons.addView(clearButton)
        codesCard.addView(buttons)
        val reportButton = Ui.button(context, "Mechanic report", primary = false).apply {
            setOnClickListener { snapshot?.let { Reports.writeAndShare(context, it) } }
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = Ui.dimen(context, R.dimen.space_16)
            }
        }
        codesCard.addView(reportButton)
    }

    private fun codeRow(code: String, phrase: String, variant: String): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(Ui.chip(context, code, variant))
        row.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_12)))
        row.addView(Ui.text(context, phrase, 20f, R.color.ink))
        return row
    }

    private fun kvRow(key: String, value: String): LinearLayout {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.text(context, key, 15f, R.color.ink3).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(Ui.text(context, value, 20f, R.color.ink))
        return row
    }

    private fun codesFrom(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val code = arr.optString(i)
            if (code.isNotBlank()) out += code
        }
        return out
    }

    private fun bindMisfire(snapshot: Snapshot?) {
        clearCard(misfireCard)
        val misfire = snapshot?.misfire
        val cyl = misfire?.optJSONArray("cyl")
        if (cyl == null || cyl.length() == 0) {
            misfireCard.addView(Ui.text(context, "Not supported or no data", 20f, R.color.ink2))
            return
        }
        val curs = mutableListOf<Double>()
        for (i in 0 until cyl.length()) {
            val c = cyl.optJSONObject(i) ?: continue
            curs += c.optDouble("cur", 0.0)
        }
        val avg = if (curs.isEmpty()) 0.0 else curs.average()
        for (i in 0 until cyl.length()) {
            val c = cyl.optJSONObject(i) ?: continue
            val cur = c.optDouble("cur", 0.0)
            val ewma = c.optDouble("ewma", 0.0)
            val highlight = avg > 0 && cur > 2 * avg
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Ui.label(context, "CYL ${c.optInt("n")}"))
            val bar = BarView(context).apply {
                fraction = (cur.coerceAtMost(100.0) / 100.0).toFloat()
                fillColorRes = if (highlight) R.color.crit else R.color.ink2
                layoutParams = LinearLayout.LayoutParams(0, Ui.dimen(context, R.dimen.space_16), 1f).apply {
                    leftMargin = Ui.dimen(context, R.dimen.space_12)
                    rightMargin = Ui.dimen(context, R.dimen.space_12)
                }
            }
            row.addView(bar)
            row.addView(Ui.text(context, "cur ${cur.toInt()} / ewma ${Fmt.oneDecimal(ewma)}", 20f, R.color.ink))
            misfireCard.addView(row)
            misfireCard.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_8)))
        }
    }


    private fun bindTrims(snapshot: Snapshot?) {
        clearCard(trimsCard)
        val history = snapshot?.trimHistory ?: emptyList()
        val latest = history.lastOrNull()
        if (latest == null) {
            trimsCard.addView(Ui.text(context, "No trim samples yet", 20f, R.color.ink2))
            return
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(trimTile("IDLE", latest.optDouble("idle", Double.NaN), history.map { it.optDouble("idle", Double.NaN) }.filter { !it.isNaN() }))
        row.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.gutter)))
        row.addView(trimTile("CRUISE", latest.optDouble("cruise", Double.NaN), history.map { it.optDouble("cruise", Double.NaN) }.filter { !it.isNaN() }))
        trimsCard.addView(row)
    }

    private fun trimTile(label: String, value: Double, series: List<Double>): LinearLayout {
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            background = Ui.roundedStroke(context, R.color.surface_sunken, R.color.line, 16f)
            val pad = Ui.dimen(context, R.dimen.space_16)
            setPadding(pad, pad, pad, pad)
        }
        tile.addView(Ui.label(context, label))
        val valid = !value.isNaN()
        val text = if (!valid) "-- %" else (if (value >= 0) "+${Fmt.oneDecimal(value)}" else Fmt.oneDecimal(value)) + " %"
        val colorRes = when {
            !valid -> R.color.stale
            kotlin.math.abs(value) <= 5 -> R.color.good
            kotlin.math.abs(value) <= 10 -> R.color.warn_text
            else -> R.color.crit_text
        }
        tile.addView(Ui.text(context, text, 32f, colorRes, bold = true))
        val spark = SparkView(context).apply {
            values = series
            bandLow = -5.0
            bandHigh = 5.0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dimen(context, R.dimen.space_48)
            )
        }
        tile.addView(spark)
        return tile
    }

    private fun bindBattery(snapshot: Snapshot?) {
        clearCard(batteryCard)
        val voltage = snapshot?.batteryVoltage
        batteryCard.addView(
            kvRow("CHARGING", if (voltage == null) "-- V" else "${Fmt.oneDecimal(voltage)} V")
        )
        val cranks = snapshot?.cranks ?: emptyList()
        val last = cranks.lastOrNull()
        batteryCard.addView(
            kvRow("LAST CRANK", if (last?.vmin == null) "--" else "${Fmt.oneDecimal(last.vmin)} V" +
                (last.durationMs?.let { " · ${it} ms" } ?: ""))
        )
        if (cranks.isNotEmpty()) {
            val spark = SparkView(context).apply {
                values = cranks.mapNotNull { it.vmin }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.dimen(context, R.dimen.space_48)
                ).apply { topMargin = Ui.dimen(context, R.dimen.space_12) }
            }
            batteryCard.addView(spark)
        }
        val chargingAlert = snapshot?.alerts?.lastOrNull { it.id.startsWith("CHARGING") }
        if (chargingAlert != null) {
            batteryCard.addView(Ui.text(context, chargingAlert.message, 20f, R.color.ink2))
        }
    }

    private fun bindTemps(snapshot: Snapshot?) {
        clearCard(tempsCard)
        tempsCard.addView(kvRow("VENT", tempText(snapshot?.ventCelsius)))
        tempsCard.addView(kvRow("CABIN", tempText(snapshot?.cabinCelsius)))
        tempsCard.addView(kvRow("OUTSIDE", tempText(snapshot?.outsideCelsius)))
        tempsCard.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        val chip = Ui.chip(context, "AC: ${acState(snapshot)}", if (acState(snapshot) == "weak") "warn" else "good")
        tempsCard.addView(chip)
    }

    private fun tempText(v: Double?): String = if (v == null) "-- °C" else "${Fmt.oneDecimal(v)} °C"

    private fun bindLifetime(snapshot: Snapshot?) {
        clearCard(lifetimeCard)
        val life = snapshot?.lifetime
        if (life == null) {
            lifetimeCard.addView(Ui.text(context, "No LIFETIME line yet", 20f, R.color.ink2))
            return
        }
        fun num(key: String): Double? = if (life.has(key)) life.optDouble(key) else null
        val engH = num("eng_h")
        val idleH = num("idle_h")
        val idlePct = if (engH != null && engH > 0 && idleH != null) idleH / engH * 100 else null
        lifetimeCard.addView(kvRow("ENGINE HOURS", Fmt.oneDecimal(engH)))
        lifetimeCard.addView(kvRow("IDLE HOURS", Fmt.oneDecimal(idleH) + if (idlePct != null) " (${idlePct.toInt()} %)" else ""))
        lifetimeCard.addView(kvRow("TOTAL KM", Fmt.distanceKm(num("total_km"))))
        lifetimeCard.addView(kvRow("COLD STARTS", fmtInt(num("cold_starts"))))
        lifetimeCard.addView(kvRow("SHORT TRIPS", fmtInt(num("short_trips"))))
        lifetimeCard.addView(kvRow("CLUTCH HEAT LIFE", (num("clutch_kj_life")?.toInt()?.toString() ?: "--") + " kJ"))
    }

    private fun fmtInt(v: Double?): String = v?.toInt()?.toString() ?: "--"


    private fun bindLedger(snapshot: Snapshot?, service: CopilotService?) {
        clearCard(ledgerCard)
        val current = ledger ?: run {
            ledgerCard.addView(Ui.text(context, "No service history yet", 20f, R.color.ink2))
            return
        }
        val totalKm = snapshot?.lifetime?.optDouble("total_km")
        val engH = snapshot?.lifetime?.optDouble("eng_h")
        val idleH = snapshot?.lifetime?.optDouble("idle_h")
        val idlePct = if (engH != null && engH > 0 && idleH != null) idleH / engH * 100 else 0.0
        val severe = idlePct > 25 || shortTripFractionHigh(snapshot)
        val oilKmLimit = if (severe) 5000.0 else 10000.0
        val oilMonthsLimit = if (severe) 6 else 12
        ledgerCard.addView(
            ledgerRow("Oil", current.oilDate, kmSince(current.oilKm, totalKm), oilKmLimit, current.oilDate, oilMonthsLimit)
        )
        ledgerCard.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        ledgerCard.addView(Ui.text(context, "Severe use: ${if (severe) "yes" else "no"} (idle ${idlePct.toInt()} %)", 20f, R.color.ink2))
        ledgerCard.addView(kvRow("AIR FILTER", ledgerText(current.airFilterDate, current.airFilterKm, totalKm)))
        ledgerCard.addView(kvRow("COOLANT", ledgerText(current.coolantDate, current.coolantKm, totalKm)))
        ledgerCard.addView(kvRow("BRAKE FLUID", current.brakeFluidDate ?: "—"))
        ledgerCard.addView(kvRow("BATTERY FITTED", current.batteryDate ?: "—"))
        val markOil = Ui.button(context, "Mark oil done today", primary = false).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = Ui.dimen(context, R.dimen.space_16)
            }
            setOnClickListener {
                if (ScreenKit.isDriving(snapshot)) {
                    ScreenKit.showLockedToast(context)
                    return@setOnClickListener
                }
                val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
                current.oilDate = today
                current.oilKm = totalKm
                current.save()
                bindLedger(snapshot, service)
            }
        }
        ledgerCard.addView(markOil)
    }

    private fun shortTripFractionHigh(snapshot: Snapshot?): Boolean {
        val life = snapshot?.lifetime ?: return false
        val cold = life.optDouble("cold_starts", 0.0)
        val shortTrips = life.optDouble("short_trips", 0.0)
        if (cold <= 0) return false
        return shortTrips / cold > 0.4
    }

    private fun kmSince(sinceKm: Double?, totalKm: Double?): Double? =
        if (sinceKm != null && totalKm != null) totalKm - sinceKm else null

    private fun ledgerText(date: String?, sinceKmAtRecord: Double?, totalKm: Double?): String {
        val since = kmSince(sinceKmAtRecord, totalKm)
        return "${date ?: "—"}" + if (since != null) " · +${Fmt.distanceKm(since)} km" else ""
    }


    private fun ledgerRow(
        name: String,
        date: String?,
        sinceKm: Double?,
        limitKm: Double,
        dateForMonths: String?,
        limitMonths: Int
    ): LinearLayout {
        val row = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(Ui.text(context, "$name — ${date ?: "—"}", 20f, R.color.ink, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val due = isDue(sinceKm, limitKm, dateForMonths, limitMonths)
        head.addView(Ui.chip(context, if (due) "Due" else "OK", if (due) "warn" else "good"))
        row.addView(head)
        row.addView(
            Ui.text(
                context,
                if (sinceKm == null) "Odometer not recorded" else "+${Fmt.distanceKm(sinceKm)} km since last change",
                15f, R.color.ink3
            )
        )
        return row
    }

    private fun isDue(sinceKm: Double?, limitKm: Double, date: String?, limitMonths: Int): Boolean {
        if (sinceKm != null && sinceKm >= limitKm) return true
        if (date != null) {
            val parsed = runCatching {
                SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date)
            }.getOrNull() ?: return false
            val months = ((System.currentTimeMillis() - parsed.time) / (30.44 * 24 * 3600 * 1000)).toInt()
            if (months >= limitMonths) return true
        }
        return false
    }

    private fun bindAlerts(snapshot: Snapshot?) {
        clearCard(alertsCard)
        val alerts = snapshot?.alerts ?: emptyList()
        if (alerts.isEmpty()) {
            alertsCard.addView(Ui.text(context, "No alerts yet", 20f, R.color.ink2))
            return
        }
        alerts.takeLast(20).reversed().forEach { alert ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = Ui.dimen(context, R.dimen.touch_min)
            }
            val dotColor = when (alert.priority) {
                1 -> R.color.crit
                2 -> R.color.warn
                else -> R.color.info
            }
            val dot = View(context).apply {
                val s = Ui.dimen(context, R.dimen.space_8)
                layoutParams = LinearLayout.LayoutParams(s, s).apply {
                    rightMargin = Ui.dimen(context, R.dimen.space_12)
                }
                background = Ui.roundedFill(context, dotColor, 999f)
            }
            row.addView(dot)
            val time = SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date(alert.receivedElapsedMs))
            row.addView(Ui.text(context, "$time  ${alert.message.ifBlank { alert.id }}", 20f, R.color.ink))
            alertsCard.addView(row)
        }
    }
}

