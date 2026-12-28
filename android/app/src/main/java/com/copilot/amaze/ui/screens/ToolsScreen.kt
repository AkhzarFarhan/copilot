package com.copilot.amaze.ui.screens

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.num
import com.copilot.amaze.link.BundledFirmware
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.BarView
import com.copilot.amaze.ui.widgets.Dialogs
import com.copilot.amaze.ui.widgets.Kit
import com.copilot.amaze.ui.widgets.Segmented
import com.copilot.amaze.ui.widgets.Tile

/** Tools screen (plan 9.7, spec 5.6) + road memory (phase D). */
@SuppressLint("ViewConstructor")
class ToolsScreen(host: Host) : Screen(host) {
    override val title = "Tools"

    private val mountInfo = Kit.body(ctx, "")
    private val gearInfo = Kit.col(ctx)
    private val gpsTile = Tile(ctx, "GPS speed", 32f, 104)
    private val obdTile = Tile(ctx, "OBD speed", 32f, 104)
    private val calHint = Kit.body(ctx, "")
    private val probes = Kit.col(ctx)
    private val road = Kit.col(ctx)
    private val fwInfo = Kit.body(ctx, "")
    private val flashBar = BarView(ctx)
    private val flashStatusText = Kit.caption(ctx, "")
    private var oledSeg: Segmented? = null
    private var useCal: ActionButton? = null
    private var rebootBtn: ActionButton? = null
    private var flashBundledBtn: ActionButton? = null
    private var flashFileBtn: ActionButton? = null

    init {
        // OLED page
        val oled = cardWithTitle("OLED page")
        oled.addView(Kit.body(ctx, "What the small screen on the ESP32 shows."), Kit.lp(topDp = 4))
        val seg = Segmented(ctx, listOf("Gauges", "Trip", "Diagnostics"), 0) { i ->
            if (!host.command(null, Commands.oledPage(i))) oledSeg?.selected = -1
        }
        oledSeg = seg
        oled.addView(seg, Kit.lp(topDp = 16))

        // Restart ESP32
        val restart = cardWithTitle("Restart ESP32")
        restart.addView(Kit.body(ctx, "Needed after turning the CAN sniffer on or off. The current trip is kept."), Kit.lp(topDp = 4))
        val reboot = button("Restart ESP32") { b ->
            Dialogs.confirm(ctx, "Restart the ESP32?", "It reconnects in a few seconds. The trip and counters are kept.", "Restart") {
                val sent = SystemClock.elapsedRealtime()
                host.command(b, Commands.REBOOT) { it.boot != null && it.boot.rxMs > sent }
            }
        }
        rebootBtn = reboot
        restart.addView(reboot, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 16))
        addCard(twoColumns(oled, restart))

        // ESP32 firmware update over USB
        val fwCard = cardWithTitle("ESP32 firmware")
        fwCard.addView(Kit.body(ctx, "Flash the ESP32 directly over USB. Keep the ignition in ACC (engine off) and do not unplug USB. Settings and trip counters are kept."), Kit.lp(topDp = 4))
        fwCard.addView(fwInfo, Kit.lp(topDp = 10))
        flashBar.visibility = View.GONE
        flashStatusText.visibility = View.GONE
        fwCard.addView(flashBar, Kit.lp(topDp = 12))
        fwCard.addView(flashStatusText, Kit.lp(topDp = 6))

        val bundled = host.engine.bundledFirmware
        val fwButtons = ArrayList<View>()
        if (bundled != null) {
            val bBtn = button("Update ESP32", ActionButton.Style.PRIMARY, lock = true) { b ->
                val cur = host.snapshot().boot?.let { "${it.fw ?: "?"}${it.build?.let { bd -> " ($bd)" } ?: ""}" } ?: "unknown"
                Dialogs.confirm(
                    ctx,
                    "Update ESP32 firmware?",
                    "Installed: $cur\nBundled: ${bundled.fw} (${bundled.build}, ${bundled.size / 1024} KB).\n\nKeep ignition in ACC (engine off) and do not unplug USB. Takes ~20 s.",
                    "Flash ESP32"
                ) {
                    val err = host.engine.flashBundled()
                    if (err != null) {
                        b.fail(err)
                        host.toast(err)
                    }
                }
            }
            flashBundledBtn = bBtn
            fwButtons += lockable(bBtn)
        }
        val fBtn = button("Flash .bin file", ActionButton.Style.SECONDARY, lock = true) { b ->
            host.pickFirmwareFile { name, bytes ->
                val bad = BundledFirmware.validateImage(bytes)
                if (bad != null) {
                    b.fail("Invalid .bin")
                    host.toast(bad)
                    return@pickFirmwareFile
                }
                Dialogs.confirm(
                    ctx,
                    "Flash $name?",
                    "Size: ${bytes.size / 1024} KB · flashed to app0 (0x10000).\n\nKeep ignition in ACC (engine off) and do not unplug USB.",
                    "Flash file"
                ) {
                    val err = host.engine.flashFirmware(name, bytes)
                    if (err != null) {
                        b.fail(err)
                        host.toast(err)
                    }
                }
            }
        }
        flashFileBtn = fBtn
        fwButtons += lockable(fBtn)
        fwCard.addView(buttonRow(*fwButtons.toTypedArray()), Kit.lp(topDp = 16))
        addCard(fwCard)

        // Mount calibration
        val mount = cardWithTitle("Mount calibration")
        mount.addView(Kit.body(ctx, "Start, drive at least 0.5 km and come back to the same spot, then Stop. Corrects the grade for how the ESP32 is mounted."), Kit.lp(topDp = 4))
        mount.addView(mountInfo, Kit.lp(topDp = 8))
        val ms = button("Start", ActionButton.Style.PRIMARY) { host.command(it, Commands.CAL_MOUNT_START) }
        val mst = button("Stop") { b ->
            val sent = SystemClock.elapsedRealtime()
            host.command(b, Commands.CAL_MOUNT_STOP) { it.configRxMs > sent }
        }
        mount.addView(buttonRow(ms, mst), Kit.lp(topDp = 16))

        // Gear calibration
        val gear = cardWithTitle("Gear calibration")
        gear.addView(Kit.body(ctx, "Start, then cruise 3–5 s steadily in each gear above 10 km/h, then Stop."), Kit.lp(topDp = 4))
        gear.addView(gearInfo, Kit.lp(topDp = 8))
        val gs = button("Start", ActionButton.Style.PRIMARY) { host.command(it, Commands.CAL_GEAR_START) }
        val gst = button("Stop") { b ->
            val sent = SystemClock.elapsedRealtime()
            host.command(b, Commands.CAL_GEAR_STOP) { it.configRxMs > sent }
        }
        gear.addView(buttonRow(gs, gst), Kit.lp(topDp = 16))
        addCard(twoColumns(mount, gear))

        // Speed calibration
        val speed = cardWithTitle("Speed calibration")
        speed.addView(Kit.body(ctx, "Compares GPS speed with the car's speed. Hold a steady 40–90 km/h on a straight road."), Kit.lp(topDp = 4))
        speed.addView(twoColumns(gpsTile, obdTile), Kit.lp(topDp = 12))
        speed.addView(calHint, Kit.lp(topDp = 8))
        val use = button("Use this value", ActionButton.Style.PRIMARY) { b ->
            val r = host.snapshot().app.speedCal
            val ratio = r?.ratio
            if (r?.ready != true || ratio == null) {
                host.toast("Not steady yet")
            } else {
                host.command(b, Commands.set("speed_cal", ratio)) { s -> (s.cfgNum("speed_cal") ?: 0.0).let { kotlin.math.abs(it - ratio) < 0.002 } }
            }
        }
        useCal = use
        speed.addView(use, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 12))

        // Temperature probes
        val probeCard = cardWithTitle("Temperature probes")
        probeCard.addView(Kit.body(ctx, "Hold a probe in your hand: the one that warms up is that probe."), Kit.lp(topDp = 4))
        probeCard.addView(probes, Kit.lp(topDp = 8))
        val refresh = button("Refresh") { b ->
            val sent = SystemClock.elapsedRealtime()
            host.command(b, Commands.DS_LIST) { it.probesRxMs > sent }
        }
        probeCard.addView(refresh, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 12))
        addCard(twoColumns(speed, probeCard))

        // Road memory
        val roadCard = cardWithTitle("Road memory")
        roadCard.addView(Kit.body(ctx, "Speed breakers and potholes the car has felt. After two hits at the same place you are warned before reaching it. “+ Breaker” on the floating pill adds one at once."), Kit.lp(topDp = 4))
        roadCard.addView(road, Kit.lp(topDp = 8))
        val forget = button("Forget nearest", lock = true) { b ->
            Dialogs.confirm(ctx, "Forget the nearest point?", "It will be learnt again if the car hits it again.", "Forget") {
                host.engine.forgetNearestRoad(); b.done()
            }
        }
        val clear = button("Delete all", ActionButton.Style.DANGER, lock = true) { b ->
            Dialogs.confirm(ctx, "Delete all road memory?", "Every remembered breaker and pothole is deleted.", "Delete all", danger = true) {
                host.engine.clearRoad(); b.done()
            }
        }
        roadCard.addView(buttonRow(lockable(forget), lockable(clear)), Kit.lp(topDp = 12))
        addCard(roadCard)

        dynamic(gearInfo, { s -> s.config?.optJSONArray("bands")?.toString() }) { s, box ->
            val bands = s.config?.optJSONArray("bands")
            if (bands == null) {
                box.addView(Kit.caption(ctx, "Gear bands appear when the ESP32 connects."))
                return@dynamic
            }
            val text = (0 until bands.length()).joinToString("   ") { i ->
                val b = bands.optJSONArray(i)
                "${i + 1}: ${Fmt.int(b?.optDouble(0))}–${Fmt.int(b?.optDouble(1))}"
            }
            box.addView(Kit.caption(ctx, "rpm per km/h — $text"))
        }
        dynamic(probes, { s -> Triple(s.probes.map { it.idx to it.role }, s.probes.map { it.celsius?.let { c -> Math.round(c) } }, driving) }) { s, box ->
            if (s.probes.isEmpty()) {
                box.addView(Kit.caption(ctx, if (s.espConnected) "No DS18B20 probes found." else "Connect the ESP32 to list probes."))
                return@dynamic
            }
            val roles = listOf("vent", "outside", "cabin")
            for (p in s.probes) {
                val row = Kit.row(ctx).apply { minimumHeight = Ui.dp(72) }
                val left = Kit.col(ctx)
                left.addView(Kit.text(ctx, "Probe ${p.idx + 1} · ${Fmt.celsius(p.celsius)} °C", 20f, Theme.p.ink))
                left.addView(Kit.caption(ctx, p.rom.takeLast(6)))
                row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val seg = Segmented(ctx, listOf("Vent", "Outside", "Cabin"), roles.indexOf(p.role)) { i ->
                    val sent = SystemClock.elapsedRealtime()
                    host.command(null, Commands.dsRole(roles[i], p.idx)) { it.probesRxMs > sent }
                }
                seg.locked = driving
                seg.onLockedTap = { host.toast("Available when parked") }
                row.addView(seg, LinearLayout.LayoutParams(Ui.dp(320), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Ui.dp(12) })
                box.addView(row)
            }
        }
        dynamic(road, { s -> s.app.roadCounts to host.engine.roadNearest().take(5).map { it.type to it.distanceM.toInt() / 10 } }) { s, box ->
            val counts = s.app.roadCounts
            val total = counts.values.sum()
            box.addView(Kit.body(ctx, if (total == 0) "Nothing remembered yet." else
                "${counts["BREAKER"] ?: 0} breakers · ${counts["POTHOLE"] ?: 0} potholes · ${counts["BUMP"] ?: 0} bumps"))
            for (n in host.engine.roadNearest().take(5)) {
                val name = when (n.type) { "BREAKER" -> "Speed breaker"; "POTHOLE" -> "Pothole"; else -> "Bump" }
                box.addView(listRow(name, "${Fmt.int(n.distanceM)} m", "hit ${n.hits} of ${n.passes} passes").first.apply { minimumHeight = Ui.dp(52) })
            }
        }
    }

    override fun bind(s: Snapshot) {
        super.bind(s)
        val b = s.boot
        val bundled = host.engine.bundledFirmware
        val installed = when {
            b == null -> if (s.espConnected) "unknown version" else "ESP32 not connected"
            b.build != null -> "${b.fw ?: "?"} (${b.build})"
            else -> b.fw ?: "?"
        }
        val bundledLine = if (bundled == null) {
            "Bundled: none (use Flash .bin file)"
        } else {
            val match = b != null && b.fw == bundled.fw && b.build == bundled.build
            "Bundled: ${bundled.fw} (${bundled.build}, ${bundled.size / 1024} KB)" + if (match) " · Up to date" else ""
        }
        Kit.setIfChanged(fwInfo, "Installed: $installed\n$bundledLine")

        val fs = host.engine.flashStatus
        val showFlash = fs.active || fs.result != null || fs.error != null
        flashBar.visibility = if (showFlash) View.VISIBLE else View.GONE
        flashStatusText.visibility = if (showFlash) View.VISIBLE else View.GONE
        if (showFlash) {
            val p = Theme.p
            val barColor = when {
                fs.error != null -> p.critText
                fs.result != null -> p.good
                else -> p.accent
            }
            val pctText = if (fs.error != null) "ERR" else "${(fs.fraction.coerceIn(0f, 1f) * 100).toInt()}%"
            flashBar.set(if (fs.error != null) 1f else fs.fraction, barColor, pctText)
            val msg = when {
                fs.active -> "${fs.stage}${if (fs.detail.isNotEmpty()) " · ${fs.detail}" else ""}"
                fs.result != null -> fs.result
                fs.error != null -> fs.error
                else -> ""
            }
            Kit.setIfChanged(flashStatusText, msg, if (fs.error != null) p.critText else if (fs.result != null) p.good else p.ink2)
        }
        val parkMsg = "Available when parked"
        val flashMsg = "Firmware update in progress"
        if (fs.active) {
            rebootBtn?.locked = true
            rebootBtn?.onLockedTap = { host.toast(flashMsg) }
            flashBundledBtn?.locked = true
            flashBundledBtn?.onLockedTap = { host.toast(flashMsg) }
            flashFileBtn?.locked = true
            flashFileBtn?.onLockedTap = { host.toast(flashMsg) }
        } else {
            rebootBtn?.locked = false
            rebootBtn?.onLockedTap = { host.toast(parkMsg) }
            flashBundledBtn?.onLockedTap = { host.toast(parkMsg) }
            flashFileBtn?.onLockedTap = { host.toast(parkMsg) }
        }

        val km = s.app.calMountKm
        Kit.setIfChanged(mountInfo, when {
            s.app.calMount -> "Running · ${Fmt.two(km ?: 0.0)} km driven" + if ((km ?: 0.0) < 0.5) " (needs 0.5 km)" else " · ready to stop"
            s.config?.num("phi_deg") != null -> "Mount offset now ${Fmt.signedOne(s.config.num("phi_deg"))}°"
            else -> "Not running"
        })
        val r = s.app.speedCal
        val gps = s.app.gps
        gpsTile.set(Fmt.one(gps?.speedKmh?.takeIf { gps.ageMs < 3_000 }), "km/h", gps?.accuracyM?.let { "accuracy ${Fmt.int(it)} m" } ?: "no GPS fix")
        obdTile.set(Fmt.one(s.obdSpeedRaw), "km/h", "now ${Fmt.two(s.cfgNum("speed_cal"))} correction")
        Kit.setIfChanged(calHint, when {
            r == null -> if (gps == null) "Waiting for GPS (allow location in Setup)." else "Drive to calibrate."
            r.ready -> "Steady for ${Fmt.int(r.steadySeconds)} s · new correction ${String.format(java.util.Locale.US, "%.3f", r.ratio ?: 1.0)}"
            else -> r.hint + if (r.steadySeconds > 0) " · ${Fmt.int(r.steadySeconds)} s of 10" else ""
        })
        useCal?.alpha = if (r?.ready == true) 1f else 0.5f
    }
}
