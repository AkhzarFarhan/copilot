package com.copilot.amaze.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.state.AppSideState
import com.copilot.amaze.state.FocusMode
import com.copilot.amaze.state.Snapshot
import java.util.Locale

/**
 * Drive screen per UI spec §5.1: gear card (26%) · Focus panel (40%) ·
 * tiles (34%), bottom trip strip, and empty states. Redrawn only from
 * snapshots (≤5 Hz); values never freeze because Snapshot nulls stale data.
 */
class DriveView(context: Context) : LinearLayout(context) {
    var onOledPage: ((Int) -> Unit)? = null

    private lateinit var gearCard: LinearLayout
    private lateinit var gearDigit: TextView
    private lateinit var shiftChip: TextView
    private lateinit var focusCard: LinearLayout
    private lateinit var focusLabel: TextView
    private lateinit var focusHero: TextView
    private lateinit var focusHeroUnit: TextView
    private lateinit var focusBody: TextView
    private lateinit var focusChip: TextView
    private lateinit var focusGauge: GaugeView
    private lateinit var focusBar: BarView
    private lateinit var focusBarValue: TextView
    private lateinit var focusFooter: TextView
    private lateinit var coolantValue: TextView
    private lateinit var coolantState: TextView
    private lateinit var coolantBand: CoolantBandView
    private lateinit var tripAvgValue: TextView
    private lateinit var gradeValue: TextView
    private lateinit var batteryValue: TextView
    private lateinit var bottomTrip: TextView
    private lateinit var brakeBar: BarView
    private lateinit var brakeBarValue: TextView
    private lateinit var oledButton: TextView
    private lateinit var emptyState: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var emptySub: TextView
    private lateinit var mainRow: LinearLayout

    private var lastMode: FocusMode = FocusMode.EFFICIENCY
    private var steepestClimb: Double? = null
    private var oledPage = 0
    private var lastSnapshot: Snapshot? = null

    init {
        orientation = VERTICAL
        buildUi()
    }

    private fun buildUi() {
        mainRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        gearCard = buildGearCard()
        focusCard = buildFocusCard()
        val tiles = buildTilesColumn()
        val gutter = Ui.dimen(context, R.dimen.gutter)
        mainRow.addView(gearCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.26f))
        mainRow.addView(space(gutter), LinearLayout.LayoutParams(gutter, ViewGroup.LayoutParams.MATCH_PARENT))
        mainRow.addView(focusCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.40f))
        mainRow.addView(space(gutter), LinearLayout.LayoutParams(gutter, ViewGroup.LayoutParams.MATCH_PARENT))
        mainRow.addView(tiles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.34f))
        addView(mainRow)

        addView(buildBottomStrip())

        emptyState = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_drive)
            setColorFilter(Ui.color(context, R.color.stale))
            val s = Ui.dimen(context, R.dimen.space_48) * 2
            layoutParams = LinearLayout.LayoutParams(s, s).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        emptyText = Ui.text(context, "Waiting for ESP32…", 24f, R.color.ink2)
        emptySub = Ui.text(context, "", 15f, R.color.ink3)
        emptyState.addView(icon)
        emptyState.addView(spacer(Ui.dimen(context, R.dimen.space_16)))
        emptyState.addView(emptyText)
        emptyState.addView(emptySub)
        addView(emptyState, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun buildGearCard(): LinearLayout {
        val card = Ui.card(context)
        gearDigit = Ui.text(context, "–", 168f, R.color.ink, bold = true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        shiftChip = Ui.chip(context, "", "neutral").apply {
            visibility = View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        card.addView(gearDigit)
        card.addView(shiftChip)
        return card
    }

    private fun buildFocusCard(): LinearLayout {
        val card = Ui.card(context)
        focusLabel = Ui.label(context, "EFFICIENCY")
        val heroRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        focusHero = Ui.text(context, "--", 72f, R.color.ink, bold = true)
        focusHeroUnit = Ui.text(context, "", 28f, R.color.ink2, bold = true).apply {
            setPadding(Ui.dimen(context, R.dimen.space_8), 0, 0, Ui.dimen(context, R.dimen.space_8))
        }
        heroRow.addView(focusHero)
        heroRow.addView(focusHeroUnit)
        focusBody = Ui.text(context, "", 20f, R.color.ink2)
        focusChip = Ui.chip(context, "", "neutral").apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        focusGauge = GaugeView(context).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val barRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        focusBar = BarView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, Ui.dimen(context, R.dimen.space_16), 1f)
        }
        focusBarValue = Ui.text(context, "", 20f, R.color.ink, bold = true).apply {
            setPadding(Ui.dimen(context, R.dimen.space_12), 0, 0, 0)
        }
        barRow.addView(focusBar)
        barRow.addView(focusBarValue)
        focusFooter = Ui.text(context, "", 20f, R.color.ink2)
        card.addView(focusLabel)
        card.addView(heroRow)
        card.addView(focusBody)
        card.addView(focusChip)
        card.addView(focusGauge)
        card.addView(barRow)
        card.addView(focusFooter)
        focusBarRow = barRow
        return card
    }

    private lateinit var focusBarRow: LinearLayout

    private fun buildTilesColumn(): LinearLayout {
        val column = LinearLayout(context).apply { orientation = VERTICAL }
        val gutter = Ui.dimen(context, R.dimen.gutter)

        val coolantCard = Ui.card(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.31f)
        }
        val coolantHead = LinearLayout(context).apply { orientation = HORIZONTAL }
        coolantHead.addView(Ui.label(context, "COOLANT"))
        coolantHead.addView(space(0))
        coolantState = Ui.text(context, "--", 15f, R.color.stale, bold = true).apply {
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        coolantHead.addView(coolantState)
        coolantValue = Ui.text(context, "-- °C", 48f, R.color.ink, bold = true)
        coolantBand = CoolantBandView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dimen(context, R.dimen.space_16))
        }
        coolantCard.addView(coolantHead)
        coolantCard.addView(coolantValue)
        coolantCard.addView(coolantBand)
        column.addView(coolantCard)
        column.addView(space(gutter))

        val tripTile = tileCard("TRIP AVG", "km/L")
        tripAvgValue = tripTile.second
        val gradeTile = tileCard("GRADE", "°")
        gradeValue = gradeTile.second
        val batteryTile = tileCard("BATTERY", "V")
        batteryValue = batteryTile.second
        listOf(tripTile.first, gradeTile.first, batteryTile.first).forEachIndexed { index, card ->
            column.addView(card)
            if (index < 2) column.addView(space(gutter))
        }
        return column
    }

    private fun tileCard(labelText: String, unit: String): Pair<LinearLayout, TextView> {
        val card = Ui.card(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        card.addView(Ui.label(context, labelText))
        val value = Ui.text(context, "-- $unit", 32f, R.color.ink, bold = true)
        card.addView(value)
        return card to value
    }


    private fun buildBottomStrip(): LinearLayout {
        val strip = Ui.card(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dimen(context, R.dimen.bottom_strip_height)
            ).apply { topMargin = Ui.dimen(context, R.dimen.gutter) }
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = Ui.dimen(context, R.dimen.space_24)
            setPadding(padH, 0, padH, 0)
        }
        bottomTrip = Ui.text(context, "--", 22f, R.color.ink, bold = true)
        val brakeWrap = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = Ui.dimen(context, R.dimen.space_16)
                rightMargin = Ui.dimen(context, R.dimen.space_16)
            }
        }
        brakeBar = BarView(context).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dimen(context, R.dimen.space_48) * 4, Ui.dimen(context, R.dimen.space_16))
        }
        brakeBarValue = Ui.text(context, "", 20f, R.color.ink, bold = true).apply {
            setPadding(Ui.dimen(context, R.dimen.space_8), 0, 0, 0)
        }
        brakeWrap.addView(brakeBar)
        brakeWrap.addView(brakeBarValue)
        brakeWrapView = brakeWrap

        oledButton = Ui.button(context, "OLED ▸ 1", primary = false).apply {
            setOnClickListener {
                oledPage = (oledPage + 1) % 3
                text = "OLED ▸ ${(oledPage + 1) % 3}"
                onOledPage?.invoke(oledPage)
            }
        }
        strip.addView(bottomTrip)
        strip.addView(brakeWrap)
        strip.addView(oledButton)
        return strip
    }

    private lateinit var brakeWrapView: LinearLayout

    fun bind(snapshot: Snapshot?, appSide: AppSideState?, oledPageCurrent: Int) {
        oledPage = oledPageCurrent
        oledButton.text = "OLED ▸ ${(oledPage + 1) % 3}"
        lastSnapshot = snapshot
        if (snapshot == null || !snapshot.esp32Connected) {
            showEmpty(snapshot)
            return
        }
        if (!snapshot.obdConnected && snapshot.speedCorrected == null && snapshot.rpm == null) {
            showEmpty(snapshot)
            return
        }
        emptyState.visibility = View.GONE
        mainRow.visibility = View.VISIBLE
        refresh(snapshot, appSide)
    }

    private fun showEmpty(snapshot: Snapshot?) {
        mainRow.visibility = View.GONE
        emptyState.visibility = View.VISIBLE
        if (snapshot == null || !snapshot.esp32Connected) {
            emptyText.text = "Waiting for ESP32…"
            emptySub.text = "Connect the ESP32 over USB."
        } else {
            emptyText.text = "ESP32 connected — waiting for engine data"
            val elm = snapshot.diag?.optString("elm", "")
            emptySub.text = when {
                elm == "connecting" -> "Connecting to OBDII…"
                elm == "ecu_no_reply" -> "Car's computer not answering"
                elm == "lost" -> "OBD connection lost"
                else -> "Waiting for engine data…"
            }
        }
    }

    private fun refresh(s: Snapshot, appSide: AppSideState?) {
        // Gear card
        val gear = s.gear
        gearDigit.text = Fmt.gearText(gear)
        gearDigit.setTextColor(Ui.color(context, if (gear == null || gear == 0) R.color.stale else R.color.ink))
        val shift = s.shift
        val rec = s.recommendedGear
        if (shift == "UP" && rec != null) {
            shiftChip.text = "▲ $rec eco"
            shiftChip.visibility = View.VISIBLE
            restyleChip(shiftChip, "good")
        } else if (shift == "DOWN" && rec != null) {
            shiftChip.text = "▼ $rec"
            shiftChip.visibility = View.VISIBLE
            restyleChip(shiftChip, "warn")
        } else {
            shiftChip.visibility = View.INVISIBLE
        }

        // Tiles
        val (stateWord, stateColor) = Fmt.coolantState(s.coolant)
        coolantState.text = stateWord
        coolantState.setTextColor(Ui.color(context, stateColor))
        coolantValue.text = if (s.coolant == null) "-- °C" else "${s.coolant.toInt()} °C"
        coolantValue.setTextColor(Ui.color(context, if (s.coolant == null) R.color.stale else R.color.ink))
        coolantBand.value = s.coolant
        coolantBand.fanPeak = s.fanPeakCelsius

        val tripAvg = tripAverage(s)
        tripAvgValue.text = if (tripAvg == null) "-- km/L" else "${Fmt.oneDecimal(tripAvg)} km/L"
        gradeValue.text = if (s.grade == null) "-- °" else "${Fmt.signedOne(s.grade)}°"
        val voltage = s.batteryVoltage
        batteryValue.text = if (voltage == null) "-- V" else "${Fmt.oneDecimal(voltage)} V"
        batteryValue.setTextColor(
            Ui.color(
                context,
                when {
                    voltage == null -> R.color.stale
                    voltage < 12.0 && (s.rpm ?: 0.0) > 400 -> R.color.crit_text
                    voltage < 12.4 && (s.rpm ?: 0.0) > 400 -> R.color.warn_text
                    else -> R.color.ink
                }
            )
        )
        refreshFocus(s, appSide, tripAvg)
        refreshBottom(s)
    }


    private fun refreshFocus(s: Snapshot, appSide: AppSideState?, tripAvg: Double?) {
        val mode = lastMode
        focusLabel.text = modeLabel(mode)
        focusLabel.setTextColor(Ui.color(context, if (mode == FocusMode.COOLANT) R.color.crit_text else R.color.ink3))
        focusGauge.visibility = if (mode == FocusMode.COOLANT) View.VISIBLE else View.GONE
        focusHero.textSize = 72f
        focusHero.visibility = View.VISIBLE
        focusHeroUnit.visibility = View.VISIBLE
        focusBody.visibility = View.VISIBLE
        focusFooter.visibility = View.VISIBLE
        focusChip.visibility = View.GONE
        focusBarRow.visibility = View.GONE

        when (mode) {
            FocusMode.COOLANT -> {
                focusHero.visibility = View.GONE
                focusHeroUnit.visibility = View.GONE
                focusBody.visibility = View.GONE
                focusFooter.visibility = View.GONE
                focusGauge.value = s.coolant
                focusGauge.fanPeak = s.fanPeakCelsius
                val cause = coolantCause(s)
                focusChip.text = cause.first
                restyleChip(focusChip, cause.second)
                focusChip.visibility = View.VISIBLE
            }
            FocusMode.ROAD_AHEAD -> {
                val dist = CopilotService.instance?.focusMode()?.roadAheadDistanceM(s.nowElapsedMs)
                focusHero.text = if (dist == null) "--" else dist.toString()
                focusHeroUnit.text = "m"
                focusHero.setTextColor(Ui.color(context, R.color.ink))
                focusBody.text = "Speed breaker ahead"
                focusChip.text = "Slow down"
                restyleChip(focusChip, "warn")
                focusChip.visibility = View.VISIBLE
            }
            FocusMode.DESCENT -> {
                focusHero.text = if (s.grade == null) "--" else Fmt.signedOne(s.grade)
                focusHeroUnit.text = "°"
                focusHero.setTextColor(Ui.color(context, R.color.ink))
                focusBody.text = "Brake heat"
                focusBarRow.visibility = View.VISIBLE
                val brake = s.brakeIndex ?: 0.0
                focusBar.fraction = (brake / 100.0).toFloat()
                focusBar.fillColorRes = Fmt.brakeColorRes(s.brakeIndex)
                focusBarValue.text = brake.toInt().toString()
                val gear = s.gear
                val advice = when {
                    gear == null -> "Use a lower gear"
                    gear >= 4 || gear == -1 -> "Use ${Fmt.ordinal(3)} gear"
                    else -> "Engine braking in ${Fmt.ordinal(gear)}"
                }
                focusChip.text = advice
                restyleChip(focusChip, if (gear != null && (gear >= 4 || gear == -1)) "warn" else "good")
                focusChip.visibility = View.VISIBLE
            }
            FocusMode.CLIMB -> {
                val grade = s.grade
                if (grade != null) {
                    val current = steepestClimb
                    steepestClimb = if (current == null || grade > current) grade else current
                }
                focusHero.text = if (grade == null) "--" else Fmt.signedOne(grade)
                focusHeroUnit.text = "°"
                focusHero.setTextColor(Ui.color(context, R.color.ink))
                focusBody.text = if (steepestClimb == null) "" else "Steepest so far ${Fmt.signedOne(steepestClimb)}°"
                if (s.shift == "DOWN") {
                    focusChip.text = "▼ ${s.recommendedGear ?: ""} · lugging"
                    restyleChip(focusChip, "warn")
                } else {
                    val g = s.gear
                    focusChip.text = if (g != null && g > 0) "${Fmt.ordinal(g)} · right gear" else "Right gear"
                    restyleChip(focusChip, "good")
                }
                focusChip.visibility = View.VISIBLE
            }
            FocusMode.IDLE -> {
                val cost = appSide?.currentStopCostRupees ?: 0.0
                val stopMs = appSide?.currentStopStartedMs ?: 0L
                val stopSec = if (stopMs > 0) (s.nowElapsedMs - stopMs) / 1000.0 else 0.0
                val todayIdle = appSide?.todayIdleSeconds(s.idleSeconds) ?: (s.idleSeconds ?: 0.0)
                val todayCost = appSide?.todayIdleCostRupees ?: 0.0
                focusHero.text = Fmt.moneyOne(cost)
                focusHeroUnit.text = ""
                focusHero.setTextColor(Ui.color(context, R.color.ink))
                focusBody.text = "this stop · ${Fmt.duration(stopSec)} · ${Fmt.oneDecimal((appSide?.currentStopLitres ?: 0.0) * 1000)} mL\n" +
                    "${Fmt.idleCostPerMinute(s.fuelLph, s.price)} per minute at idle\n" +
                    "Today: ${Fmt.durationWords(todayIdle)} idling · ${Fmt.money(todayCost)}"
            }
            FocusMode.EFFICIENCY -> refreshEfficiency(s, tripAvg)
        }
        if (mode != FocusMode.COOLANT) focusFooter.text = footerText(s)
        if (mode != FocusMode.CLIMB) steepestClimb = null
    }


    private fun refreshEfficiency(s: Snapshot, tripAvg: Double?) {
        if (s.fuelCut == true) {
            focusHero.text = "FUEL CUT"
            focusHero.textSize = 48f
            focusHero.setTextColor(Ui.color(context, R.color.good))
            focusHeroUnit.text = ""
            focusBody.text = "0.0 L/h"
            focusBarRow.visibility = View.GONE
            return
        }
        focusHero.textSize = 72f
        focusHero.setTextColor(Ui.color(context, R.color.ink))
        focusHero.text = if (s.kmPerLitre == null) "--" else Fmt.oneDecimal(s.kmPerLitre)
        focusHeroUnit.text = "km/L"
        val perKm = Fmt.moneyPerKm(s.price, s.kmPerLitre)
        focusBody.text = buildString {
            append("$perKm per km")
            val zeroKm = s.cutKm
            if (zeroKm != null && zeroKm > 0) append("\n+${Fmt.oneDecimal(zeroKm)} km on zero fuel this trip")
            if (tripAvg != null) append("\ntrip avg ${Fmt.oneDecimal(tripAvg)} km/L")
        }
        val kml = s.kmPerLitre
        if (kml != null) {
            focusBarRow.visibility = View.VISIBLE
            focusBar.fraction = (kml / 30.0).toFloat().coerceIn(0f, 1f)
            focusBar.fillColorRes = if (tripAvg != null && kml >= tripAvg) R.color.good else R.color.ink2
            focusBar.markerFraction = tripAvg?.let { (it / 30.0).toFloat().coerceIn(0f, 1f) }
            focusBarValue.text = ""
        } else {
            focusBarRow.visibility = View.GONE
        }
    }

    private fun refreshBottom(s: Snapshot) {
        val cost = s.tripCostRupees
        val km = s.tripKm
        bottomTrip.text = if (cost == null && km == null) "--" else
            "${Fmt.money(cost)} · ${Fmt.distanceKm(km)} km"
        val brake = s.brakeIndex ?: 0.0
        val showBrake = brake >= 20 && lastMode != FocusMode.DESCENT
        brakeWrapView.visibility = if (showBrake) View.VISIBLE else View.GONE
        if (showBrake) {
            brakeBar.fraction = (brake / 100.0).toFloat()
            brakeBar.fillColorRes = Fmt.brakeColorRes(s.brakeIndex)
            brakeBarValue.text = brake.toInt().toString()
        }
    }

    private fun footerText(s: Snapshot): String {
        val speed = Fmt.intRounded(s.speedCorrected)
        val rpm = s.rpm
        return if (rpm == null) "$speed km/h" else "$speed km/h · ${String.format(Locale.US, "%,.0f", rpm)} rpm"
    }

    private fun tripAverage(s: Snapshot): Double? {
        val km = s.tripKm ?: return null
        val litres = s.tripLitres ?: return null
        if (litres < 0.05) return null
        return km / litres
    }

    private fun modeLabel(mode: FocusMode): String = when (mode) {
        FocusMode.COOLANT -> "COOLANT"
        FocusMode.ROAD_AHEAD -> "ROAD AHEAD"
        FocusMode.DESCENT -> "DESCENT"
        FocusMode.CLIMB -> "CLIMB"
        FocusMode.IDLE -> "IDLE"
        FocusMode.EFFICIENCY -> "EFFICIENCY"
    }

    private fun coolantCause(s: Snapshot): Pair<String, String> {
        val c = s.coolant
        return when {
            c != null && c >= 103 -> "Coolant critical" to "crit"
            c != null && c >= 100 -> "Coolant very hot" to "warn"
            s.alerts.any { it.id == "FAN_NOT_RUNNING" } -> "Fan may not be running" to "warn"
            s.alerts.any { it.id == "OVERHEAT_HIGHWAY" } -> "Overheating at speed" to "warn"
            else -> "Coolant critical" to "crit"
        }
    }

    private fun restyleChip(chip: TextView, variant: String) {
        val (fill, txt) = when (variant) {
            "good" -> R.color.good_tint to R.color.good
            "warn" -> R.color.warn_tint to R.color.warn_text
            "crit" -> R.color.crit_tint to R.color.crit_text
            "info" -> R.color.info_tint to R.color.info
            else -> R.color.surface_sunken to R.color.ink2
        }
        chip.background = Ui.roundedStroke(context, fill, fill, 999f)
        chip.setTextColor(Ui.color(context, txt))
    }

    private fun space(px: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(px, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun spacer(px: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px)
    }

    fun setFocusMode(mode: FocusMode) {
        lastMode = mode
        lastSnapshot?.let { snap ->
            focusLabel.text = modeLabel(mode)
        }
    }


    /** Coolant mini-band: 40–120 °C track with warn/crit zones, marker dot, fan-peak tick. */
    class CoolantBandView(context: Context) : View(context) {
        var value: Double? = null
            set(v) { field = v; invalidate() }
        var fanPeak: Double? = null
            set(v) { field = v; invalidate() }

        private val trackPaint = Ui.fillPaint(context, R.color.line)
        private val warnPaint = Ui.fillPaint(context, R.color.warn)
        private val critPaint = Ui.fillPaint(context, R.color.crit)
        private val dotPaint = Ui.fillPaint(context, R.color.ink)
        private val ringPaint = Ui.strokePaint(context, R.color.surface, 2.5f)
        private val tickPaint = Ui.strokePaint(context, R.color.ink3, 2f)
        private val rect = android.graphics.RectF()

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val radius = h / 2f
            fun xFor(temp: Double): Float =
                (w * (((temp - 40.0) / 80.0).coerceIn(0.0, 1.0))).toFloat()
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, radius, radius, trackPaint)
            rect.set(xFor(100.0), 0f, xFor(103.0), h)
            canvas.drawRoundRect(rect, radius, radius, warnPaint)
            rect.set(xFor(103.0), 0f, w, h)
            canvas.drawRoundRect(rect, radius, radius, critPaint)
            fanPeak?.let { peak ->
                if (peak in 40.0..120.0) {
                    val x = xFor(peak)
                    canvas.drawLine(x, -2f, x, h + 2f, tickPaint)
                }
            }
            value?.let { v ->
                val x = xFor(v)
                dotPaint.color = Ui.color(context, Fmt.coolantColorRes(v))
                val r = Ui.dp(context, 8f)
                canvas.drawCircle(x, h / 2f, r, dotPaint)
                canvas.drawCircle(x, h / 2f, r, ringPaint)
            }
        }
    }
}

