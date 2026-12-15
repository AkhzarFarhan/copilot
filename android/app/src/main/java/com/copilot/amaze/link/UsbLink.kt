package com.copilot.amaze.link

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import com.copilot.amaze.core.LinkState
import com.copilot.amaze.core.Trace
import android.hardware.usb.UsbConstants
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber

/**
 * USB serial link to the ESP32 (plan 4).
 *
 * Every open/close/permission step runs on one "usb" thread, so they can
 * never race. Reading runs on its own "usb-read" thread. USB permission is
 * asked once per plug-in; after a refusal the app waits for [askPermission]
 * (a button) instead of asking again every few seconds.
 *
 * DTR and RTS are never touched: the ESP32 DevKit's auto-reset circuit would
 * restart the firmware. Every step is traced (category USB) for the report.
 */
class UsbLink(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onLinkState(state: LinkState, text: String)
        fun onOpened()
        fun onClosed()
        /** Called on the read thread with raw bytes. */
        fun onBytes(buf: ByteArray, len: Int)
        /** A step's result for the console: a [LinkDoctor][com.copilot.amaze.core.LinkDoctor] code and short context. */
        fun onLog(code: String, detail: String?) {}
        /** Called on the usb thread after an ESP32 ROM flash finishes and 921600 serial is restored. */
        fun onFlashFinished(success: Boolean) {}
    }

    private val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val thread = HandlerThread("usb").apply { start() }
    private val h = Handler(thread.looper)

    @Volatile private var port: UsbSerialPort? = null
    private var connection: UsbDeviceConnection? = null
    private var reader: Thread? = null
    private var wake: PowerManager.WakeLock? = null
    private var pendingDeviceId: Int? = null
    private var refusedDeviceId: Int? = null
    private var released = false
    @Volatile var flashing: Boolean = false; private set
    @Volatile private var readerPaused = false

    val isOpen: Boolean get() = port != null

    // What the report's Findings read (written on the usb thread).
    @Volatile var devices: List<String> = emptyList(); private set
    @Volatile var serialDevice: String? = null; private set
    @Volatile var permission: Boolean? = null; private set
    @Volatile var openAtMs: Long? = null; private set
    @Volatile var driverName: String? = null; private set
    @Volatile var portSetup: String? = null; private set
    @Volatile var lastOpenError: String? = null; private set
    private var lastPollSig = ""
    private val dumped = HashSet<String>()

    private fun t(text: String) = Trace.log("USB", text)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val device = intent.device()
            t("intent ${intent.action?.substringAfterLast('.')}: ${device?.let { describe(it) } ?: "no device"}" +
                if (intent.action == ACTION_PERMISSION) ", granted=${intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)}" else "")
            when (intent.action) {
                ACTION_PERMISSION -> h.post {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    pendingDeviceId = null
                    val d = device ?: findDevice()
                    if (d != null && (granted || usb.hasPermission(d))) {
                        refusedDeviceId = null
                        open(d)
                    } else {
                        refusedDeviceId = d?.deviceId
                        listener.onLinkState(LinkState.PERMISSION_NEEDED, "USB permission refused")
                        listener.onLog("usb_permission", d?.let { describe(it) })
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> h.post {
                    refusedDeviceId = null
                    poll()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> h.post {
                    val p = port
                    if (p == null || device == null || p.device.deviceId == device.deviceId) close("USB unplugged")
                    if (device != null && device.deviceId == pendingDeviceId) pendingDeviceId = null
                    refusedDeviceId = null
                }
            }
        }
    }

    private val pollTask = object : Runnable {
        override fun run() {
            if (released) return
            if (port == null && !flashing) poll()
            h.postDelayed(this, 3_000)
        }
    }

    fun start() {
        val filter = IntentFilter().apply {
            addAction(ACTION_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        h.post(pollTask)
    }

    /** A new attach intent arrived (from UsbAttachActivity): try now. */
    fun kick() = h.post {
        refusedDeviceId = null
        if (port == null && !flashing) poll()
    }

    /** The user tapped "Allow USB": ask again even after a refusal. */
    fun askPermission() = h.post {
        refusedDeviceId = null
        pendingDeviceId = null
        if (port == null && !flashing) poll()
    }

    fun send(line: String) = h.post {
        if (flashing) return@post
        val p = port
        if (!line.contains("\"heartbeat\"")) Trace.log("TX", (if (p == null) "dropped (port closed): " else "") + line.take(200))
        if (p == null) return@post
        try {
            p.write((line + "\n").toByteArray(Charsets.UTF_8), 300)
        } catch (e: Exception) {
            t("write failed: ${exceptionText(e)} (line ${line.take(40)})")
            close("Write failed", e)
        }
    }

    fun release() {
        released = true
        try { context.unregisterReceiver(receiver) } catch (_: Exception) { }
        h.post {
            close("Stopped")
            thread.quitSafely()
        }
    }

    private fun poll() {
        val all = try { usb.deviceList.values.toList() } catch (_: Exception) { emptyList() }
        devices = all.map { describe(it) }
        for (x in all) if (dumped.add("${x.deviceId}")) t("device ${dump(x)}")
        val d = findDevice()
        serialDevice = d?.let { describe(it) }
        permission = d?.let { usb.hasPermission(it) }
        val sig = "${devices.joinToString()}|${serialDevice}|${permission}|$refusedDeviceId|$pendingDeviceId"
        if (sig != lastPollSig) {
            lastPollSig = sig
            t("poll: ${all.size} USB device(s)" + (if (all.isNotEmpty()) " [${devices.joinToString("; ")}]" else "") +
                ", serial match ${serialDevice ?: "none"}, permission ${permission ?: "-"}")
        }
        if (d == null) {
            listener.onLinkState(LinkState.NO_DEVICE, "ESP32 not plugged in")
            // Something is plugged in, but no serial driver matches it: say what it is.
            val others = try { usb.deviceList.values.toList() } catch (_: Exception) { emptyList() }
            if (others.isEmpty()) listener.onLog("usb_no_device", null)
            else listener.onLog("usb_no_driver", others.joinToString("; ") { describe(it) })
            return
        }
        if (usb.hasPermission(d)) {
            open(d)
            return
        }
        if (d.deviceId == refusedDeviceId) {
            listener.onLinkState(LinkState.PERMISSION_NEEDED, "Allow USB access for the ESP32")
            listener.onLog("usb_permission", describe(d))
            return
        }
        if (d.deviceId == pendingDeviceId) return
        pendingDeviceId = d.deviceId
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_PERMISSION).setPackage(context.packageName), flags)
        try {
            usb.requestPermission(d, pi)
            listener.onLinkState(LinkState.PERMISSION_PENDING, "Waiting for USB permission")
            listener.onLog("usb_permission_wait", describe(d))
        } catch (e: Exception) {
            pendingDeviceId = null
            listener.onLinkState(LinkState.ERROR, e.message ?: "USB permission request failed")
            listener.onLog("usb_permission", "request failed: ${exceptionText(e)}")
        }
    }

    private fun open(d: UsbDevice) {
        if (port != null) return
        if (dumped.add("${d.deviceId}")) t("device ${dump(d)}")
        val driver = prober().probeDevice(d)
        t("open ${describe(d)}: probe → ${driver?.javaClass?.simpleName ?: "no driver"}, ports ${driver?.ports?.size ?: 0}")
        if (driver == null) {
            listener.onLinkState(LinkState.ERROR, "Not a USB serial device")
            listener.onLog("usb_no_driver", describe(d))
            return
        }
        // A chip that speaks plain CDC-ACM too gets a second try with that driver
        // when its vendor driver fails to start it.
        val drivers = listOf(driver) +
            if (driver !is CdcAcmSerialDriver && CdcAcmSerialDriver.probe(d)) listOf(CdcAcmSerialDriver(d)) else emptyList()
        var opened: Triple<UsbSerialDriver, UsbSerialPort, UsbDeviceConnection>? = null
        val errors = ArrayList<String>()
        for (drv in drivers) {
            val name = drv.javaClass.simpleName.removeSuffix("SerialDriver")
            val p = drv.ports.firstOrNull()
            if (p == null) { errors += "$name: driver has no port"; continue }
            val t0 = android.os.SystemClock.elapsedRealtime()
            val conn = try { usb.openDevice(d) } catch (e: Exception) { errors += "$name: ${exceptionText(e)}"; null }
            t("  $name: openDevice ${if (conn != null) "ok" else "failed"} (${android.os.SystemClock.elapsedRealtime() - t0} ms)")
            if (conn == null) {
                if (errors.isEmpty() || !errors.last().startsWith("$name:")) errors += "$name: openDevice returned null"
                break   // no connection at all: another driver won't help
            }
            var step = "open"
            try {
                val t1 = android.os.SystemClock.elapsedRealtime()
                p.open(conn)
                t("  $name: port open ok (${android.os.SystemClock.elapsedRealtime() - t1} ms)")
                step = "setParameters"
                p.setParameters(921_600, UsbSerialPort.DATABITS_8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                t("  $name: 921600 8N1 set; DTR/RTS left as they are (auto-reset circuit)")
                opened = Triple(drv, p, conn)
                break
            } catch (e: Exception) {
                try { p.close() } catch (_: Exception) { }
                try { conn.close() } catch (_: Exception) { }
                t("  $name: $step failed: ${exceptionText(e)}")
                errors += "$name: ${exceptionText(e)}"
            }
        }
        if (opened == null) {
            lastOpenError = errors.joinToString(" · ").ifEmpty { "unknown error" }
            listener.onLinkState(LinkState.ERROR, "Could not open the USB device")
            listener.onLog("usb_open_failed", describe(d) + ": " + errors.joinToString(" · ").ifEmpty { "unknown error" })
            return
        }
        val (driverUsed, p, conn) = opened
        if (errors.isNotEmpty()) listener.onLog("usb_driver_fallback", describe(d) + ": " + errors.joinToString(" · "))
        port = p
        connection = conn
        lastOpenError = null
        openAtMs = android.os.SystemClock.elapsedRealtime()
        driverName = driverUsed.javaClass.simpleName.removeSuffix("SerialDriver")
        portSetup = "921600 8N1"
        t("port open: ${describe(d)}, driver $driverName")
        acquireWake()
        listener.onLinkState(LinkState.OPEN, "ESP32 connected")
        listener.onLog("usb_open", "${describe(d)}, ${driverUsed.javaClass.simpleName.removeSuffix("SerialDriver")}, 921600 baud")
        listener.onOpened()
        val t = Thread({ readLoop(p) }, "usb-read")
        t.isDaemon = true
        reader = t
        t.start()
    }

    /** Flashes an ESP32 image at [offset] on a background thread while pausing telemetry reads. */
    fun flash(
        image: ByteArray,
        offset: Int = BundledFirmware.DEFAULT_OFFSET,
        onProgress: (Esp32Flasher.Progress) -> Unit,
        onDone: (Result<Esp32Flasher.FlashResult>) -> Unit
    ) {
        h.post {
            val p = port
            if (released || p == null || flashing) {
                val msg = if (flashing) "Firmware update already running" else "ESP32 USB port is not open"
                onDone(Result.failure(Esp32Flasher.FlashException(msg)))
                return@post
            }
            val prevReader = reader
            flashing = true
            readerPaused = true
            val t = Thread({
                try {
                    prevReader?.join(1_000)
                } catch (_: InterruptedException) {
                }
                val adapter = Esp32Flasher.UsbSerialAdapter(p)
                val res = runCatching {
                    Esp32Flasher.flash(
                        port = adapter,
                        image = image,
                        offset = offset,
                        onProgress = onProgress,
                        log = { msg -> t("flash: $msg") }
                    )
                }
                if (res.isFailure) {
                    // Best-effort reset out of ROM download mode so normal firmware can resume.
                    try { Esp32Flasher.hardReset(adapter) } catch (_: Exception) { }
                }
                h.post {
                    flashing = false
                    readerPaused = false
                    if (port === p && !released) {
                        try {
                            p.setParameters(921_600, UsbSerialPort.DATABITS_8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                            adapter.purge()
                            portSetup = "921600 8N1"
                            val rt = Thread({ readLoop(p) }, "usb-read").apply { isDaemon = true }
                            reader = rt
                            rt.start()
                            listener.onFlashFinished(res.isSuccess)
                        } catch (e: Exception) {
                            close("USB reset after flash", e)
                        }
                    } else if (!released) {
                        poll()
                    }
                    onDone(res)
                }
            }, "esp-flash")
            t.isDaemon = true
            t.start()
        }
    }

    private fun readLoop(p: UsbSerialPort) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
        val buf = ByteArray(16 * 1024)
        while (port === p && !readerPaused) {
            val n = try {
                p.read(buf, 200)
            } catch (e: Exception) {
                if (readerPaused || port !== p) return
                h.post { if (port === p && !readerPaused) close("USB read failed", e) }
                return
            }
            if (n > 0 && !readerPaused) listener.onBytes(buf, n)
        }
    }

    private fun close(why: String, error: Exception? = null) {
        val p = port ?: return
        port = null
        t("close: $why" + (error?.let { " (${exceptionText(it)})" } ?: "") +
            (openAtMs?.let { ", was open ${(android.os.SystemClock.elapsedRealtime() - it) / 1000} s" } ?: ""))
        openAtMs = null
        try { p.close() } catch (_: Exception) { }
        try { connection?.close() } catch (_: Exception) { }
        connection = null
        reader = null
        releaseWake()
        listener.onClosed()
        val gone = findDevice() == null
        listener.onLinkState(if (gone) LinkState.NO_DEVICE else LinkState.ERROR, why)
        when {
            why == "Stopped" -> Unit
            error != null -> listener.onLog("usb_io_failed", "$why: ${exceptionText(error)}" + if (gone) "; device gone" else "")
            else -> listener.onLog(if (gone) "usb_unplugged" else "usb_io_failed", why)
        }
    }

    /** "1A86:7523 USB Serial" — vendor:product and the product name when Android gives it. */
    private fun describe(d: UsbDevice): String {
        val id = String.format(java.util.Locale.US, "%04X:%04X", d.vendorId, d.productId)
        val name = try { d.productName } catch (_: Exception) { null }
        return if (name.isNullOrBlank()) id else "$id $name"
    }

    /** Everything Android tells about a USB device: ids, names, class, interfaces and endpoints. */
    private fun dump(d: UsbDevice): String {
        val sb = StringBuilder(describe(d))
        val maker = try { d.manufacturerName } catch (_: Exception) { null }
        if (!maker.isNullOrBlank()) sb.append(", maker ").append(maker)
        sb.append(", class ${d.deviceClass}/${d.deviceSubclass}/${d.deviceProtocol}, id ${d.deviceId}, ${d.interfaceCount} interface(s)")
        for (i in 0 until d.interfaceCount) {
            val f = d.getInterface(i)
            sb.append("; if${f.id} class ${f.interfaceClass}/${f.interfaceSubclass}/${f.interfaceProtocol}")
            for (e in 0 until f.endpointCount) {
                val ep = f.getEndpoint(e)
                val type = when (ep.type) {
                    UsbConstants.USB_ENDPOINT_XFER_BULK -> "bulk"
                    UsbConstants.USB_ENDPOINT_XFER_INT -> "int"
                    UsbConstants.USB_ENDPOINT_XFER_CONTROL -> "ctrl"
                    else -> "iso"
                }
                sb.append(" ep").append(Integer.toHexString(ep.address)).append(' ').append(type)
                    .append(if (ep.direction == UsbConstants.USB_DIR_IN) " in " else " out ").append(ep.maxPacketSize)
            }
        }
        sb.append(", permission ").append(try { usb.hasPermission(d) } catch (_: Exception) { "?" })
        return sb.toString()
    }

    private fun exceptionText(e: Exception): String =
        e.javaClass.simpleName + (e.message?.let { ": ${it.take(160)}" } ?: "")

    private fun findDevice(): UsbDevice? =
        prober().findAllDrivers(usb).firstOrNull()?.device

    private fun prober(): UsbSerialProber {
        val table = UsbSerialProber.getDefaultProbeTable()
        // CH9102 (and CH343) are CDC-ACM chips, not CH340s: the CH34x driver's init
        // fails on them ("Expected 0x0 byte, but get 0x9").
        table.addProduct(0x1A86, 0x55D4, CdcAcmSerialDriver::class.java)
        return UsbSerialProber(table)
    }

    private fun acquireWake() {
        if (wake?.isHeld == true) return
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "copilot:usb").apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWake() {
        try { if (wake?.isHeld == true) wake?.release() } catch (_: Exception) { }
        wake = null
    }

    private fun Intent.device(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else @Suppress("DEPRECATION") getParcelableExtra(UsbManager.EXTRA_DEVICE)

    companion object {
        const val ACTION_PERMISSION = "com.copilot.amaze.USB_PERMISSION"
    }
}

