package com.copilot.amaze.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.copilot.amaze.R
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.engine.Hub
import com.copilot.amaze.gps.GpsSource
import com.copilot.amaze.link.UsbLink
import com.copilot.amaze.overlay.PillOverlay
import com.copilot.amaze.ui.MainActivity
import com.copilot.amaze.ui.Ui

/**
 * The foreground service: keeps the USB link, GPS and the floating pill alive
 * while the car runs. All data handling lives in [Engine].
 */
class CopilotService : Service() {
    private lateinit var engine: Engine
    private var link: UsbLink? = null
    private var gps: GpsSource? = null
    private var pill: PillOverlay? = null
    private var web: com.copilot.amaze.web.PhoneServer? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastText = ""
    private var fgsTypes = -1

    private val housekeeping = object : Runnable {
        override fun run() {
            // GPS only while it is useful: the ESP32 is connected or the dashboard is open.
            if (engine.isLinkOpen || engine.dashboardVisible) gps?.ensureStarted() else gps?.stop()
            val text = engine.linkText.ifBlank { "Running" }
            if (text != lastText) {
                lastText = text
                notifyText(text)
            }
            promoteIfNeeded()
            val w = web ?: com.copilot.amaze.web.PhoneServer(engine).also { web = it }
            if (engine.prefs.getLong("phone_on") == 1L) w.start() else w.stop()
            engine.carLink.update()
            main.postDelayed(this, 2_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        com.copilot.amaze.core.Trace.log("LIFE", "service create")
        running = true
        Ui.init(this)
        engine = Hub.engine(this)
        Ui.setFont(this, engine.prefs.getString("font"))
        createChannel()
        startInForeground()
        val l = UsbLink(this, engine.linkListener)
        engine.attachLink(l)
        l.start()
        link = l
        gps = GpsSource(this) { engine.onLocation(it) }
        pill = PillOverlay(this, engine).also { it.start() }
        main.post(housekeeping)
        val screenFilter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, screenFilter, RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(screenReceiver, screenFilter)
    }

    private var screenOffAt = 0L

    /** Head units that sleep at ACC off: screen on after 2+ minutes off = key-on. */
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val now = android.os.SystemClock.elapsedRealtime()
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> { screenOffAt = now; com.copilot.amaze.core.Trace.log("LIFE", "screen off") }
                Intent.ACTION_SCREEN_ON -> {
                    com.copilot.amaze.core.Trace.log("LIFE", "screen on" + if (screenOffAt != 0L) " after ${(now - screenOffAt) / 1000} s off" else "")
                    if (screenOffAt != 0L && now - screenOffAt >= 120_000) engine.onKeyOn()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        com.copilot.amaze.core.Trace.log("LIFE", "service start: ${intent?.action?.substringAfterLast('.') ?: "restart by Android (sticky)"}")
        when (intent?.action) {
            ACTION_QUIT -> {
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_USB -> link?.kick()
            ACTION_BOOT -> engine.onKeyOn()
            ACTION_REFRESH -> promoteIfNeeded()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        com.copilot.amaze.core.Trace.log("LIFE", "task removed (dashboard swiped away); service keeps running")
        // Keep running: the dashboard being swiped away must not stop alerts.
    }

    override fun onDestroy() {
        com.copilot.amaze.core.Trace.log("LIFE", "service destroy")
        running = false
        main.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) { }
        web?.stop()
        engine.carLink.stop()
        pill?.stop()
        gps?.release()
        engine.detachLink()
        link?.release()
        super.onDestroy()
    }

    private fun stopEverything() {
        pill?.stop()
        pill = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---- foreground ----

    private fun wantedTypes(): Int {
        if (Build.VERSION.SDK_INT < 29) return 0
        var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val background = checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        // Android 14 refuses a location service started from the background without "Allow all the time".
        if (fine && (background || engine.dashboardVisible || Build.VERSION.SDK_INT < 34)) {
            t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        return t
    }

    private fun startInForeground() {
        val n = notification(engine.linkText.ifBlank { "Starting" })
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(NOTIFICATION_ID, n)
            return
        }
        val wanted = wantedTypes()
        try {
            startForeground(NOTIFICATION_ID, n, wanted)
            fgsTypes = wanted
        } catch (_: Exception) {
            try {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                fgsTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } catch (_: Exception) {
                // Last resort: keep running as a started service; GPS may pause in the background.
            }
        }
    }

    /** Adds the location type once allowed (e.g. the dashboard came to the front). */
    private fun promoteIfNeeded() {
        if (Build.VERSION.SDK_INT < 29) return
        val wanted = wantedTypes()
        if (wanted == fgsTypes || (fgsTypes != -1 && wanted and fgsTypes == wanted)) return
        try {
            startForeground(NOTIFICATION_ID, notification(lastText.ifBlank { "Running" }), wanted)
            fgsTypes = wanted
            gps?.ensureStarted()
        } catch (_: Exception) {
        }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Co-Pilot running", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                setSound(null, null)
            }
        )
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val quit = PendingIntent.getService(
            this, 1, Intent(this, CopilotService::class.java).setAction(ACTION_QUIT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Amaze Co-Pilot")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Quit", quit).build())
            .build()
    }

    private fun notifyText(text: String) {
        try { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text)) } catch (_: Exception) { }
    }

    companion object {
        const val ACTION_QUIT = "com.copilot.amaze.QUIT"
        const val ACTION_USB = "com.copilot.amaze.USB"
        const val ACTION_REFRESH = "com.copilot.amaze.REFRESH"
        const val ACTION_BOOT = "com.copilot.amaze.BOOT"
        private const val CHANNEL = "running"
        private const val NOTIFICATION_ID = 7

        @Volatile var running = false
            private set

        /** Starts (or pokes) the service. Safe from activities, receivers and the service itself. */
        fun start(context: Context, action: String? = null) {
            val i = Intent(context, CopilotService::class.java)
            if (action != null) i.action = action
            try {
                context.startForegroundService(i)
            } catch (_: Exception) {
                try { context.startService(i) } catch (_: Exception) { }
            }
        }

        fun quit(context: Context) {
            if (!running) return
            try { context.startService(Intent(context, CopilotService::class.java).setAction(ACTION_QUIT)) } catch (_: Exception) { }
        }
    }
}
