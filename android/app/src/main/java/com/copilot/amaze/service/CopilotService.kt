package com.copilot.amaze.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.app.Notification
import com.copilot.amaze.R
import com.copilot.amaze.audio.AlertEngine
import com.copilot.amaze.data.AppPrefs
import com.copilot.amaze.data.AppStateStore
import com.copilot.amaze.gps.GpsClock
import com.copilot.amaze.gps.GpsSource
import com.copilot.amaze.link.LineSplitter
import com.copilot.amaze.link.UsbLink
import com.copilot.amaze.log.SessionLogger
import com.copilot.amaze.proto.Parser
import com.copilot.amaze.proto.Proto
import com.copilot.amaze.state.AppSideState
import com.copilot.amaze.state.CarState
import com.copilot.amaze.state.FocusModeSelector
import com.copilot.amaze.state.RoadHit
import com.copilot.amaze.ui.MainActivity
import org.json.JSONObject

class CopilotService : Service() {
    companion object {
        const val ACTION_QUIT = "com.copilot.amaze.QUIT"
        const val ACTION_SEND = "com.copilot.amaze.SEND"
        const val EXTRA_JSON = "json"
        const val EXTRA_REPLAY_URI = "replay_uri"
        private const val CHANNEL_ID = "copilot_running"
        private const val NOTIFICATION_ID = 1001

        @Volatile var instance: CopilotService? = null
        @Volatile var latestSnapshot: com.copilot.amaze.state.Snapshot? = null
        @Volatile var usbConnected: Boolean = false
        @Volatile var configReceivedAtMs: Long = 0

        fun sendCommand(context: Context, json: String) {
            val intent = Intent(context, CopilotService::class.java)
                .setAction(ACTION_SEND).putExtra(EXTRA_JSON, json)
            if (instance != null) context.startService(intent)
            else CopilotServiceStarter.start(context, intent)
        }

        fun quit(context: Context) {
            val intent = Intent(context, CopilotService::class.java).setAction(ACTION_QUIT)
            if (instance != null) context.startService(intent)
            else CopilotServiceStarter.start(context, intent)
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

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerThread = HandlerThread("copilot-worker").apply { start() }
    private val worker = Handler(workerThread.looper)
    private val stateHandlers = mutableListOf<(com.copilot.amaze.state.Snapshot) -> Unit>()

    @Volatile private var usbOpen = false
    @Volatile private var lastCommandRoundTripMs: Long? = null
    @Volatile private var heartbeatCount: Long = 0
    @Volatile private var lastConfigSeenMs: Long = 0
    @Volatile private var statusSentAtMs: Long = 0
    @Volatile private var lastHeartbeatMs: Long = 0
    private var sessionLineSeen = false
    private var replayStarted = false

    // Phase C session/fuel-ledger tracking (worker thread only).
    private var sessionActive = false
    private var sessionStartElapsedMs: Long = 0
    private var sessionStartWallMs: Long = 0
    private var baseTripKm: Double? = null
    private var baseTripLitres: Double? = null
    private var baseIdleSeconds: Double? = null
    private var lastPersistMs: Long = 0
    private var sessionP1 = 0
    private var sessionP2 = 0
    private var sessionP3 = 0
    private var sessionSeenSet = false

    private val connectionPoll = object : Runnable {
        override fun run() {
            if (!usbOpen && !replayStarted) usbLink.tryOpenExisting()
            logger.closeIfIdle(SystemClock.elapsedRealtime())
            worker.postDelayed(this, 2000L)
        }
    }

    private val periodic = object : Runnable {
        override fun run() {
            tick()
            worker.postDelayed(this, 200L)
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
        logger = SessionLogger(this).apply { mode = prefs.logMode; start() }
        gpsSource = GpsSource(this, gpsClock) { point, line ->
            worker.post {
                logger.enqueueMarker((line + "\n").toByteArray(Charsets.UTF_8))
                appSide.updatePasses(
                    point.lat, point.lon, point.bearingDeg?.toDouble(), point.speedKmh,
                    SystemClock.elapsedRealtime()
                )
                maybeWarnRoad(point.lat, point.lon, point.bearingDeg?.toDouble(), point.speedKmh)
            }
        }
        alertEngine = AlertEngine(this, prefs) { }
        alertEngine.start()
        parser = Parser(
            state = state,
            onEvent = { alert ->
                if (alert.id in setOf("COOLANT_OVERHEAT", "FAN_NOT_RUNNING", "OVERHEAT_HIGHWAY")) {
                    focusSelector.noteOverheatEvent(alert.receivedElapsedMs)
                }
                alertEngine.handle(alert)
            },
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
                // USB detached/closed ends the session immediately (spec §10.1).
                latestSnapshot?.let { snap -> worker.post { finalizeSession(snap) } }
            }
            updateNotification(open, reason)
        }
        usbLink.register()
        createNotificationChannel()
        startForegroundCompat(false, "ESP32 disconnected")
        if (hasLocationPermission()) gpsSource.start()
        worker.post(connectionPoll)
        worker.post(periodic)
        usbLink.tryOpenExisting()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_QUIT || prefs.quitRequested) {
            prefs.quitRequested = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SEND) {
            intent.getStringExtra(EXTRA_JSON)?.let { sendJson(it) }
        }
        intent?.getStringExtra(EXTRA_REPLAY_URI)?.let { uriText ->
            runCatching { startReplay(Uri.parse(uriText)) }
        }
        if (!usbOpen && !replayStarted) usbLink.tryOpenExisting()
        startForegroundCompat(usbOpen, if (usbOpen) "ESP32 connected" else "ESP32 disconnected")
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Heartbeats and the USB link must survive swiping the app away.
    }

    override fun onDestroy() {
        latestSnapshot?.let { snap -> runCatching { finalizeSession(snap) } }
        runCatching { saveRoadPoints() }
        worker.removeCallbacksAndMessages(null)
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

    fun addSnapshotListener(listener: (com.copilot.amaze.state.Snapshot) -> Unit) {
        synchronized(stateHandlers) { stateHandlers += listener }
    }

    fun removeSnapshotListener(listener: (com.copilot.amaze.state.Snapshot) -> Unit) {
        synchronized(stateHandlers) { stateHandlers.remove(listener) }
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
        com.copilot.amaze.data.RoadMemoryStore.save(store.roadFile, appSide.roadPoints)
    }

    fun persistSession(sessionTripKm: Double, sessionTripLitres: Double, sessionIdleSeconds: Double) {
        store.lastSessionTripKm = sessionTripKm
        store.lastSessionTripLitres = sessionTripLitres
        store.lastSessionIdleSeconds = sessionIdleSeconds
        store.todayIdleSeconds = store.todayIdleSeconds + sessionIdleSeconds
        store.fuelSinceFillLitres = store.fuelSinceFillLitres + sessionTripLitres
        store.kmSinceFill = store.kmSinceFill + sessionTripKm
    }

    fun recordFill(date: String, litres: Double, price: Double, kmSinceFill: Double, wasFull: Boolean) {
        val realKmPerLitre = if (litres > 0) kmSinceFill / litres else null
        val line = listOf(date, litres, price, kmSinceFill, realKmPerLitre ?: "").joinToString(",")
        store.appendLine(store.fillsFile, line)
        store.previousFillWasFull = wasFull
        store.fuelSinceFillLitres = 0.0
        store.kmSinceFill = 0.0
    }


    private fun onLineBytes(bytes: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val now = SystemClock.elapsedRealtime()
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

    private fun handleJsonLine(line: String, nowMs: Long) {
        val espMs = try {
            val value = JSONObject(line).optLong("t", -1L)
            if (value >= 0) value else null
        } catch (_: Exception) {
            null
        }
        if (espMs != null) gpsClock.noteLine(espMs, nowMs)
        parser.handle(line, nowMs)
        if (line.contains("\"CONFIG\"")) {
            lastConfigSeenMs = nowMs
            configReceivedAtMs = nowMs
            if (statusSentAtMs > 0) lastCommandRoundTripMs = nowMs - statusSentAtMs
            maybeSendImuOutSetting()
        }
        publishSnapshot(nowMs, fromLine = true)
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (usbOpen && alertEngine.isReady() && now - lastHeartbeatMs >= 3000L) {
            lastHeartbeatMs = now
            heartbeatCount++
            usbLink.send(Proto.CMD_HEARTBEAT)
        }
        // End-of-session detection: lines stopped for 30 s (USB also finalizes on close).
        if (sessionActive && latestSnapshot != null && !latestSnapshot!!.esp32Connected &&
            now - sessionStartElapsedMs > 30_000L
        ) {
            finalizeSession(latestSnapshot!!)
        } else if (sessionActive && now - lastPersistMs >= 30_000L) {
            latestSnapshot?.let { persistSessionFromSnapshot(it) }
        }
        publishSnapshot(now)
    }

    private fun onTelemetryForSession(snapshot: com.copilot.amaze.state.Snapshot, nowMs: Long) {
        val km = snapshot.tripKm
        val litres = snapshot.tripLitres
        val idle = snapshot.idleSeconds
        if (km == null && litres == null && idle == null) return
        if (!sessionActive) {
            sessionActive = true
            sessionSeenSet = true
            sessionStartElapsedMs = nowMs
            sessionStartWallMs = System.currentTimeMillis()
            baseTripKm = km
            baseTripLitres = litres
            baseIdleSeconds = idle
            lastPersistMs = nowMs
            // A restarted app mid-trip: seed the ledger from the persisted remainder.
            return
        }
        if (nowMs - lastPersistMs >= 30_000L) {
            persistSessionFromSnapshot(snapshot)
        }
    }

    private fun sessionDeltas(snapshot: com.copilot.amaze.state.Snapshot): Triple<Double, Double, Double> {
        val dKm = ((snapshot.tripKm ?: 0.0) - (baseTripKm ?: snapshot.tripKm ?: 0.0)).coerceAtLeast(0.0)
        val dLitres = ((snapshot.tripLitres ?: 0.0) - (baseTripLitres ?: snapshot.tripLitres ?: 0.0)).coerceAtLeast(0.0)
        val dIdle = ((snapshot.idleSeconds ?: 0.0) - (baseIdleSeconds ?: snapshot.idleSeconds ?: 0.0)).coerceAtLeast(0.0)
        return Triple(dKm, dLitres, dIdle)
    }

    private fun persistSessionFromSnapshot(snapshot: com.copilot.amaze.state.Snapshot) {
        if (!sessionActive) return
        val (dKm, dLitres, dIdle) = sessionDeltas(snapshot)
        // Persist current trip deltas without double-counting: store as-is (idempotent overwrite).
        store.lastSessionTripKm = dKm
        store.lastSessionTripLitres = dLitres
        store.lastSessionIdleSeconds = dIdle
        lastPersistMs = snapshot.nowElapsedMs
    }

    private fun finalizeSession(snapshot: com.copilot.amaze.state.Snapshot) {
        if (!sessionActive) return
        val (dKm, dLitres, dIdle) = sessionDeltas(snapshot)
        // Fold this session into the running fuel ledger exactly once.
        store.fuelSinceFillLitres = store.fuelSinceFillLitres + dLitres
        store.kmSinceFill = store.kmSinceFill + dKm
        store.todayIdleSeconds = store.todayIdleSeconds + dIdle
        store.lastSessionTripKm = dKm
        store.lastSessionTripLitres = dLitres
        store.lastSessionIdleSeconds = dIdle
        appendTripRow(snapshot, dKm, dLitres, dIdle)
        sessionActive = false
        baseTripKm = null
        baseTripLitres = null
        baseIdleSeconds = null
        sessionP1 = 0; sessionP2 = 0; sessionP3 = 0
    }

    private fun appendTripRow(snapshot: com.copilot.amaze.state.Snapshot, dKm: Double, dLitres: Double, dIdle: Double) {
        val durationSec = ((System.currentTimeMillis() - sessionStartWallMs) / 1000.0).coerceAtLeast(0.0)
        val startTime = java.text.SimpleDateFormat(
            "yyyy-MM-dd HH:mm", java.util.Locale.US
        ).format(java.util.Date(sessionStartWallMs))
        val avg = if (dLitres > 0) dKm / dLitres else null
        val cutPct = if (dKm > 0) (((snapshot.cutKm ?: 0.0) - (baseTripKm ?: 0.0)).coerceAtLeast(0.0) / dKm * 100.0) else 0.0
        val row = com.copilot.amaze.data.TripRow(
            startTime = startTime,
            durationSec = durationSec,
            km = dKm,
            litres = dLitres,
            costRupees = snapshot.tripCostRupees ?: 0.0,
            avgKmPerLitre = avg,
            idleMinutes = dIdle / 60.0,
            fuelCutPercent = cutPct.coerceIn(0.0, 100.0),
            clutchKj = snapshot.clutchKj ?: 0.0,
            maxCoolant = appSide.maxCoolantCelsius,
            p1 = sessionP1, p2 = sessionP2, p3 = sessionP3
        )
        com.copilot.amaze.data.TripHistory.append(store.tripsFile, row)
    }

    private fun publishSnapshot(nowMs: Long, fromLine: Boolean = false) {
        val snapshot = state.snapshot(nowMs)
        appSide.onSnapshot(snapshot, nowMs)
        focusSelector.update(snapshot, nowMs)
        latestSnapshot = snapshot
        if (fromLine) onTelemetryForSession(snapshot, nowMs)
        val listeners = synchronized(stateHandlers) { stateHandlers.toList() }
        listeners.forEach { listener -> mainHandler.post { listener(snapshot) } }
    }

    private fun sendStatus() {
        statusSentAtMs = SystemClock.elapsedRealtime()
        sendJson(Proto.CMD_STATUS)
    }

    private fun handleAlert(alert: com.copilot.amaze.state.AlertSnapshot) {
        when (alert.priority) {
            1 -> sessionP1++
            2 -> sessionP2++
            else -> sessionP3++
        }
        if (alert.id == "LUG_DOWNSHIFT") appSide.onLugging(alert.receivedElapsedMs)
        if (alert.id != "ROAD") return
        val hitAt = alert.extras?.optLong("t_hit", alert.receivedElapsedMs) ?: alert.receivedElapsedMs
        val point = gpsSource.interpolatedAt(hitAt) ?: return
        if ((point.accuracyM ?: 999f) > 20f) return
        if (kotlin.math.abs(point.esp32Ms - hitAt) > 2000L) return
        val extras = alert.extras
        val hit = RoadHit(
            type = extras?.optString("type", "BUMP") ?: "BUMP",
            tHitMs = hitAt,
            peakG = if (extras?.has("peak_g") == true) extras.optDouble("peak_g") else null,
            speedKmh = if (extras?.has("spd") == true) extras.optDouble("spd") else null,
            scrape = extras?.optBoolean("scrape", false) ?: false
        )
        appSide.addRoadHit(hit, point.lat, point.lon, point.bearingDeg?.toDouble())
        persistRoadPoints()
    }

    private fun maybeWarnRoad(lat: Double, lon: Double, heading: Double?, speedKmh: Double?) {
        val warning = appSide.warningAhead(lat, lon, heading, speedKmh, SystemClock.elapsedRealtime())
            ?: return
        focusSelector.noteRoadAhead(warning.distanceM.toInt(), SystemClock.elapsedRealtime())
        val text = when {
            warning.point.scrape -> "Scraper ahead, crawl"
            warning.point.type == "POTHOLE" -> "Pothole ahead"
            else -> "Speed breaker ahead"
        }
        val alert = com.copilot.amaze.state.AlertSnapshot(
            id = "ROAD_AHEAD",
            priority = 2,
            message = text,
            chime = "soft_bell",
            audio = prefs.voiceLevel != "safety",
            receivedElapsedMs = SystemClock.elapsedRealtime(),
            extras = null
        )
        alertEngine.handle(alert)
    }

    private fun persistRoadPoints() {
        runCatching {
            store.roadFile.parentFile?.mkdirs()
            val text = appSide.roadPoints.joinToString("\n") { point ->
                listOf(
                    point.lat, point.lon, point.headingDeg ?: "", point.type,
                    point.hits, point.passes, point.maxPeakG, point.scrape,
                    point.minHitSpeedKmh ?: "", point.lastSeenMs
                ).joinToString(",")
            }
            store.roadFile.writeText(text, Charsets.UTF_8)
        }
    }

    private fun loadRoadPoints() {
        runCatching {
            if (!store.roadFile.exists()) return
            store.roadFile.readLines(Charsets.UTF_8).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split(',')
                if (parts.size < 10) return@forEach
                appSide.roadPoints += com.copilot.amaze.state.RoadPoint(
                    lat = parts[0].toDoubleOrNull() ?: return@forEach,
                    lon = parts[1].toDoubleOrNull() ?: return@forEach,
                    headingDeg = parts[2].toDoubleOrNull(),
                    type = parts[3],
                    hits = parts[4].toIntOrNull() ?: 0,
                    passes = parts[5].toIntOrNull() ?: 0,
                    maxPeakG = parts[6].toDoubleOrNull() ?: 0.0,
                    scrape = parts[7].toBoolean(),
                    minHitSpeedKmh = parts[8].toDoubleOrNull(),
                    lastSeenMs = parts[9].toLongOrNull() ?: 0L
                )
            }
        }

    }
    private fun startReplay(uri: Uri) {
        if (replayStarted) return
        replayStarted = true
        runCatching {
            val replayClass = Class.forName("com.copilot.amaze.replay.ReplaySource")
            val callback = object : kotlin.jvm.functions.Function1<String, Unit> {
                override fun invoke(line: String): Unit {
                    worker.post { logger.enqueueMarker((line + "\n").toByteArray(Charsets.UTF_8)) }
                    return Unit
                }
            }
            val constructor = replayClass.getConstructor(
                Parser::class.java, GpsClock::class.java,
                Class.forName("kotlin.jvm.functions.Function1")
            )
            val replay = constructor.newInstance(parser, gpsClock, callback)
            replay.javaClass
                .getMethod("start", Context::class.java, Uri::class.java, Float::class.javaPrimitiveType)
                .invoke(replay, this, uri, 1f)
        }.onFailure { replayStarted = false }
    }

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

    private fun startForegroundCompat(open: Boolean, text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= 29) {
            val type = if (hasLocationPermission()) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            runCatching { startForeground(NOTIFICATION_ID, notification, type) }
                .onFailure { runCatching { startForeground(NOTIFICATION_ID, notification) } }
        } else {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
        usbOpen = open
    }
    private fun updateNotification(open: Boolean, reason: String?) {
        val text = if (open) "ESP32 connected" else reason ?: "ESP32 disconnected"
        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun maybeSendImuOutSetting() {
        if (!usbOpen) return
        val snap = state.snapshot(SystemClock.elapsedRealtime())
        val wanted = if (prefs.logMode == "full") 1 else 0
        val current = snap.imuOut ?: return
        if (current != wanted) sendJson(Proto.cmdSet("imu_out", wanted))
    }
}
