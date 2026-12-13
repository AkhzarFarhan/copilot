package com.copilot.amaze.link

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import com.hoho.android.usbserial.driver.Ch34xSerialDriver
import com.hoho.android.usbserial.driver.ProbeTable
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

class UsbLink(
    private val context: Context,
    private val onBytes: (ByteArray, Int, Int) -> Unit,
    private val onConnectionChanged: (Boolean, String?) -> Unit = { _, _ -> }
) {
    companion object {
        const val ACTION_USB_PERMISSION = "com.copilot.amaze.USB_PERMISSION"
        private const val ACTION_USB_DETACHED = UsbManager.ACTION_USB_DEVICE_DETACHED
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val writeThread = HandlerThread("usb-write").apply { start() }
    private val writeHandler = Handler(writeThread.looper)
    private val commandQueue = ArrayBlockingQueue<String>(64)
    private val readBuffer = ByteArray(16384)

    @Volatile private var port: UsbSerialPort? = null
    @Volatile private var readThread: Thread? = null
    @Volatile private var running = false
    private var wakeLock: PowerManager.WakeLock? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val device = intent.usbDeviceExtra()
                    if (granted && device != null) openDevice(device)
                    else onConnectionChanged(false, "USB permission denied")
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    intent.usbDeviceExtra()?.let { requestOrOpen(it) }
                }
                ACTION_USB_DETACHED -> {
                    val device = intent.usbDeviceExtra()
                    val current = port?.device
                    if (device == null || current?.deviceId == device.deviceId) close()
                }
            }
        }
    }

    fun register() {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(ACTION_USB_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
    }

    fun unregister() { runCatching { context.unregisterReceiver(receiver) } }

    fun findDevice(): UsbDevice? =
        prober().findAllDrivers(usbManager).firstOrNull()?.device
            ?: usbManager.deviceList.values.firstOrNull { isLikelySerialDevice(it) }

    fun requestOrOpen(device: UsbDevice) {
        if (usbManager.hasPermission(device)) {
            openDevice(device)
        } else {
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_IMMUTABLE else 0
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
            val pending = PendingIntent.getBroadcast(context, 0, intent, flags)
            usbManager.requestPermission(device, pending)
            onConnectionChanged(false, "USB permission pending")
        }
    }

    fun tryOpenExisting(): Boolean {
        val device = findDevice() ?: return false
        requestOrOpen(device)
        return true
    }

    fun send(json: String) {
        if (commandQueue.offer(json)) writeHandler.post { drainWrites() }
    }

    fun isOpen(): Boolean = port?.isOpen == true

    fun close() {
        running = false
        val p = port
        port = null
        runCatching { p?.close() }
        releaseWakeLock()
        onConnectionChanged(false, "USB closed")
    }

    fun release() {
        running = false
        close()
        writeThread.quitSafely()
    }

    private fun drainWrites() {
        val p = port ?: return
        while (true) {
            val json = commandQueue.poll() ?: break
            try {
                p.write((json + "\r\n").toByteArray(Charsets.UTF_8), 200)
            } catch (_: Exception) {
                close()
                break
            }
        }
    }

    private fun openDevice(device: UsbDevice) {
        if (port?.isOpen == true && port?.device?.deviceId == device.deviceId) return
        close()
        val driver = prober().probeDevice(device) ?: run {
            onConnectionChanged(false, "Unsupported USB serial device")
            return
        }
        val candidatePort: UsbSerialPort = driver.ports.firstOrNull() ?: run {
            onConnectionChanged(false, "No serial port on USB device")
            return
        }
        val connection = usbManager.openDevice(device) ?: run {
            onConnectionChanged(false, "Could not open USB device")
            return
        }
        try {
            candidatePort.open(connection)
            candidatePort.setParameters(
                921600, UsbSerialPort.DATABITS_8,
                UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE
            )
            // Deliberately do not call setDTR/setRTS: the ESP32 DevKit auto-reset
            // circuit would reset the firmware every time the app connects.
        } catch (e: Exception) {
            runCatching { candidatePort.close() }
            runCatching { connection.close() }
            onConnectionChanged(false, e.message ?: "USB open failed")
            return
        }
        port = candidatePort
        acquireWakeLock()
        running = true
        commandQueue.clear()
        onConnectionChanged(true, null)
        startReadLoop(candidatePort)
        drainWrites()
    }

    private fun startReadLoop(activePort: UsbSerialPort) {
        readThread?.interrupt()
        val thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            while (running && port === activePort) {
                try {
                    val n = activePort.read(readBuffer, 200)
                    if (n > 0) onBytes(readBuffer.copyOf(n), 0, n)
                } catch (_: IOException) {
                    if (running) close()
                    break
                } catch (_: Exception) {
                    if (running) close()
                    break
                }
            }
        }, "usb-read")
        thread.isDaemon = true
        readThread = thread
        thread.start()
    }

    private fun prober(): UsbSerialProber {
        val table = ProbeTable().apply {
            addProduct(0x1A86, 0x55D4, Ch34xSerialDriver::class.java) // CH9102
        }
        return object : UsbSerialProber(table) {
            override fun probeDevice(device: UsbDevice): UsbSerialDriver? =
                super.probeDevice(device) ?: UsbSerialProber.getDefaultProber().probeDevice(device)

            override fun findAllDrivers(usbManager: UsbManager): MutableList<UsbSerialDriver> {
                val found = mutableListOf<UsbSerialDriver>()
                found.addAll(super.findAllDrivers(usbManager))
                found.addAll(
                    UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
                        .filter { candidate -> found.none { it.device.deviceId == candidate.device.deviceId } }
                )
                return found
            }
        }
    }

    private fun isLikelySerialDevice(device: UsbDevice): Boolean =
        (device.vendorId == 0x10C4 && device.productId == 0xEA60) ||
            (device.vendorId == 0x1A86 && (device.productId == 0x7523 || device.productId == 0x55D4))

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AmazeCoPilot:usb")
        wakeLock?.setReferenceCounted(false)
        wakeLock?.acquire(TimeUnit.HOURS.toMillis(12))
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }
}

private fun Intent.usbDeviceExtra(): UsbDevice? =
    if (Build.VERSION.SDK_INT >= 33) {
        getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }

