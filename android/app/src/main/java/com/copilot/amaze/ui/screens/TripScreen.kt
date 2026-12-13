package com.copilot.amaze.ui.screens

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R
import com.copilot.amaze.data.TripHistory
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.Fmt
import com.copilot.amaze.ui.Ui

/** Trip screen (§9.5): tile grid, chips, trip history, fill-up wizard, Reset trip. */
class TripScreen(context: Context) : ScreenHost(context, "Trip") {
    private val tiles = mutableMapOf<String, TextView>()
    private val captions = mutableMapOf<String, TextView>()
    private val luggingChip: TextView
    private val harshAccelChip: TextView
    private val harshBrakeChip: TextView
    private val historyList: LinearLayout
    private val resetButton: TextView
    private val resetFeedback: ScreenKit.Feedback
    private val lockNote: TextView
    private var lastSnapshot: Snapshot? = null

    init {
        val (scroll, content) = ScreenKit.scrollPage(context)
        body.addView(scroll)
        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val rows = listOf(
            listOf("Distance" to "km", "Fuel used" to "L", "Cost" to "₹"),
            listOf("Average" to "km/L", "Duration" to "", "Idle" to ""),
            listOf("Fuel cut" to "%", "Clutch heat" to "kJ", "Max coolant" to "°C")
        )
        rows.forEachIndexed { rowIndex, row ->
            val rowView = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEachIndexed { colIndex, (label, unit) ->
                val (card, value, caption) = tile(label, unit)
                tiles[label] = value
                captions[label] = caption
                rowView.addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (colIndex < 2) rowView.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.gutter)))
            }
            grid.addView(rowView)
            if (rowIndex < 2) grid.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))
        }
        content.addView(grid)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))

        val chipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        luggingChip = Ui.chip(context, "Lugging 0", "neutral")
        harshAccelChip = Ui.chip(context, "Harsh accel 0", "neutral")
        harshBrakeChip = Ui.chip(context, "Harsh braking 0", "neutral")
        listOf(luggingChip, harshAccelChip, harshBrakeChip).forEachIndexed { index, chip ->
            chipRow.addView(chip)
            if (index < 2) chipRow.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_8)))
        }
        content.addView(chipRow)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))

        val historyCard = Ui.card(context)
        historyCard.addView(Ui.text(context, "Trip history", 24f, R.color.ink, bold = true))
        historyList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        historyCard.addView(historyList)
        content.addView(historyCard)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))

        lockNote = ScreenKit.lockedText(context).apply { visibility = View.GONE }
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val fillButton = Ui.button(context, "Fill up", primary = false).apply {
            setOnClickListener { showFillWizard() }
        }
        resetButton = Ui.button(context, "Reset trip", primary = false).apply {
            setOnClickListener { confirmResetTrip() }
        }
        resetFeedback = ScreenKit.Feedback(context, resetButton)
        actions.addView(fillButton)
        actions.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_16)))
        actions.addView(resetButton)
        content.addView(actions)
        content.addView(lockNote)
        refreshHistory()
    }

    private fun tile(label: String, unit: String): Triple<LinearLayout, TextView, TextView> {
        val card = Ui.card(context)
        card.addView(Ui.label(context, label))
        val value = Ui.text(context, "-- $unit", 48f, R.color.ink, bold = true)
        val caption = Ui.text(context, "", 15f, R.color.ink3)
        card.addView(value)
        card.addView(caption)
        return Triple(card, value, caption)
    }

    fun bind(snapshot: Snapshot?, service: CopilotService?) {
        updateStatus(snapshot)
        lastSnapshot = snapshot
        val appSide = service?.appSideState()
        val driving = ScreenKit.isDriving(snapshot)
        lockNote.visibility = if (driving) View.VISIBLE else View.GONE
        resetButton.alpha = if (driving) 0.4f else 1f

        val km = snapshot?.tripKm
        val litres = snapshot?.tripLitres
        val cost = snapshot?.tripCostRupees
        tiles["Distance"]?.text = if (km == null) "-- km" else "${Fmt.distanceKm(km)} km"
        tiles["Fuel used"]?.text = if (litres == null) "-- L" else "${Fmt.oneDecimal(litres)} L"
        tiles["Cost"]?.text = if (cost == null) "--" else Fmt.money(cost)
        captions["Cost"]?.text = if (km != null && km > 0 && cost != null) "₹${Fmt.oneDecimal(cost / km)} per km" else ""
        val avg = if (km != null && litres != null && litres > 0) km / litres else null
        tiles["Average"]?.text = if (avg == null) "-- km/L" else "${Fmt.oneDecimal(avg)} km/L"
        tiles["Duration"]?.text = durationText(snapshot)
        tiles["Idle"]?.text = Fmt.durationWords(snapshot?.idleSeconds)
        captions["Idle"]?.text = idleLitresText(snapshot)
        val cutPercent = fuelCutPercent(snapshot)
        tiles["Fuel cut"]?.text = if (cutPercent == null) "-- %" else "${cutPercent.toInt()} %"
        val clutch = snapshot?.clutchKj
        tiles["Clutch heat"]?.text = if (clutch == null) "-- kJ" else "${clutch.toInt()} kJ"
        captions["Clutch heat"]?.text =
            if (clutch != null && km != null && km > 0) "${Fmt.oneDecimal(clutch / km)} kJ/km" else ""
        val maxCoolant = appSide?.maxCoolantCelsius ?: snapshot?.coolant
        tiles["Max coolant"]?.text = if (maxCoolant == null) "-- °C" else "${maxCoolant.toInt()} °C"

        updateChip(luggingChip, "Lugging", appSide?.luggingCount ?: 0)
        updateChip(harshAccelChip, "Harsh accel", appSide?.harshAccelCount ?: 0)
        updateChip(harshBrakeChip, "Harsh braking", appSide?.harshBrakeCount ?: 0)
        resetFeedback.onSnapshot(snapshot != null)
    }

    fun release() {
        resetFeedback.release()
    }

    private fun updateChip(chip: TextView, label: String, count: Int) {
        chip.text = "$label $count"
        val variant = if (count > 0) "warn" else "neutral"
        val swapped = Ui.chip(context, chip.text.toString(), variant)
        chip.background = swapped.background
        chip.setTextColor(swapped.currentTextColor)
    }

    private fun durationText(snapshot: Snapshot?): String {
        val km = snapshot?.tripKm ?: return "--"
        val speed = snapshot.speedCorrected ?: return "--"
        if (speed <= 0) return "--"
        return Fmt.duration(km / speed * 3600.0)
    }

    private fun idleLitresText(snapshot: Snapshot?): String {
        val lph = snapshot?.fuelLph ?: return ""
        val idleS = snapshot.idleSeconds ?: return ""
        val litres = lph * idleS / 3600.0
        return if (litres > 0) "${Fmt.oneDecimal(litres)} L at idle" else ""
    }

    private fun fuelCutPercent(snapshot: Snapshot?): Double? {
        val cutKm = snapshot?.cutKm ?: return null
        val km = snapshot.tripKm ?: return null
        if (km <= 0) return 0.0
        return (cutKm / km * 100.0).coerceIn(0.0, 100.0)
    }

    private fun refreshHistory() {
        historyList.removeAllViews()
        val service = CopilotService.instance ?: return
        val rows = TripHistory.lastRows(service.store().tripsFile, 30)
        val realAvg = TripHistory.lastThreeFillsRealKmPerLitre(service.store().fillsFile)
        if (realAvg != null) {
            historyList.addView(
                Ui.text(context, "Real km/L (last 3 fills): ${Fmt.oneDecimal(realAvg)}", 15f, R.color.ink3)
            )
        }
        if (rows.isEmpty()) {
            historyList.addView(Ui.text(context, "No trips yet", 20f, R.color.ink3))
            return
        }
        rows.forEach { row ->
            val line = "${row.startTime} · ${Fmt.distanceKm(row.km)} km · ${Fmt.money(row.costRupees)} · " +
                (row.avgKmPerLitre?.let { "${Fmt.oneDecimal(it)} km/L" } ?: "-- km/L")
            historyList.addView(Ui.row(context, line, ""))
        }
    }


    private fun confirmResetTrip() {
        if (ScreenKit.isDriving(lastSnapshot)) {
            ScreenKit.showLockedToast(context)
            return
        }
        ScreenKit.confirmDialog(
            context,
            title = "Reset trip?",
            message = "Trip distance, fuel, cost and clutch heat return to zero. This cannot be undone.",
            confirmLabel = "Reset trip"
        ) {
            resetFeedback.begin()
            CopilotService.instance?.sendJson("""{"cmd":"reset_trip"}""")
        }
    }

    private fun showFillWizard() {
        if (ScreenKit.isDriving(lastSnapshot)) {
            ScreenKit.showLockedToast(context)
            return
        }
        val service = CopilotService.instance ?: return
        ScreenKit.confirmDialog(
            context,
            title = "Did you fill to full?",
            message = "Only full fills update the fuel correction. The fill is always recorded.",
            confirmLabel = "Yes, filled to full"
        ) {
            promptFillLitres(service, wasFull = true)
        }
    }

    private fun promptFillLitres(service: CopilotService, wasFull: Boolean) {
        ScreenKit.numericKeypad(
            context,
            title = "Litres added",
            initial = null,
            min = 0.1,
            max = 100.0,
            unit = "L"
        ) { litres ->
            promptFillPrice(service, wasFull, litres)
        }
    }

    private fun promptFillPrice(service: CopilotService, wasFull: Boolean, litres: Double) {
        val priceNow = snapshotPrice() ?: 105.0
        ScreenKit.numericKeypad(
            context,
            title = "Price per litre (₹)",
            initial = priceNow,
            min = 50.0,
            max = 200.0,
            unit = "₹"
        ) { price ->
            completeFill(service, wasFull, litres, price)
        }
    }

    private fun snapshotPrice(): Double? {
        val config = lastSnapshot?.config ?: return lastSnapshot?.price
        return if (config.has("price")) config.optDouble("price") else lastSnapshot?.price
    }

    private fun completeFill(service: CopilotService, wasFull: Boolean, litres: Double, price: Double) {
        val store = service.store()
        val oldCal = lastSnapshot?.config?.optDouble("fuel_cal", 1.0) ?: 1.0
        val result = com.copilot.amaze.data.FuelLedger.compute(
            oldCalibration = oldCal,
            litresAdded = litres,
            fuelSinceFillLitres = store.fuelSinceFillLitres,
            kmSinceFill = store.kmSinceFill,
            thisFillWasFull = wasFull,
            previousFillWasFull = store.previousFillWasFull
        )
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        service.recordFill(date, litres, price, store.kmSinceFill, wasFull)
        result.newCalibration?.let { newCal ->
            service.sendJson(com.copilot.amaze.proto.Proto.cmdSet("fuel_cal", newCal))
        }
        service.sendJson(com.copilot.amaze.proto.Proto.cmdSet("price", price))
        refreshHistory()
    }
}

