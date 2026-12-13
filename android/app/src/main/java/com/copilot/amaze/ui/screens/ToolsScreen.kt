package com.copilot.amaze.ui.screens

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R
import com.copilot.amaze.proto.Proto
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.state.AppSideState
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.Fmt
import com.copilot.amaze.ui.SegmentedControl
import com.copilot.amaze.ui.Ui
import kotlin.math.abs

/** Tools screen (§9.7 + §10.5 road memory): calibration, probes, speed helper, reboot. */
class ToolsScreen(context: Context) : ScreenHost(context, "Tools") {
    private val oledControl: SegmentedControl
    private val mountStatus: TextView
    private val gearStatus: TextView
    private val bandsText: TextView
    private val speedGps: TextView
    private val speedObd: TextView
    private val speedRatio: TextView
    private val useSpeedButton: TextView
    private val probesCard: LinearLayout
    private val roadCard: LinearLayout
    private val lockNote: TextView
    private var lastSnapshot: Snapshot? = null
    private var mountRunning = false
    private var gearRunning = false
    private var steadySinceMs: Long? = null
    private var steadyRatio: Double? = null
    private var lastGpsSpeed: Double? = null
    private var lastObdSpeed: Double? = null

    init {
        val (scroll, content) = ScreenKit.scrollPage(context)
        body.addView(scroll)

        val oledCard = actionCard("OLED page", "Gauges, trip or diagnostics on the dash display.")
        oledControl = SegmentedControl(context).apply {
            setItems(listOf("Gauges", "Trip", "Diagnostics"), 0)
            onSelect = { index, _ ->
                CopilotService.instance?.sendJson(Proto.cmdOledPage(index))
            }
        }
        oledCard.addView(oledControl)
        oledCard.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        content.addView(oledCard)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        val mountCard = actionCard("Mount calibration", "Start before an out-and-back drive; stop at the same spot after ≥ 0.5 km.")
        mountStatus = Ui.text(context, "Idle", 20f, R.color.ink2)
        mountCard.addView(mountStatus)
        mountCard.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        val mountButtons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        mountButtons.addView(Ui.button(context, "Start", primary = true).apply {
            setOnClickListener {
                mountRunning = true
                CopilotService.instance?.sendJson("""{"cmd":"cal_mount_start"}""")
                mountStatus.text = "Calibrating… drive out and back"
            }
        })
        mountButtons.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_16)))
        mountButtons.addView(Ui.button(context, "Stop", primary = false).apply {
            setOnClickListener {
                mountRunning = false
                CopilotService.instance?.sendJson("""{"cmd":"cal_mount_stop"}""")
                mountStatus.text = "Stopped — see Settings for phi_deg"
            }
        })
        mountCard.addView(mountButtons)
        content.addView(mountCard)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        val gearCard = actionCard("Gear calibration", "Cruise 3–5 s steadily in each gear above 10 km/h.")
        gearStatus = Ui.text(context, "Idle", 20f, R.color.ink2)
        bandsText = Ui.text(context, "", 20f, R.color.ink2)
        gearCard.addView(gearStatus)
        gearCard.addView(bandsText)
        gearCard.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        val gearButtons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        gearButtons.addView(Ui.button(context, "Start", primary = true).apply {
            setOnClickListener {
                gearRunning = true
                CopilotService.instance?.sendJson("""{"cmd":"cal_gear_start"}""")
                gearStatus.text = "Calibrating…"
            }
        })
        gearButtons.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_16)))
        gearButtons.addView(Ui.button(context, "Stop", primary = false).apply {
            setOnClickListener {
                gearRunning = false
                CopilotService.instance?.sendJson("""{"cmd":"cal_gear_stop"}""")
                gearStatus.text = "Stopped — bands below"
            }
        })
        gearCard.addView(gearButtons)
        content.addView(gearCard)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        val speedCard = actionCard("Speed calibration", "GPS vs OBD on a steady straight road (40–90 km/h, 10 s).")
        speedGps = Ui.text(context, "GPS -- km/h", 32f, R.color.ink, bold = true)
        speedObd = Ui.text(context, "OBD -- km/h", 32f, R.color.ink, bold = true)
        speedRatio = Ui.text(context, "Ratio --", 20f, R.color.ink2)
        speedCard.addView(speedGps)
        speedCard.addView(speedObd)
        speedCard.addView(speedRatio)
        speedCard.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        useSpeedButton = Ui.button(context, "Use this value", primary = true).apply {
            alpha = 0.4f
            setOnClickListener {
                val ratio = steadyRatio
                if (ratio != null) {
                    CopilotService.instance?.sendJson(Proto.cmdSet("speed_cal", ratio.coerceIn(0.8, 1.2)))
                }
            }
        }
        speedCard.addView(useSpeedButton)
        content.addView(speedCard)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        probesCard = actionCard(
            "Temperature probes",
            "Hold a probe in your hand: the one that warms up is that probe."
        )
        probesCard.addView(Ui.button(context, "Refresh probes", primary = false).apply {
            setOnClickListener { CopilotService.instance?.sendJson("""{"cmd":"ds_list"}""") }
        })
        content.addView(probesCard)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        roadCard = actionCard("Road memory", "Speed breakers and potholes the car has learned.")
        content.addView(roadCard)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        val rebootCard = actionCard("Restart ESP32", "The current trip survives the restart.")
        rebootCard.addView(Ui.button(context, "Restart ESP32", primary = false, danger = true).apply {
            setOnClickListener {
                ScreenKit.confirmDialog(
                    context,
                    title = "Restart ESP32?",
                    message = "The trip and counters survive. The app reconnects automatically.",
                    confirmLabel = "Restart",
                    danger = true
                ) { CopilotService.instance?.sendJson("""{"cmd":"reboot"}""") }
            }
        })
        content.addView(rebootCard)

        lockNote = ScreenKit.lockedText(context).apply { visibility = View.GONE }
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        content.addView(lockNote)
    }

    private fun actionCard(title: String, subtitle: String): LinearLayout {
        val card = Ui.card(context)
        card.addView(Ui.text(context, title, 24f, R.color.ink, bold = true))
        card.addView(Ui.text(context, subtitle, 20f, R.color.ink2))
        card.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        return card
    }


    fun bind(snapshot: Snapshot?, service: CopilotService?) {
        updateStatus(snapshot)
        lastSnapshot = snapshot
        val driving = ScreenKit.isDriving(snapshot)
        lockNote.visibility = if (driving) View.VISIBLE else View.GONE

        val config = snapshot?.config
        val bands = config?.optJSONArray("bands")
        if (bands != null && bands.length() == 5) {
            val parts = mutableListOf<String>()
            for (i in 0 until bands.length()) {
                val b = bands.optJSONArray(i) ?: continue
                parts += "${i + 1}: ${Fmt.oneDecimal(b.optDouble(0))}–${Fmt.oneDecimal(b.optDouble(1))}"
            }
            bandsText.text = parts.joinToString("  ")
        }
        if (mountRunning) {
            mountStatus.text = "Calibrating… ${Fmt.distanceKm(snapshot?.tripKm)} km this trip"
        }
        bindProbes(snapshot, driving)
        bindRoadMemory(service, driving)
        bindSpeedHelper(snapshot, service)
    }

    private fun bindProbes(snapshot: Snapshot?, driving: Boolean) {
        while (probesCard.childCount > 3) probesCard.removeViewAt(3)
        val probes = snapshot?.probes ?: emptyList()
        probesCard.addView(
            Ui.text(
                context,
                if (probes.isEmpty()) "No probes found" else "${probes.size} probe(s)",
                20f, R.color.ink2
            )
        )
        probes.forEach { probe ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                minimumHeight = Ui.dimen(context, R.dimen.touch_min)
            }
            val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val temp = probe.celsius?.let { "${Fmt.oneDecimal(it)} °C" } ?: "-- °C"
            head.addView(Ui.text(context, "Probe ${probe.idx}: $temp", 20f, R.color.ink, bold = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            head.addView(Ui.text(context, probe.role ?: "unassigned", 20f, R.color.ink2))
            row.addView(head)
            val roles = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("vent" to "Vent", "outside" to "Outside", "cabin" to "Cabin").forEachIndexed { index, (role, label) ->
                val selected = probe.role == role
                val btn = Ui.button(context, label, primary = selected).apply {
                    alpha = if (driving) 0.4f else 1f
                    setOnClickListener {
                        if (driving) {
                            ScreenKit.showLockedToast(context)
                        } else {
                            CopilotService.instance?.sendJson(Proto.cmdDsRole(role, probe.idx))
                        }
                    }
                }
                roles.addView(btn)
                if (index < 2) roles.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_12)))
            }
            row.addView(roles)
            probesCard.addView(row)
        }
    }


    private fun bindRoadMemory(service: CopilotService?, driving: Boolean) {
        while (roadCard.childCount > 3) roadCard.removeViewAt(3)
        val appSide = service?.appSideState() ?: return
        val points = appSide.roadPoints
        val byType = points.groupingBy { it.type }.eachCount()
        roadCard.addView(
            Ui.text(
                context,
                if (points.isEmpty()) "No road points learned yet" else
                    byType.entries.joinToString(" · ") { (type, count) -> "$type $count" },
                20f, R.color.ink2
            )
        )
        val latest = service.gpsRef().ringSnapshot().lastOrNull()
        if (latest != null) {
            points.map { it to AppSideState.distanceM(latest.lat, latest.lon, it.lat, it.lon) }
                .sortedBy { it.second }.take(20)
                .forEach { (point, dist) ->
                    roadCard.addView(
                        Ui.row(context, "${point.type} · ${dist.toInt()} m", "${point.hits}/${point.passes}")
                    )
                }
        }
        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Ui.button(context, "Forget nearest", primary = false).apply {
            alpha = if (driving) 0.4f else 1f
            setOnClickListener {
                if (driving) {
                    ScreenKit.showLockedToast(context)
                } else if (latest != null) {
                    appSide.forgetNearest(latest.lat, latest.lon)
                    service.saveRoadPoints()
                    bindRoadMemory(service, driving)
                }
            }
        })
        buttons.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_16)))
        buttons.addView(Ui.button(context, "Delete all", primary = false, danger = true).apply {
            alpha = if (driving) 0.4f else 1f
            setOnClickListener {
                if (driving) {
                    ScreenKit.showLockedToast(context)
                } else {
                    ScreenKit.confirmDialog(
                        context,
                        title = "Delete all road points?",
                        message = "Learned speed breakers and potholes are forgotten.",
                        confirmLabel = "Delete all",
                        danger = true
                    ) {
                        appSide.deleteAllRoadPoints()
                        service.saveRoadPoints()
                        bindRoadMemory(service, driving)
                    }
                }
            }
        })
        roadCard.addView(buttons)
    }

    private fun bindSpeedHelper(snapshot: Snapshot?, service: CopilotService?) {
        val gps = service?.gpsRef()?.ringSnapshot()?.lastOrNull()
        val gpsSpeed = gps?.speedKmh
        val obdRaw = snapshot?.speedCorrected?.let { corrected ->
            val cal = snapshot.config?.optDouble("speed_cal", 1.0) ?: 1.0
            if (cal != 0.0) corrected / cal else corrected
        }
        speedGps.text = "GPS ${if (gpsSpeed == null) "--" else Fmt.intRounded(gpsSpeed)} km/h"
        speedObd.text = "OBD ${if (obdRaw == null) "--" else Fmt.intRounded(obdRaw)} km/h"

        val accOk = (gps?.accuracyM ?: 999f) <= 10f
        val inRange = gpsSpeed != null && obdRaw != null && gpsSpeed in 40.0..90.0 && obdRaw in 40.0..90.0
        val steady = inRange && lastGpsSpeed != null && lastObdSpeed != null &&
            abs(gpsSpeed!! - (lastGpsSpeed ?: 0.0)) <= 1.0 && abs(obdRaw!! - (lastObdSpeed ?: 0.0)) <= 1.0
        val now = snapshot?.nowElapsedMs ?: System.currentTimeMillis()
        if (accOk && steady) {
            if (steadySinceMs == null) steadySinceMs = now
            steadyRatio = if (obdRaw!! > 0) gpsSpeed!! / obdRaw else null
        } else {
            steadySinceMs = null
            steadyRatio = null
        }
        lastGpsSpeed = gpsSpeed
        lastObdSpeed = obdRaw
        val ready = steadySinceMs != null && now - (steadySinceMs ?: now) >= 10_000L && steadyRatio != null
        useSpeedButton.alpha = if (ready) 1f else 0.4f
        speedRatio.text = when {
            gpsSpeed == null || obdRaw == null || obdRaw == 0.0 -> "Ratio --"
            ready -> "Ratio ${Fmt.oneDecimal(steadyRatio!!)} — steady, ready"
            else -> "Ratio ${Fmt.oneDecimal(gpsSpeed / obdRaw)} — keep steady…"
        }
    }
}

