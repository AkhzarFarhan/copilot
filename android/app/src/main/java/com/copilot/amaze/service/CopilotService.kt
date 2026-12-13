package com.copilot.amaze.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.copilot.amaze.R
import com.copilot.amaze.audio.AlertEngine
import com.copilot.amaze.data.AppPrefs
import com.copilot.amaze.data.AppStateStore
import com.copilot.amaze.data.RoadMemoryStore
import com.copilot.amaze.data.TripHistory
import com.copilot.amaze.data.TripRow
import com.copilot.amaze.gps.GpsClock
import com.copilot.amaze.gps.GpsSource
import com.copilot.amaze.link.LineSplitter
import com.copilot.amaze.link.UsbLink
import com.copilot.amaze.log.SessionLogger
import com.copilot.amaze.overlay.PillMath
import com.copilot.amaze.overlay.PillOverlay
import com.copilot.amaze.proto.Parser
import com.copilot.amaze.proto.Proto
import com.copilot.amaze.state.AlertSnapshot
import com.copilot.amaze.state.AppSideState
import com.copilot.amaze.state.CarState
import com.copilot.amaze.state.FinishedSession
import com.copilot.amaze.state.FocusModeSelector
import com.copilot.amaze.state.RoadHit
import com.copilot.amaze.state.SessionTracker
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.MainActivity
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * The always-on part of the app: USB link, parser, alerts, logging, drive tracking,
 * road memory and the floating pill. The dashboard only renders what this publishes.
 *
 * Threads: USB bytes arrive on "usb-read" and are split into lines there; every JSON
 * line is then handled on "copilot-worker", which owns the parser, the session
 * tracker and the road memory. UI listeners and the pill run on the main thread.
 */
class CopilotService : Service() {
    companion object {
        const val ACTION_QUIT = "com.copilot.amaze.QUIT"
        const val ACTION_SEND = "com.copilot.amaze.SEND"
        const val EXTRA_JSON = "json"
        private const val CHANNEL_ID = "copilot_running"
        private const val NOTIFICATION_ID = 1001

        /** Dashboard redraw ≤ 5 Hz (UI spec); at least once a second so "stale" shows. */
        private const val TICK_MS = 200L
        private const val IDLE_PUBLISH_MS = 1000L
        /** ROAD events are geotagged once the GPS fix after the hit has arrived. */
        private const val ROAD_GEOTAG_DELAY_MS = 1500L

        @Volatile var instance: CopilotService? = null
        @Volatile var latestSnapshot: Snapshot? = null
        @Volatile var usbConnected: Boolean = false
        @Volatile var configReceivedAtMs: Long = 0

        fun sendCommand(context: Context, json: String) {
            val intent = Intent(context, CopilotService::class.java)
                .setAction(ACTION_SEND).putExtra(EXTRA_JSON, json)
            if (instance != null) context.startService(intent)
            else CopilotServiceStarter.start(context, intent)
        }

        /** Stops the service if it runs. Never starts it just to stop it. */
        fun quit(context: Context) {
            val running = instance
            if (running == null) {
                AppPrefs(context).quitRequested = false
                return
            }
            context.startService(Intent(context, CopilotService::class.java).setAction(ACTION_QUIT))
        }
    }

    private lateinit var prefs: AppPrefs
    private lateinit var store: AppStateStore
    private lateinit var state: CarState
    private lateinit var focusSelector: FocusModeSelector
    private lateinit var appSide: AppSideState
    private lateinit var gpsClock: GpsClock
    private lateinit var logger: SessionLogger
    private lateinit var gpsSource: GpsSource
    private lateinit var alertEngine: AlertEngine
    private lateinit var usbLink: UsbLink
    private lateinit var parser: Parser
    private lateinit var splitter: LineSplitter
    private lateinit var tracker: SessionTracker
    private lateinit var pill: PillOverlay

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerThread = HandlerThread("copilot-worker").apply { start() }
    private val worker = Handler(workerThread.looper)
    private val stateHandlers = mutableListOf<(Snapshot) -> Unit>()
    private val uiPostPending = AtomicBoolean(false)

    @Volatile private var usbOpen = false
    @Volatile private var lastCommandRoundTripMs: Long? = null
    @Volatile private var heartbeatCount: Long = 0
    @Volatile private var statusSentAtMs: Long = 0
    @Volatile private var lastHeartbeatMs: Long = 0
    /** Any line at all (JSON, IMU, text) — the drive ends 30 s after the last one. */
    @Volatile private var lastAnyLineMs: Long = 0
    /** Set when a line changed the state; the next tick publishes. */
    @Volatile private var dirty = false
    private var lastPublishMs: Long = 0

    // Main thread only.
    private var dashboardVisible = false
    /** App-side alerts (road ahead) that the pill shows like ESP32 alerts. */
    @Volatile private var lastAppAlert: AlertSnapshot? = null

    // Replay (debug builds).
    @Volatile private var replay: Any? = null
    @Volatile private var replayActive = false

    private val connectionPoll = object : Runnable {
        override fun run() {
            if (!usbOpen && !replayActive) usbLink.tryOpenExisting()
            logger.closeIfIdle(SystemClock.elapsedRealtime())
            worker.postDelayed(this, 2000L)
        }
    }

    private val periodic = object : Runnable {
        override fun run() {
            runCatching { tick() }
            worker.postDelayed(this, TICK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        store = AppStateStore(this)
        state = CarState()
        focusSelector = FocusModeSelector { prefs.alwaysEfficiency }
        appSide = AppSideState(store)
        gpsClock = GpsClock()
        pill = PillOverlay(this, prefs)
        logger = SessionLogger(this) { prefs.logCapMb * 1024L * 1024L }.apply { mode = prefs.logMode; start() }
        tracker = SessionTracker(store, SystemClock.elapsedRealtime()) { finished -> onDriveFinished(finished) }
        gpsSource = GpsSource(this, gpsClock) { point, line ->
            worker.post {
                if (!replayActive) logger.enqueueMarker((line + "\n").toByteArray(Charsets.UTF_8))
                val now = SystemClock.elapsedRealtime()
                appSide.updatePasses(point.lat, point.lon, point.bearingDeg?.toDouble(), point.speedKmh, now)
                maybeWarnRoad(point.lat, point.lon, point.bearingDeg?.toDouble(), point.speedKmh)
            }
        }
        alertEngine = AlertEngine(this, prefs) { }
        alertEngine.start()
        parser = Parser(
            state = state,
            onEvent = { alert -> onAlert(alert) },
            onBoot = { gpsClock.reset() }
        )
        splitter = LineSplitter { bytes, offset, length -> onLineBytes(bytes, offset, length) }
        usbLink = UsbLink(this, { bytes, offset, length -> splitter.feed(bytes, offset, length) }) { open, reason ->
            usbOpen = open
            usbConnected = open
            if (open) {
                sendStatus()
                worker.postDelayed({ if (usbOpen) sendStatus() }, 2000L)
            } else {
                // USB detached/closed ends the drive at once (spec §10.1).
                worker.post { if (!replayActive) tracker.endNow() }
            }
            updateNotification(open, reason)
        }
        usbLink.register()
        createNotificationChannel()
        startForegroundCompat("ESP32 disconnected")
        // Road memory from earlier drives (spec §10.5).
        worker.post { RoadMemoryStore.load(store.roadFile, appSide.roadPoints) }
        if (hasFineLocation()) gpsSource.start()
        worker.post(connectionPoll)
        worker.post(periodic)
        worker.post { usbLink.tryOpenExisting() }
        // At key-on only the service starts; the pill must show over Android Auto then too.
        mainHandler.post { refreshPill() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every start must reach startForeground() or Android kills the app.
        startForegroundCompat(if (usbOpen) "ESP32 connected" else "ESP32 disconnected")
        if (intent?.action == ACTION_QUIT || prefs.quitRequested) {
            prefs.quitRequested = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SEND) {
            intent.getStringExtra(EXTRA_JSON)?.let { sendJson(it) }
        }
        if (!usbOpen && !replayActive) worker.post { usbLink.tryOpenExisting() }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Heartbeats and the USB link must survive swiping the app away.
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Head unit switched day/night (Auto theme) or rotated: redraw the pill.
        pill.rebuild(latestSnapshot, currentPillAlert(latestSnapshot))
    }

    override fun onDestroy() {
        pill.hide()
        stopReplay()
        // Save the drive in progress without ending it: if the app is restarted while the
        // car keeps running, the same drive continues (SessionTracker resumes it).
        runCatching {
            worker.post { tracker.persistNow(SystemClock.elapsedRealtime()); saveRoadPoints() }
        }
        worker.removeCallbacks(periodic)
        worker.removeCallbacks(connectionPoll)
        if (::alertEngine.isInitialized) { alertEngine.stop(); alertEngine.release() }
        if (::gpsSource.isInitialized) gpsSource.release()
        if (::logger.isInitialized) logger.stop()
        if (::usbLink.isInitialized) { usbLink.unregister(); usbLink.release() }
        workerThread.quitSafely()
        if (instance === this) instance = null
        latestSnapshot = null
        usbConnected = false
        super.onDestroy()
    }

    fun addSnapshotListener(listener: (Snapshot) -> Unit) {
        synchronized(stateHandlers) { stateHandlers += listener }
    }

    fun removeSnapshotListener(listener: (Snapshot) -> Unit) {
        synchronized(stateHandlers) { stateHandlers.remove(listener) }
    }

    /** Called by the dashboard on resume/pause: the pill shows only while it is not on screen. */
    fun setDashboardVisible(visible: Boolean) {
        dashboardVisible = visible
        refreshPill()
        // On Android 14 the location type may be added only while the app is in front.
        if (visible) startForegroundCompat(if (usbOpen) "ESP32 connected" else "ESP32 disconnected")
    }

    /** Pill settings or theme changed. */
    fun onPillSettingsChanged() {
        pill.hide()
        refreshPill()
    }

    fun resetPillPosition() = pill.resetPosition()

    /** Location permission was just granted from the dashboard. */
    fun onLocationPermissionChanged() {
        if (hasFineLocation()) gpsSource.start()
        startForegroundCompat(if (usbOpen) "ESP32 connected" else "ESP32 disconnected")
    }

    fun sendJson(json: String) {
        if (usbOpen) usbLink.send(json)
    }

    fun testChime(name: String) = alertEngine.testChime(name)
    fun testSpeech() = alertEngine.testSpeech()
    fun appSideState(): AppSideState = appSide
    fun focusMode(): FocusModeSelector = focusSelector
    fun prefs(): AppPrefs = prefs
    fun store(): AppStateStore = store
    fun sessionLogger(): SessionLogger = logger
    fun parserRef(): Parser = parser
    fun heartbeatSentCount(): Long = heartbeatCount
    fun lastRoundTripMs(): Long? = lastCommandRoundTripMs
    fun gpsRef(): GpsSource = gpsSource

    fun saveRoadPoints() {
        RoadMemoryStore.save(store.roadFile, appSide.roadPoints.toList())
    }

    fun recordFill(date: String, litres: Double, price: Double, kmSinceFill: Double, wasFull: Boolean) {
        val realKmPerLitre = if (litres > 0) kmSinceFill / litres else null
        val line = listOf(date, litres, price, kmSinceFill, realKmPerLitre ?: "").joinToString(",")
        store.appendLine(store.fillsFile, line)
        store.previousFillWasFull = wasFull
        store.fuelSinceFillLitres = 0.0
        store.kmSinceFill = 0.0
    }

    // ---- Sample-drive replay (debug builds only) -------------------------------------

    fun replayAvailable(): Boolean = isDebuggable() && replayClass() != null

    fun replayRunning(): Boolean = replayActive

    /**
     * Plays the bundled sample drive through the normal pipeline. Refused while the
     * ESP32 is connected, so recorded and live data never mix. Replayed drives are not
     * written to the trip history, fuel ledger or log files.
     */
    fun startSampleReplay(speed: Float = 1f): String? {
        if (!replayAvailable()) return "Replay is only in debug builds"
        if (usbOpen) return "Unplug the ESP32 first"
        if (replayActive) return null
        val cls = replayClass() ?: return "Replay is only in debug builds"
        val ok = runCatching {
            val onLine: (String) -> Unit = { line -> onReplayLine(line) }
            val onEnd: () -> Unit = { replayActive = false; replay = null }
            val source = cls.getConstructor(Function1::class.java, Function0::class.java).newInstance(onLine, onEnd)
            replayActive = true
            val started = cls.getMethod(
                "start", Context::class.java, String::class.java, Float::class.javaPrimitiveType
            ).invoke(source, this, "asset:sample_drive.jsonl", speed) as Boolean
            if (started) replay = source else replayActive = false
            started
        }.getOrDefault(false)
        if (!ok) replayActive = false
        return if (ok) null else "Could not open the sample drive"
    }

    fun stopReplay() {
        val r = replay ?: run { replayActive = false; return }
        runCatching { r.javaClass.getMethod("stop").invoke(r) }
        replay = null
        replayActive = false
    }

    private fun replayClass(): Class<*>? =
        runCatching { Class.forName("com.copilot.amaze.replay.ReplaySource") }.getOrNull()

    private fun isDebuggable(): Boolean = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun onReplayLine(line: String) {
        val now = SystemClock.elapsedRealtime()
        when {
            line.startsWith("I,") -> { lastAnyLineMs = now; state.noteImuLine(now) }
            line.contains("\"k\":\"G\"") -> worker.post { gpsSource.inject(line) }
            line.startsWith("{") -> { lastAnyLineMs = now; worker.post { handleJsonLine(line, now) } }
            else -> { lastAnyLineMs = now; state.noteAnyLine(now) }
        }
    }

    // ---- Line handling ----------------------------------------------------------------

    /** On the USB read thread. */
    private fun onLineBytes(bytes: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val now = SystemClock.elapsedRealtime()
        lastAnyLineMs = now
        val first = bytes[offset].toInt()
        if (first == 'I'.code && length > 1 && bytes[offset + 1] == ','.code.toByte()) {
            state.noteImuLine(now)
            if (prefs.logMode == "full") logger.writeLine(bytes, offset, length, now)
            return
        }
        if (first != '{'.code) {
            state.noteAnyLine(now)
            return
        }
        if (prefs.logMode != "off") logger.writeLine(bytes, offset, length, now)
        val line = String(bytes, offset, length, Charsets.UTF_8)
        worker.post { handleJsonLine(line, now) }
    }

    /** On the worker thread. Each line is parsed once. */
    private fun handleJsonLine(line: String, nowMs: Long) {
        val obj = parser.handle(line, nowMs)
        dirty = true
        if (obj == null) return
        val espMs = obj.optLong("t", -1L)
        if (espMs >= 0) gpsClock.noteLine(espMs, nowMs)
        when (obj.optString("k")) {
            Proto.KIND_TELEMETRY -> if (!replayActive) onTelemetryRow(obj, nowMs)
            Proto.KIND_DIAGNOSTIC -> if (obj.optString("type") == "CONFIG") {
                configReceivedAtMs = nowMs
                if (statusSentAtMs > 0) lastCommandRoundTripMs = nowMs - statusSentAtMs
                maybeSendImuOutSetting()
            }
        }
    }

    private fun onTelemetryRow(obj: JSONObject, nowMs: Long) {
        fun d(name: String): Double? =
            if (obj.has(name) && !obj.isNull(name)) obj.optDouble(name, Double.NaN).takeIf { !it.isNaN() } else null
        tracker.onTelemetry(
            tripKm = d("trip_km"), tripLitres = d("trip_l"), idleSeconds = d("idle_s"),
            cutKm = d("cut_km"), costRupees = d("trip_rs"), clutchKj = d("clutch_kj"),
            coolant = latestSnapshot?.coolant, nowMs = nowMs, wallMs = System.currentTimeMillis()
        )
        appSide.sessionIdleBaseSeconds = tracker.baseIdleSeconds
    }

    /** On the worker thread (parser callback). */
    private fun onAlert(alert: AlertSnapshot) {
        if (alert.id in setOf("COOLANT_OVERHEAT", "FAN_NOT_RUNNING", "OVERHEAT_HIGHWAY")) {
            focusSelector.noteOverheatEvent(alert.receivedElapsedMs)
        }
        alertEngine.handle(alert)
        if (!replayActive) tracker.onAlert(alert.priority)
        if (alert.id == "LUG_DOWNSHIFT") appSide.onLugging(alert.receivedElapsedMs)
        if (alert.id == "ROAD") {
            // Wait for the GPS fix after the hit so its position can be interpolated.
            worker.postDelayed({ geotagRoadHit(alert) }, ROAD_GEOTAG_DELAY_MS)
        }
    }

    private fun geotagRoadHit(alert: AlertSnapshot) {
        val extras = alert.extras
        val hitAt = extras?.optLong("t_hit", -1L)?.takeIf { it >= 0 }
            ?: gpsClock.toEsp32Time(alert.receivedElapsedMs) ?: return
        val point = gpsSource.interpolatedAt(hitAt) ?: return
        if ((point.accuracyM ?: 999f) > 20f) return
        if (kotlin.math.abs(point.esp32Ms - hitAt) > 2000L) return
        val hit = RoadHit(
            type = extras?.optString("type", "BUMP")?.ifBlank { "BUMP" } ?: "BUMP",
            tHitMs = hitAt,
            peakG = if (extras?.has("peak_g") == true) extras.optDouble("peak_g") else null,
            speedKmh = if (extras?.has("spd") == true) extras.optDouble("spd") else null,
            scrape = extras?.optBoolean("scrape", false) ?: false
        )
        appSide.addRoadHit(hit, point.lat, point.lon, point.bearingDeg?.toDouble())
        if (!replayActive) saveRoadPoints()
    }

    private fun maybeWarnRoad(lat: Double, lon: Double, heading: Double?, speedKmh: Double?) {
        val now = SystemClock.elapsedRealtime()
        val warning = appSide.warningAhead(lat, lon, heading, speedKmh, now) ?: return
        focusSelector.noteRoadAhead(warning.distanceM.toInt(), now)
        val text = when {
            warning.point.scrape -> "Scraper ahead, crawl"
            warning.point.type == "POTHOLE" -> "Pothole ahead"
            else -> "Speed breaker ahead"
        }
        val alert = AlertSnapshot(
            id = "ROAD_AHEAD",
            priority = 2,
            message = text,
            chime = "soft_bell",
            audio = prefs.voiceLevel != "safety",
            receivedElapsedMs = now,
            extras = null
        )
        lastAppAlert = alert
        alertEngine.handle(alert)
        dirty = true
    }

    // ---- Drive end --------------------------------------------------------------------

    /** On the worker thread: a drive ended. Folds it into the ledger, today's idle and trip history once. */
    private fun onDriveFinished(f: FinishedSession) {
        store.fuelSinceFillLitres = store.fuelSinceFillLitres + f.litres
        store.kmSinceFill = store.kmSinceFill + f.km
        store.lastSessionTripKm = f.km
        store.lastSessionTripLitres = f.litres
        store.lastSessionIdleSeconds = f.idleSeconds
        store.addTodayIdleSeconds(f.idleSeconds)
        appSide.onSessionFinished(f.idleSeconds)
        appSide.sessionIdleBaseSeconds = tracker.baseIdleSeconds
        val p = f.progress
        val startTime = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
            .format(java.util.Date(p.startWallMs))
        TripHistory.append(
            store.tripsFile,
            TripRow(
                startTime = startTime,
                durationSec = f.durationSec,
                km = f.km,
                litres = f.litres,
                costRupees = f.costRupees,
                avgKmPerLitre = f.avgKmPerLitre,
                idleMinutes = f.idleSeconds / 60.0,
                fuelCutPercent = f.fuelCutPercent,
                clutchKj = p.clutchKj,
                maxCoolant = p.maxCoolant,
                p1 = p.p1, p2 = p.p2, p3 = p.p3
            )
        )
        dirty = true
    }

    // ---- Publishing -------------------------------------------------------------------

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (usbOpen && alertEngine.isReady() && now - lastHeartbeatMs >= 3000L) {
            lastHeartbeatMs = now
            heartbeatCount++
            usbLink.send(Proto.CMD_HEARTBEAT)
        }
        if (!replayActive) {
            if (lastAnyLineMs > 0) tracker.noteLine(lastAnyLineMs)
            tracker.tick(now)
        }
        // One state rebuild per tick at most (≤ 5 Hz), not one per serial line (~20/s).
        if (dirty || now - lastPublishMs >= IDLE_PUBLISH_MS) {
            dirty = false
            lastPublishMs = now
            publishSnapshot(now)
        }
    }

    private fun publishSnapshot(nowMs: Long) {
        val snapshot = state.snapshot(nowMs)
        appSide.onSnapshot(snapshot, nowMs)
        focusSelector.update(snapshot, nowMs)
        latestSnapshot = snapshot
        // Coalesce: if the main thread hasn't drawn the last one yet, don't queue another.
        if (uiPostPending.compareAndSet(false, true)) {
            mainHandler.post {
                uiPostPending.set(false)
                val latest = latestSnapshot ?: return@post
                val listeners = synchronized(stateHandlers) { stateHandlers.toList() }
                listeners.forEach { listener -> runCatching { listener(latest) } }
                refreshPill()
            }
        }
    }

    /** Main thread. */
    private fun refreshPill() {
        val snapshot = latestSnapshot
        val alert = currentPillAlert(snapshot)
        if (dashboardVisible) {
            pill.hide()
            return
        }
        pill.show(snapshot, alert)
        pill.update(snapshot, alert)
    }

    private fun currentPillAlert(snapshot: Snapshot?): AlertSnapshot? {
        val now = SystemClock.elapsedRealtime()
        val alerts = (snapshot?.alerts ?: emptyList()) + listOfNotNull(lastAppAlert)
        return PillMath.pillAlert(alerts.sortedBy { it.receivedElapsedMs }, now)
    }

    private fun sendStatus() {
        statusSentAtMs = SystemClock.elapsedRealtime()
        sendJson(Proto.CMD_STATUS)
    }

    // ---- Notification / foreground ----------------------------------------------------

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Co-Pilot running", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Amaze Co-Pilot foreground service" }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val intent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_IMMUTABLE else 0
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Amaze Co-Pilot")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(intent)
            .build()
    }

    /**
     * The location type is added only when Android allows it at this moment: always with
     * "Allow all the time", and with "while using the app" only while the dashboard is on
     * screen. Started at boot with only "while using", Android 14 would otherwise throw
     * and crash the service; it then runs as a connected-device service and GPS stays off
     * until the dashboard is opened.
     */
    private fun startForegroundCompat(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= 29) {
            val connected = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            val withLocation = hasFineLocation() && (hasBackgroundLocation() || dashboardVisible)
            val ok = withLocation && runCatching {
                startForeground(NOTIFICATION_ID, notification, connected or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            }.isSuccess
            if (!ok) runCatching { startForeground(NOTIFICATION_ID, notification, connected) }
        } else {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private fun updateNotification(open: Boolean, reason: String?) {
        val text = if (open) "ESP32 connected" else reason ?: "ESP32 disconnected"
        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun hasFineLocation(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasBackgroundLocation(): Boolean =
        Build.VERSION.SDK_INT < 29 ||
            checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun maybeSendImuOutSetting() {
        if (!usbOpen) return
        val snap = state.snapshot(SystemClock.elapsedRealtime())
        val wanted = if (prefs.logMode == "full") 1 else 0
        val current = snap.imuOut ?: return
        if (current != wanted) sendJson(Proto.cmdSet("imu_out", wanted))
    }
}
