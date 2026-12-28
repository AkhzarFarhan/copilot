package com.copilot.amaze.core

/**
 * What the head-unit app can see about its links, turned into [Console] entries:
 * the USB link to the ESP32 (which the ESP32 itself cannot see), an ESP32 that is
 * silent, unreadable or restarting, missing engine data, and paused heartbeats.
 * The ESP32's own `LOG` lines (scanner and ECU problems) are added by [espLog].
 *
 * Logs on changes only; the console folds repeats. Not thread-safe: call from
 * one thread (the engine thread).
 */
class LinkDoctor(private val console: Console, private val wall: () -> Long) {

    /** Message and what to check, by code. */
    data class Text(val src: String, val lvl: Char, val msg: String, val hint: String? = null)

    companion object {
        val TEXTS: Map<String, Text> = mapOf(
            "usb_no_device" to Text("USB", 'W', "ESP32 not found on USB.",
                "Check the USB cable at both ends and the ESP32's power LED. Charge-only cables have no data wires: try another cable or USB port. Some head units power USB only with the ignition ON."),
            "usb_no_driver" to Text("USB", 'E', "A USB device is attached, but it isn't a supported serial chip.",
                "The ESP32 board needs a CP2102, CH340 or CH9102 USB chip. If this is a hub, plug the ESP32 straight into the head unit."),
            "usb_permission" to Text("USB", 'E', "USB access to the ESP32 was refused.",
                "Diagnostics → Allow USB, then tick “Always open Co-Pilot for this device”."),
            "usb_permission_wait" to Text("USB", 'I', "Asking for USB access to the ESP32.",
                "Tap OK (and tick Always) on the head unit's screen."),
            "usb_open_failed" to Text("USB", 'E', "The ESP32's USB port could not be opened.",
                "If the detail mentions an unexpected byte or a control transfer, the app's driver doesn't fit this USB chip: update Co-Pilot and send this log. Otherwise another app may hold the port (a serial terminal or a second Co-Pilot build): close it, unplug and replug the cable, and restart the head unit if it repeats."),
            "usb_driver_fallback" to Text("USB", 'I', "The usual driver didn't fit the ESP32's USB chip; the standard CDC-ACM driver works."),
            "usb_io_failed" to Text("USB", 'E', "The USB link to the ESP32 broke while in use.",
                "Loose cable or socket, the ESP32 restarted (power dip), or the head unit reset its USB port. A restart entry from the ESP32 usually follows if it was power."),
            "usb_unplugged" to Text("USB", 'W', "ESP32 unplugged from USB, or it lost power.",
                "Normal when the car is switched off. Otherwise check the cable and the head unit's USB socket."),
            "usb_open" to Text("USB", 'I', "ESP32 connected over USB."),

            "esp_silent" to Text("ESP32", 'E', "USB is open, but the ESP32 sends nothing.",
                "It may be stuck restarting, crashed, held in reset, or running other firmware. Press its EN button; if that doesn't help, reflash the Co-Pilot firmware."),
            "esp_stopped" to Text("ESP32", 'E', "The ESP32 stopped sending (USB still open).",
                "It froze or is restarting. Watch for restart entries; check its power supply."),
            "esp_garbage" to Text("ESP32", 'E', "Data from the ESP32 is unreadable.",
                "Baud rate mismatch (the firmware must use 921600) or other firmware on the ESP32. Reflash the Co-Pilot firmware."),
            "esp_ok" to Text("ESP32", 'I', "The ESP32 is sending data."),
            "esp_start" to Text("ESP32", 'I', "The ESP32 started."),
            "esp_boot_loop" to Text("ESP32", 'E', "The ESP32 keeps restarting.",
                "Usually power (brownout while cranking, or a weak USB port) or a firmware crash. Power it from a steady 5 V supply and send this log."),
            "esp_old_fw" to Text("ESP32", 'I', "This ESP32 firmware doesn't report scanner problems.",
                "Flash copilot-1.2 or newer to see OBD scanner and ECU messages here."),

            "obd_none" to Text("OBD", 'W', "No engine data from the OBD scanner for 1 minute.",
                "The ESP32 runs, but the scanner isn't delivering. Is the ignition ON and the scanner's light on? Its own messages are above (firmware 1.1+), or on the ESP32's OLED page 2."),
            "obd_ok" to Text("OBD", 'I', "Engine data is coming in."),

            "app_hb_paused" to Text("APP", 'W', "Not sending heartbeats to the ESP32: sound isn't ready.",
                "The ESP32 will log “app stopped answering” and buzz P1 alarms itself until sound works. Check the sound settings."),
            "app_hb_ok" to Text("APP", 'I', "Heartbeats to the ESP32 are flowing again."),
            "app_exit" to Text("APP", 'W', "The app's previous run ended unexpectedly.",
                "If Android killed it, exclude Co-Pilot from battery optimisation and add it to the head unit's auto-start / keep-alive list."),
            "app_crash" to Text("APP", 'E', "The app crashed.", "The stack trace above helps find why: send this log."),
            "app_start" to Text("APP", 'I', "The app started."),
            "speech_off" to Text("APP", 'I', "This head unit has no working text-to-speech. Warnings use the built-in voice; new engine codes and the last drive aren't read out.",
                "To hear those too, install “Speech Services by Google” (or RHVoice) and choose it in Android's settings under Text-to-speech. Then press Test reading in Settings."),
            "speech_on" to Text("APP", 'I', "Text-to-speech works."),
            "clock_wrong" to Text("APP", 'W', "The head unit's clock is wrong, so the time from GPS or the phone is used.",
                "Set the date, time and time zone in Android's settings. Trips are dated correctly either way, but a clock that is months off blocks app updates."),
            "file_recovered" to Text("APP", 'W', "A saved file was damaged, so its previous copy is used.",
                "The power probably went while the app was saving. At most the last few seconds are missing."),
            "file_lost" to Text("APP", 'W', "A saved file was damaged and had no copy.",
                "The power probably went while an older version of the app was saving. New data is saved safely.")
        )

        /** Which link an ESP32 `LOG` code is about. */
        fun espSource(code: String): String = when {
            code.startsWith("elm_") || code.startsWith("ecu_") -> "OBD"
            code.startsWith("app_") -> "USB"
            else -> "ESP32"
        }

        /** Without OBD the ESP32 sends only a DIAG line every 5 s: allow two missed. */
        const val SILENT_MS = 12_000L
        const val OBD_NONE_MS = 60_000L
        const val HB_PAUSED_MS = 10_000L
        const val BOOT_LOOP_WINDOW_MS = 10 * 60_000L
        const val BOOT_LOOP_COUNT = 3
        const val GARBAGE_LINES = 20
    }

    fun log(code: String, detail: String? = null, lvl: Char? = null): ConsoleEntry? {
        val t = TEXTS[code] ?: Text("APP", lvl ?: 'I', code)
        return console.add(lvl ?: t.lvl, t.src, code, t.msg, t.hint, detail, wall())
    }

    // ---------------------------------------------------------------- USB

    private var lastUsb: String? = null

    /** A USB step's result. Repeats of the same state (the 3 s poll) are dropped. */
    fun onUsb(code: String, detail: String?) {
        val repeatable = code == "usb_io_failed" || code == "usb_open_failed"
        if (code == lastUsb && !repeatable) return
        lastUsb = code
        log(code, detail)
    }

    // ---------------------------------------------------------------- ESP32

    private var openAt = -1L
    private var silent = false
    private var silentFrom = 0L
    private var linesSinceOpen = false
    private var junkMark = 0L
    private var jsonMark = 0L
    private var windowAt = 0L
    private var garbageLogged = false
    private val boots = ArrayList<Long>()
    private var fwChecked = false

    fun onOpened(now: Long) {
        openAt = now
        silent = false
        linesSinceOpen = false
        garbageLogged = false
        windowAt = now
        obdMissingFrom = -1
        hbFrom = -1
    }

    fun onClosed() {
        openAt = -1
        silent = false
    }

    /** A real ESP32 boot (not a replay). */
    fun onBoot(now: Long, fw: String?, rstName: String?, boots: Long?) {
        log("esp_start", listOfNotNull(fw, rstName?.let { "reset $it" }, boots?.let { "boot $it" }).joinToString(", "))
        this.boots += now
        this.boots.removeAll { now - it > BOOT_LOOP_WINDOW_MS }
        if (this.boots.size >= BOOT_LOOP_COUNT) {
            log("esp_boot_loop", "${this.boots.size} starts in ${BOOT_LOOP_WINDOW_MS / 60_000} min" + (rstName?.let { ", last reset $it" } ?: ""))
            this.boots.clear()
        }
    }

    /** Any BOOT line (replays too): firmware without LOG support is pointed out once. */
    fun onFirmware(fw: String?) {
        if (fwChecked || fw == null) return
        fwChecked = true
        val m = Regex("""copilot-(\d+)\.(\d+)""").find(fw) ?: return
        val (maj, min) = m.destructured
        if (maj.toInt() == 1 && min.toInt() < 1) log("esp_old_fw", fw)
    }

    // ---------------------------------------------------------------- tick

    private var obdMissingFrom = -1L
    private var obdLogged = false
    private var hbFrom = -1L
    private var hbLogged = false

    /**
     * Once a second. [lastLineMs]: last line of any kind from the ESP32 (elapsed ms);
     * [junkLines]/[jsonLines]: running totals of unreadable and JSON lines;
     * [espProblemSince]: wall ms of the newest ESP32 `W`/`E` scanner entry, if any.
     */
    fun tick(
        now: Long, open: Boolean, lastLineMs: Long?, junkLines: Long, jsonLines: Long,
        obdConnected: Boolean, espProblemSince: Long?, heartbeatBlocked: Boolean
    ) {
        if (!open || openAt < 0) {
            obdMissingFrom = -1
            hbFrom = -1
            return
        }
        // Silent or stopped
        val heard = lastLineMs != null && lastLineMs >= openAt
        if (heard) linesSinceOpen = true
        val quietFrom = if (heard) lastLineMs!! else openAt
        if (!silent && now - quietFrom > SILENT_MS) {
            silent = true
            silentFrom = quietFrom
            log(if (linesSinceOpen) "esp_stopped" else "esp_silent", "no line for ${(now - quietFrom) / 1000} s")
        } else if (silent && heard && now - lastLineMs!! < 2_000) {
            silent = false
            log("esp_ok", "after ${(lastLineMs - silentFrom) / 1000} s")
        }
        // Unreadable: plenty of junk and no JSON in a 10 s window
        if (now - windowAt >= 10_000) {
            val junk = junkLines - junkMark
            val json = jsonLines - jsonMark
            if (!garbageLogged && junk >= GARBAGE_LINES && json == 0L) {
                garbageLogged = true
                log("esp_garbage", "$junk unreadable lines in 10 s")
            }
            junkMark = junkLines
            jsonMark = jsonLines
            windowAt = now
        }
        // Engine data
        val espTalking = heard && now - lastLineMs!! < CarState.LINK_MAX_AGE_MS
        if (espTalking && !obdConnected) {
            if (obdMissingFrom < 0) obdMissingFrom = now
            val espExplained = espProblemSince != null && wall() - espProblemSince < 5 * 60_000
            if (!obdLogged && now - obdMissingFrom > OBD_NONE_MS && !espExplained) {
                obdLogged = true
                log("obd_none")
            }
        } else if (obdConnected) {
            if (obdLogged) log("obd_ok")
            obdLogged = false
            obdMissingFrom = -1
        }
        // Heartbeats
        if (heartbeatBlocked) {
            if (hbFrom < 0) hbFrom = now
            if (!hbLogged && now - hbFrom > HB_PAUSED_MS) {
                hbLogged = true
                log("app_hb_paused")
            }
        } else {
            if (hbLogged) log("app_hb_ok")
            hbLogged = false
            hbFrom = -1
        }
    }
}
