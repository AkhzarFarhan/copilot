package com.copilot.amaze.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The report's "Findings": the chain head unit → USB → ESP32 → Bluetooth →
 * OBD scanner → ECU → engine data, one stage per line, each OK / WARN / FAIL /
 * unknown with its evidence. The first FAIL is where it stops; it gets a hint.
 * A pure function of [Input], so every failure point is unit-tested.
 */
object LinkChain {

    enum class State(val mark: String) { OK("✓"), WARN("!"), FAIL("✗"), UNKNOWN("?") }

    data class Stage(val name: String, val state: State, val evidence: String, val hint: String? = null)

    data class Input(
        val now: Long,
        /** Every USB device attached now, described ("1A86:55D4 USB Single Serial"). */
        val usbDevices: List<String>,
        /** The one a serial driver claims, or null. */
        val serialDevice: String?,
        val permission: Boolean?,
        val linkState: LinkState,
        val linkText: String,
        /** Elapsed ms when the port opened; null while closed. */
        val openSinceMs: Long?,
        val driver: String?,
        val portSetup: String?,
        val lastOpenError: String?,
        val bytesIn: Long,
        val lastByteMs: Long?,
        val jsonLines: Long,
        val junkLines: Long,
        val parseErrors: Long,
        val junkSample: String?,
        val boot: BootInfo?,
        /** The newest DIAG line from the ESP32 and when it came (elapsed ms). */
        val diag: JSONObject?,
        val diagRxMs: Long?,
        val heartbeatsSent: Long,
        /** Why heartbeats are held back right now, or null when they flow. */
        val heartbeatBlocked: String?,
        /** The ESP32's latest `elm` status word. */
        val elm: String?,
        val discovery: JSONObject?,
        val obdConnected: Boolean,
        val teleAgeMs: Long?,
        val demo: Boolean = false,
        /** The scanner name the ESP32 searches for (CONFIG elm_name). */
        val elmName: String? = null
    )

    private val RUN_PHASES = setOf("init", "discovery", "doctor", "run")
    private val BT_UP_WORDS = setOf("connected")

    fun evaluate(i: Input): List<Stage> {
        val out = ArrayList<Stage>()
        val open = i.openSinceMs != null
        val diag = i.diag
        val fw = i.boot?.fw
        val fwMinor = fw?.let { Regex("""copilot-(\d+)\.(\d+)""").find(it)?.destructured?.let { (a, b) -> a.toInt() * 100 + b.toInt() } }
        val hasChainDiag = diag != null && diag.has("obd_phase")
        val phase = diag?.str("obd_phase")
        val elmErr = diag?.str("elm_err")?.takeIf { it.isNotEmpty() }

        // 1. USB device
        out += when {
            i.serialDevice != null -> Stage("USB device", State.OK, i.serialDevice)
            i.usbDevices.isNotEmpty() -> Stage("USB device", State.FAIL, "attached: ${i.usbDevices.joinToString("; ")}, but no serial driver matches",
                "The ESP32 board needs a CP2102, CH340, CH9102 or FTDI USB chip. Plug it straight into the head unit, not through a hub.")
            else -> Stage("USB device", State.FAIL, "nothing attached",
                "Check the cable at both ends and that the ESP32's power LED is on. Charge-only cables have no data wires: try another cable or port. Some head units power USB only with the ignition ON.")
        }
        // 2. Permission
        out += when {
            i.serialDevice == null -> Stage("USB permission", State.UNKNOWN, "–")
            i.permission == true || open -> Stage("USB permission", State.OK, "granted")
            i.linkState == LinkState.PERMISSION_PENDING -> Stage("USB permission", State.FAIL, "waiting for the Allow dialog",
                "Tap OK on the head unit's screen and tick “Always open Co-Pilot”.")
            else -> Stage("USB permission", State.FAIL, i.linkText.ifEmpty { "not granted" },
                "Diagnostics → Allow USB, then tick “Always open Co-Pilot for this device”.")
        }
        // 3. Port
        out += when {
            open -> Stage("USB port", State.OK, listOfNotNull("open ${secs(i.now - i.openSinceMs!!)}", i.driver, i.portSetup).joinToString(", "))
            i.serialDevice == null || i.permission == false -> Stage("USB port", State.UNKNOWN, "–")
            else -> Stage("USB port", State.FAIL, i.lastOpenError ?: i.linkText.ifEmpty { "closed" },
                "If the error mentions an unexpected byte or a control transfer, the driver doesn't fit this USB chip: send this report. Otherwise close other apps that use USB serial, then unplug and replug the cable.")
        }
        // 4. Bytes in
        out += when {
            !open -> Stage("Bytes from ESP32", State.UNKNOWN, "–")
            i.bytesIn == 0L -> Stage("Bytes from ESP32", State.FAIL, "none in ${secs(i.now - i.openSinceMs!!)} since the port opened",
                "The ESP32 isn't running or isn't powered: check its power LED, press its EN (reset) button, and reflash the Co-Pilot firmware if that doesn't help.")
            i.lastByteMs != null && i.now - i.lastByteMs > 15_000 -> Stage("Bytes from ESP32", State.FAIL,
                "${kb(i.bytesIn)} received, then nothing for ${secs(i.now - i.lastByteMs)}",
                "The ESP32 froze or restarted and didn't come back. Press its EN button; check its power supply.")
            else -> Stage("Bytes from ESP32", State.OK, "${kb(i.bytesIn)}, last ${i.lastByteMs?.let { secs(i.now - it) } ?: "?"} ago")
        }
        // 5. Readable lines
        out += when {
            !open || i.bytesIn == 0L -> Stage("Readable lines", State.UNKNOWN, "–")
            i.jsonLines == 0L && i.junkLines > 0 -> Stage("Readable lines", State.FAIL,
                "${i.junkLines} unreadable lines, no JSON" + (i.junkSample?.let { "; sample: $it" } ?: ""),
                "Baud-rate mismatch (the firmware must use 921600) or other firmware on the ESP32: flash the Co-Pilot firmware.")
            i.jsonLines == 0L -> Stage("Readable lines", State.WARN, "bytes but no complete line yet")
            else -> Stage("Readable lines", if (i.parseErrors > i.jsonLines / 10 + 5) State.WARN else State.OK,
                "${i.jsonLines} JSON, ${i.junkLines} other, ${i.parseErrors} parse errors")
        }
        // 6. ESP32 firmware
        out += when {
            i.boot != null -> {
                val up = diag?.long("up_s")?.let { ", up ${secs(it * 1000)}" } ?: ""
                val heap = diag?.long("heap")?.let { ", heap ${it / 1024} KB" } ?: ""
                val build = i.boot.build?.let { " ($it)" } ?: ""
                val txt = "${fw ?: "?"}$build, boot ${i.boot.boots ?: "?"}, reset ${i.boot.rstName ?: "?"}$up$heap"
                when {
                    fwMinor != null && fwMinor < 102 -> Stage("ESP32 firmware", State.WARN, txt,
                        "Flash copilot-1.2 or newer: older firmware doesn't report Bluetooth and scanner details, so the stages below stay unknown.")
                    i.boot.rstName in setOf("BROWNOUT", "PANIC", "TASK_WDT", "INT_WDT", "WDT") -> Stage("ESP32 firmware", State.WARN, txt,
                        "The last restart was abnormal (${i.boot.rstName}). Brownout = power dip: power the ESP32 from a steady 5 V supply.")
                    else -> Stage("ESP32 firmware", State.OK, txt)
                }
            }
            i.jsonLines > 0 -> Stage("ESP32 firmware", State.WARN, "lines arrive but no BOOT line yet", "Diagnostics → Ask ESP32 replays it.")
            else -> Stage("ESP32 firmware", State.UNKNOWN, "–")
        }
        // 7. App ↔ ESP32 commands (heartbeats)
        val appAlive = diag?.bool("app_alive")
        val diagFresh = i.diagRxMs != null && i.now - i.diagRxMs < 20_000
        out += when {
            !open || i.jsonLines == 0L -> Stage("App → ESP32", State.UNKNOWN, "–")
            i.heartbeatBlocked != null -> Stage("App → ESP32", State.WARN, "heartbeats held back: ${i.heartbeatBlocked}",
                "The ESP32 then counts the app as gone and buzzes P1 alarms itself. Usually sound isn't ready yet: check the sound settings.")
            hasChainDiag && diagFresh && appAlive == false && i.heartbeatsSent > 3 -> Stage("App → ESP32", State.FAIL,
                "${i.heartbeatsSent} heartbeats sent, but the ESP32 reports none received (commands ${diag!!.long("cmds_rx") ?: "?"})",
                "Data flows ESP32 → head unit but not back: the USB link only works one way. Try another cable or USB port; send this report.")
            hasChainDiag && appAlive == true -> Stage("App → ESP32", State.OK, "${i.heartbeatsSent} heartbeats sent, ESP32 sees the app")
            i.heartbeatsSent > 0 -> Stage("App → ESP32", State.OK, "${i.heartbeatsSent} heartbeats sent")
            else -> Stage("App → ESP32", State.WARN, "no heartbeat sent yet")
        }
        if (i.demo) out += Stage("Demo", State.WARN, "a demo drive is playing: the stages below describe the real car")

        // Below: needs copilot-1.2 DIAG for Bluetooth detail; elm words and data work on any firmware.
        val btUp = i.obdConnected || i.elm in BT_UP_WORDS || phase in RUN_PHASES || i.discovery != null && i.elm != "connect_failed" && i.elm != "lost"
        val ecuUp = i.obdConnected || phase == "doctor" || phase == "run"
        // 8. Bluetooth on the ESP32
        out += when {
            !hasChainDiag -> Stage("ESP32 Bluetooth", State.UNKNOWN, if (i.boot == null) "–" else "needs copilot-1.2 to report")
            phase == "bt_start" && (diag!!.long("up_s") ?: 0) > 20 -> Stage("ESP32 Bluetooth", State.FAIL, "did not start",
                "The ESP32's Bluetooth didn't come up: send this report (low heap or a firmware build problem).")
            else -> Stage("ESP32 Bluetooth", State.OK, "phase $phase" + (diag!!.str("elm_pin")?.let { ", PIN $it" } ?: ""))
        }
        // 9. Scanner seen
        val scanN = diag?.long("bt_scan")
        val seen = diag?.str("elm_seen")?.takeIf { it.isNotEmpty() }
        out += when {
            btUp && seen != null -> Stage("OBD scanner found", State.OK, seen)
            btUp -> Stage("OBD scanner found", State.OK, "connected")
            !hasChainDiag -> Stage("OBD scanner found", State.UNKNOWN, if (i.elm != null) "ESP32 says: ${i.elm}" else "–")
            seen != null -> Stage("OBD scanner found", State.OK, seen)
            scanN == null || scanN < 0L -> Stage("OBD scanner found", State.UNKNOWN, "no Bluetooth search yet" + (phase?.let { " (phase $it)" } ?: ""))
            scanN == 0L -> Stage("OBD scanner found", State.FAIL, "the ESP32's Bluetooth search saw no devices at all",
                "The scanner is off, out of range, or Bluetooth Low Energy only (the ESP32 needs a Classic Bluetooth ELM327). Ignition ON, scanner light on?")
            else -> Stage("OBD scanner found", State.FAIL, "the search saw $scanN device(s), none named “${i.elmName ?: "OBDII"}” or like a scanner (list in the trace, ESP.BT)",
                "Find the scanner's real name in the trace list and send {\"cmd\":\"elm_name\",\"name\":\"…\"}, or its address with elm_mac.")
        }
        // 10. Bluetooth connection to the scanner
        val tries = diag?.long("elm_try") ?: 0
        out += when {
            btUp -> Stage("Bluetooth link", State.OK, "connected")
            elmErr == "elm_auth_failed" -> Stage("Bluetooth link", State.FAIL, "the scanner refused the PIN (1234 and 0000 tried)",
                "Check the scanner's PIN; remove it from any phone it's paired with; unplug it for 10 s.")
            i.elm == "connect_failed" || elmErr == "elm_connect_failed" || elmErr == "elm_not_found" || elmErr == "elm_scan_empty" ->
                Stage("Bluetooth link", State.FAIL, "connect failed" + (if (tries > 0) " ($tries tries)" else "") + (elmErr?.let { ", last: $it" } ?: ""),
                    if (!hasChainDiag) "This firmware can't say whether the scanner was even seen. Flash copilot-1.2: its trace lists every Bluetooth device the ESP32 finds and why the connect fails."
                    else "A phone connected to the scanner holds it: turn that phone's Bluetooth off. Unplug the scanner for 10 s.")
            i.elm == "connecting" || phase == "scan" || phase == "connect" -> Stage("Bluetooth link", State.WARN, "connecting now" + if (tries > 0) " (try ${tries + 1})" else "")
            else -> Stage("Bluetooth link", State.UNKNOWN, i.elm?.let { "ESP32 says: $it" } ?: "–")
        }
        // 11. ELM327 answers AT commands
        val elmVer = i.discovery?.str("elm_ver")
        out += when {
            elmVer != null && btUp -> Stage("ELM327 answers", State.OK, elmVer)
            phase in RUN_PHASES || i.obdConnected -> Stage("ELM327 answers", State.OK, "yes")
            elmErr == "elm_no_at" -> Stage("ELM327 answers", State.FAIL, "Bluetooth connected, but no reply to AT commands" + (diag?.str("elm_reply")?.let { "; last reply $it" } ?: ""),
                "Unplug the scanner for 10 s. If the saved address belongs to another device, clear it with elm_mac \"\".")
            else -> Stage("ELM327 answers", State.UNKNOWN, "–")
        }
        // 12. ECU answers
        val pids = countDiscoveredPids(i.discovery?.optJSONArray("pids"))
        out += when {
            ecuUp || (pids > 0 && btUp) -> Stage("Car ECU answers", State.OK, listOfNotNull(i.discovery?.str("proto"), if (pids > 0) "$pids PIDs" else null).joinToString(", ").ifEmpty { "yes" })
            i.elm == "ecu_no_reply" || elmErr == "ecu_no_reply" -> Stage("Car ECU answers", State.FAIL,
                "the scanner answers, the ECU doesn't" + (diag?.str("elm_reply")?.takeIf { it.isNotEmpty() }?.let { "; scanner said $it" } ?: ""),
                "Turn the ignition ON or start the engine. UNABLE TO CONNECT / NO DATA = ignition off; CAN ERROR / BUS INIT = wiring or protocol at the OBD port.")
            else -> Stage("Car ECU answers", State.UNKNOWN, "–")
        }
        // 13. Engine data
        out += when {
            i.obdConnected && i.teleAgeMs != null && i.teleAgeMs < 5_000 -> Stage("Engine data", State.OK,
                "flowing" + (diag?.num("obd_hz")?.let { String.format(Locale.US, ", %.1f Hz", it) } ?: ""))
            ecuUp -> Stage("Engine data", State.FAIL, "ECU answered, but no engine data now" + (i.teleAgeMs?.let { " (last ${secs(it)} ago)" } ?: ""),
                "The ECU stopped answering (ignition off?) or the scanner hung. The ESP32 reconnects by itself.")
            else -> Stage("Engine data", State.UNKNOWN, "–")
        }
        return out
    }

    /** "Stops at" = the first FAIL. */
    fun firstFailure(stages: List<Stage>): Stage? = stages.firstOrNull { it.state == State.FAIL }

    fun render(stages: List<Stage>): String {
        val sb = StringBuilder()
        val stop = firstFailure(stages)
        val w = stages.maxOf { it.name.length }
        for (s in stages) {
            sb.append("  ").append(s.state.mark).append(' ').append(s.name.padEnd(w)).append("  ").append(s.evidence)
            if (s === stop) sb.append("   ← stops here")
            sb.append('\n')
        }
        val firstWarn = stages.firstOrNull { it.state == State.WARN && it.hint != null }
        when {
            stop != null -> sb.append("\n→ ").append(stop.name).append(": ").append(stop.hint ?: "see the trace below").append('\n')
            firstWarn != null -> sb.append("\nNo stage fails. → ").append(firstWarn.name).append(": ").append(firstWarn.hint).append('\n')
            stages.all { it.state == State.OK } -> sb.append("\nEverything works end to end.\n")
            else -> sb.append("\nNo stage fails yet; the ones marked ? have no evidence either way.\n")
        }
        return sb.toString()
    }

    private fun secs(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 120 -> "${s}s"
            s < 7200 -> "${s / 60} min"
            else -> "${s / 3600} h ${(s % 3600) / 60} min"
        }
    }

    private fun kb(b: Long) = if (b < 10_240) "$b bytes" else "${b / 1024} KB"

    private fun countDiscoveredPids(arr: JSONArray?): Int {
        if (arr == null) return 0
        var count = 0
        for (idx in 0 until arr.length()) {
            val v = arr.opt(idx)
            when (v) {
                is String -> {
                    val hex = v.trim()
                    if (hex.matches(HEX_PID_RE)) {
                        count += java.lang.Long.bitCount(hex.toLong(16) and 0xFFFFFFFFL)
                    }
                }
                is Number -> count++
            }
        }
        return count
    }

    private val HEX_PID_RE = Regex("^[0-9a-fA-F]{1,8}$")
}
