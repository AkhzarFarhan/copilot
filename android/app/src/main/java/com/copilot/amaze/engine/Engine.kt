package com.copilot.amaze.engine

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.copilot.amaze.audio.AlertPlayer
import com.copilot.amaze.core.AlertEvent
import com.copilot.amaze.core.AlertPolicy
import com.copilot.amaze.core.AppSide
import com.copilot.amaze.core.BannerSlot
import com.copilot.amaze.core.BootInfo
import com.copilot.amaze.core.CarState
import com.copilot.amaze.core.ClockAlign
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.Console
import com.copilot.amaze.core.ConsoleEntry
import com.copilot.amaze.core.Counters
import com.copilot.amaze.core.Debouncer
import com.copilot.amaze.core.Dtc
import com.copilot.amaze.core.Fix
import com.copilot.amaze.core.FocusSelector
import com.copilot.amaze.core.GpsInfo
import com.copilot.amaze.core.GpsTrack
import com.copilot.amaze.core.LineSplitter
import com.copilot.amaze.core.LinkDoctor
import com.copilot.amaze.core.LinkChain
import com.copilot.amaze.core.Trace
import com.copilot.amaze.core.LinkState
import com.copilot.amaze.core.MountInfo
import com.copilot.amaze.core.Obd
import com.copilot.amaze.core.Parser
import com.copilot.amaze.core.ParserSink
import com.copilot.amaze.core.RoadAhead
import com.copilot.amaze.core.RoadMemory
import com.copilot.amaze.core.SelfCheck
import com.copilot.amaze.core.SafeFile
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.QuietTrial
import com.copilot.amaze.core.SpeedCal
import com.copilot.amaze.core.Telemetry
import com.copilot.amaze.core.TimeSource
import com.copilot.amaze.core.TipLimit
import com.copilot.amaze.core.TripBook
import com.copilot.amaze.core.TripGrade
import com.copilot.amaze.core.TripReport
import com.copilot.amaze.core.TripRow
import com.copilot.amaze.core.TrustedClock
import com.copilot.amaze.core.VoiceLines
import com.copilot.amaze.core.bool
import com.copilot.amaze.core.long
import com.copilot.amaze.core.num
import com.copilot.amaze.core.str
import com.copilot.amaze.demo.DemoPlayer
import com.copilot.amaze.link.BundledFirmware
import com.copilot.amaze.link.Esp32Flasher
import com.copilot.amaze.link.UsbLink
import com.copilot.amaze.log.SessionLogger
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * The app's engine: one per process, independent of the UI and of the service.
 *
 * - The USB read thread hands complete lines to [onUsbBytes]; IMU lines are only
 *   counted and logged, JSON lines are logged and posted to the "engine" thread.
 * - Everything that changes app-side state runs on the "engine" thread.
 * - The UI calls [snapshot] a few times per second; it never waits on the engine.
 *
 * Two data sources share this code: the real car, and the demo drive
 * (separate state, nothing saved, nothing sent).
 */
class Engine(private val app: Context) {
    /** Time for everything that is saved, shown or sent. Only the trace keeps the head unit's own clock. */
    val clock = TrustedClock(SystemClock::elapsedRealtime, System::currentTimeMillis)
    val prefs = Prefs(app)
    val store = Store(app)
    val logger = SessionLogger(app, prefs.logCapMb, clock::now)
    val player = AlertPlayer(app)
    val welcome = Welcome(app, prefs, player)

    /** Engine sound: follows the shown data source (car or demo). */
    val engineSound = com.copilot.amaze.audio.EngineSound(
        live = {
            val s = shown()
            val now = SystemClock.elapsedRealtime()
            val rpm = s.state.obd(Obd.RPM, now)
            val t = s.state.telemetry(now)
            val thr = s.state.obd(Obd.THR, now)?.let { (it - 12.0) / 70.0 } ?: 0.0
            val load = s.state.obd(Obd.LOD, now)?.let { (it - 25.0) / 65.0 } ?: 0.0
            rpm to if (t?.cut == true) 0.0 else maxOf(thr, load).coerceIn(0.0, 1.0)
        },
        settings = {
            Triple(prefs.getLong("engine_sound") == 1L, prefs.getString("engine_profile") ?: "v8",
                when (prefs.getLong("engine_vol")) { 0L -> 0.35; 2L -> 0.9; else -> 0.6 })
        },
        alertBusy = { player.busy }
    )

    /** Louder music with speed; off until switched on in Settings. */
    val speedVolume = com.copilot.amaze.audio.SpeedVolumeControl(app, prefs) { player.busy }

    /** New alerts that run silently first. Engine thread only; the UI reads [trialViews]. */
    private val trial = QuietTrial()
    @Volatile var trialViews: List<QuietTrial.View> = trial.views(); private set

    val dtc: Dtc by lazy {
        try { Dtc.parse(app.assets.open("dtc_en.json").bufferedReader().readText()) } catch (_: Exception) { Dtc.EMPTY }
    }

    private val thread = HandlerThread("engine").apply { start() }
    private val h = Handler(thread.looper)

    /** Connection problems in plain words (Diagnostics → Console; Car Link `diag`). */
    val console = Console()
    private val doctor = LinkDoctor(console, clock::now)
    private val consoleFile get() = java.io.File(store.dir, "console.jsonl")
    private var consoleSaved = -1L
    private var consoleSavedAt = 0L
    private val junkLines = AtomicLong()
    private val jsonLines = AtomicLong()
    /** Wall ms of the newest ESP32 scanner/ECU warning or error. */
    @Volatile private var espObdProblemAt: Long? = null

    // ---- Exhaustive trace (DIAGNOSTICS_PLAN.md): counters since the port opened
    private val bytesIn = AtomicLong()
    @Volatile private var lastByteMs: Long? = null
    private val rawTraced = java.util.concurrent.atomic.AtomicInteger()
    private val junkTraced = java.util.concurrent.atomic.AtomicInteger()
    private val parseErrTraced = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var junkSample: String? = null
    private var parseErrorsAtOpen = 0L
    /** Latest raw ESP32 state line per type (BOOT, CONFIG, DIAG, …, elm) for the report. */
    private val lastRaw = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var lastDiagTraced = 0L
    private val espTrcSeen = LinkedHashSet<String>()
    @Volatile private var heartbeatWhy: String? = "link closed"
    private var lastPulse = 0L
    private var pulseBytes = 0L
    private var pulseJson = 0L
    private var pulseJunk = 0L

    enum class Send { SENT, NOT_CONNECTED, DEMO }

    // ---------------------------------------------------------------- sessions

    inner class Session(val demo: Boolean) : ParserSink {
        val state = CarState()
        val parser = Parser(state, this)
        /** The ESP32's own clock against Android's. */
        val espClock = ClockAlign()
        val focus = FocusSelector()
        val banner = BannerSlot()
        val debounce = Debouncer()
        val tips = TipLimit()
        /** The newest bump the car felt, for "+ Breaker". */
        var felt: RoadMemory.Point? = null
        var feltAt = 0L
        val road = RoadMemory()
        val track = GpsTrack()
        val speedCal = SpeedCal()
        val book = TripBook(bootCount) { row -> onTripFinished(this, row) }
        /** Which alerts work on this car, and which never did. */
        val check = SelfCheck()
        val pendingHits = ArrayList<AlertEvent>()
        /** Newest first, with the running trip. */
        var history: List<TripRow> = emptyList()
        var roadWarn: RoadMemory.Point? = null
        var roadWarnDist: Double? = null
        var roadWarnUntil = 0L
        var gps: Location? = null
        var gpsAtMs = 0L
        var speedCalReading: SpeedCal.Reading? = null
        var teleLost = true
        var curNow = 0L
        var curTime = clock.read()
        var lastRoadPersist = 0L
        var nearest: List<RoadNear> = emptyList()
        var nearestAt = 0L
        var calMountStartKm: Double? = null
        var countsAt = 0L
        @Volatile var lastNearest: List<RoadNear> = emptyList()
        @Volatile var side = AppSide(demo = demo)
        /** Trip report on screen, or null. */
        var report: TripReport? = null
        /** When the engine was first seen off at standstill (0 = running or moving). */
        var offSince = 0L
        /** Moved faster than walking pace since the last report. */
        var drove = false
        /** Moving since the last stop that was saved. */
        var moving = false

        override fun onEspTime(espT: Long) {
            espClock.note(espT, curNow)
            if (!demo && !keyOnChecked) {
                keyOnChecked = true
                if (espT < 90_000) onKeyOn()      // ESP32 just powered up with the head unit: key-on
            }
        }

        override fun onTelemetry(t: Telemetry) {
            teleLost = false
            book.onTelemetry(t, curNow, curTime.wall, day.key(curTime), state.price(),
                state.obd(Obd.ECT, curNow), state.obd(Obd.RPM, curNow), curTime.source)
            check.onTelemetry(t, curNow, curTime, gps = gps != null && curNow - gpsAtMs < 5_000, speech = player.warns) {
                state.obd(it, curNow)
            }
        }

        override fun onSummary(type: String, o: JSONObject) = check.onSummary(type, o, curTime)

        override fun onEvent(e: AlertEvent) = handleEvent(this, e)

        override fun onBoot(b: BootInfo) {
            espClock.reset()
            track.clear()
            if (!demo) doctor.onBoot(curNow, b.fw, b.rstName, b.boots)
        }

        override fun onBootInfo(b: BootInfo, again: Boolean) {
            if (!demo) doctor.onFirmware(b.fw)
            check.onFirmware(b.fw)
            book.onBootInfo(b.boots, b.tripRestored, again)
        }

        override fun onEspLog(o: JSONObject, again: Boolean) {
            if (!demo) espLog(this, o, again)
        }

        override fun onEspTrace(o: JSONObject, again: Boolean) {
            if (demo) return
            val key = "${state.bootInfo()?.boots}:${o.long("n")}"
            if (!espTrcSeen.add(key)) return
            while (espTrcSeen.size > 600) espTrcSeen.remove(espTrcSeen.first())
            Trace.log("ESP." + (o.str("c") ?: "?"), (if (again) "(replay) " else "") + "@${o.long("t")?.let { it / 1000.0 } ?: "?"}s " + (o.str("m") ?: ""))
        }

        override fun onConfig() {
            if (demo) return
            configSinceOpen = true
            if (statusSentAt > 0) lastRtt = curNow - statusSentAt
            syncImuOut()
            if (linkOpen) flushPendingSets()
        }
    }

    data class RoadNear(val type: String, val distanceM: Double, val hits: Int, val passes: Int)

    private val real = Session(demo = false)
    private val trips = TripSaver(store, real.book, ::lifetimeKm) { carLink.onTrip(it, demo = false) }
    @Volatile private var demo: Session? = null
    private var demoPlayer: DemoPlayer? = null

    private fun shown(): Session = demo ?: real

    // ---------------------------------------------------------------- link

    data class FlashStatus(
        val active: Boolean = false,
        val stage: String = "",
        val detail: String = "",
        val fraction: Float = 0f,
        val result: String? = null,
        val error: String? = null
    )

    val bundledFirmware: BundledFirmware.Info? by lazy { BundledFirmware.loadInfo(app.assets) }
    @Volatile var flashStatus = FlashStatus(); private set

    val updater = com.copilot.amaze.update.AppUpdater(
        cacheDir = app.cacheDir,
        currentVersionCode = com.copilot.amaze.BuildConfig.VERSION_CODE,
        currentVersionName = com.copilot.amaze.BuildConfig.VERSION_NAME,
        apiUrl = testUpdateUrl ?: com.copilot.amaze.update.AppUpdater.DEFAULT_API_URL
    )

    @Volatile private var link: UsbLink? = null
    @Volatile var linkState = LinkState.NO_DEVICE; private set
    @Volatile var linkText = "ESP32 not plugged in"; private set
    @Volatile private var linkOpen = false
    @Volatile var dashboardVisible = false
    private var configSinceOpen = false
    @Volatile private var keyOnChecked = true
    private var statusSentAt = 0L
    private var lastRtt: Long? = null
    private var lastHeartbeat = 0L
    private var lastImuSet = Long.MIN_VALUE / 4
    private val heartbeats = AtomicLong()
    private val imuCount = AtomicInteger()
    private val splitter = LineSplitter { buf, len -> onLine(buf, len) }

    fun attachLink(l: UsbLink) { link = l }

    fun detachLink() {
        link = null
        linkOpen = false
        linkState = LinkState.NO_DEVICE
        linkText = "Stopped"
        h.post { onLinkClosed() }
    }

    val linkListener = object : UsbLink.Listener {
        override fun onLinkState(state: LinkState, text: String) {
            if (state != linkState || text != linkText) Trace.log("LINK", "${state.name.lowercase()}: $text")
            linkState = state
            linkText = text
        }

        override fun onOpened() {
            splitter.reset()
            bytesIn.set(0)
            lastByteMs = null
            rawTraced.set(0)
            junkTraced.set(0)
            parseErrTraced.set(0)
            junkSample = null
            parseErrorsAtOpen = real.parser.errors
            Trace.log("LINK", "port open: recording the first $RAW_TRACE_LINES lines raw; sending status")
            linkOpen = true
            keyOnChecked = false
            h.post {
                doctor.onOpened(SystemClock.elapsedRealtime())
                if (demo != null) stopDemoNow()
                configSinceOpen = false
                sendStatus()
                h.postDelayed({ if (linkOpen && !configSinceOpen) sendStatus() }, 2_000)
            }
        }

        override fun onClosed() {
            Trace.log("LINK", "port closed after ${bytesIn.get()} bytes, ${jsonLines.get()} JSON lines total")
            linkOpen = false
            h.post {
                doctor.onClosed()
                onLinkClosed()
            }
        }

        override fun onBytes(buf: ByteArray, len: Int) {
            bytesIn.addAndGet(len.toLong())
            lastByteMs = SystemClock.elapsedRealtime()
            splitter.feed(buf, 0, len)
        }

        override fun onLog(code: String, detail: String?) {
            h.post { doctor.onUsb(code, detail) }
        }

        override fun onFlashFinished(success: Boolean) {
            splitter.reset()
            lastByteMs = SystemClock.elapsedRealtime()
            Trace.log("LINK", "USB restored to 921600 after firmware flash (success=$success)")
            h.post {
                doctor.onOpened(SystemClock.elapsedRealtime())
                if (success) {
                    configSinceOpen = false
                    h.postDelayed({ if (linkOpen && !flashStatus.active) sendStatus() }, 1_800)
                }
            }
        }
    }

    /** Called on the USB read thread for each complete line. */
    private fun onLine(buf: ByteArray, len: Int) {
        val now = SystemClock.elapsedRealtime()
        val mode = prefs.logMode
        val raw = rawTraced.get() < RAW_TRACE_LINES && rawTraced.incrementAndGet() <= RAW_TRACE_LINES
        if (raw) Trace.log("RX", "#${rawTraced.get()} " + String(buf, 0, minOf(len, 300), Charsets.UTF_8))
        when {
            len > 1 && buf[0] == 'I'.code.toByte() && buf[1] == ','.code.toByte() -> {
                imuCount.incrementAndGet()
                if (mode == "full") logger.append(buf, 0, len, now)
            }
            buf[0] == '{'.code.toByte() -> {
                jsonLines.incrementAndGet()
                if (mode != "off") logger.append(buf, 0, len, now)
                val line = String(buf, 0, len, Charsets.UTF_8)
                h.post { handleLine(real, line, now, raw) }
            }
            len > 0 -> {                                // not IMU, not JSON: boot noise or a wrong baud rate
                junkLines.incrementAndGet()
                val hex = Trace.hex(buf, len, 24)
                junkSample = hex
                if (!raw && junkTraced.incrementAndGet() <= 10) Trace.log("RX", "unreadable line ($len bytes): $hex")
            }
        }
    }

    /** An ESP32 `LOG` line → console. Replays from this ESP32 boot get their real time back. */
    private fun espLog(s: Session, o: JSONObject, again: Boolean) {
        val code = o.str("code") ?: return
        val lvl = o.str("lvl")?.firstOrNull()?.takeIf { it in "EWI" } ?: 'I'
        val espT = o.long("t")
        val boot = o.long("boot")
        val wallNow = clock.now()
        val wall = if (again && espT != null && boot != null && boot == s.state.bootInfo()?.boots) {
            s.espClock.offset(s.curNow)?.let { off -> wallNow - (s.curNow - (espT + off)) } ?: wallNow
        } else wallNow
        val src = LinkDoctor.espSource(code)
        val e = console.add(lvl, src, code, o.str("msg") ?: code, o.str("hint"), o.str("detail"), wall, boot, o.long("n"), espT)
        if (e != null && !again && e.isProblem && src == "OBD") espObdProblemAt = wall
    }

    private fun onLinkClosed() {
        logger.close()
        real.book.onDataLost()
        real.teleLost = true
        flushTrip()
        persist(force = true)
    }

    private fun sendStatus() {
        statusSentAt = SystemClock.elapsedRealtime()
        link?.send(Commands.STATUS)
    }

    private fun syncImuOut() {
        val l = link ?: return
        if (!linkOpen) return
        val current = real.state.imuOut() ?: return
        val wanted = if (prefs.logMode == "full") 1 else 0
        val now = SystemClock.elapsedRealtime()
        if (current != wanted && now - lastImuSet > 10_000) {
            lastImuSet = now
            l.send(Commands.set("imu_out", wanted.toDouble()))
        }
    }

    // ---------------------------------------------------------------- lines

    private val kindCounts = HashMap<String, Int>()
    private var rates: Map<String, Int> = emptyMap()
    private var imuRate = 0
    private var lastRateAt = 0L

    private fun handleLine(s: Session, line: String, now: Long, traced: Boolean = false) {
        s.curNow = now
        s.curTime = clock.read()
        if (s.demo && line.contains("\"k\":\"G\"")) {
            demoFix(s, line, now)
            return
        }
        val k = s.parser.handle(line, now, s.curTime.wall)
        if (s.demo) return
        if (k == null) {
            if (!traced && parseErrTraced.incrementAndGet() <= 10) Trace.log("RX", "parse error: ${line.take(200)}")
            return
        }
        kindCounts[k] = (kindCounts[k] ?: 0) + 1
        if (k == "D" || k == "E" || k == "S") traceStateLine(k, line, now, traced)
    }

    /** D / E / S lines into the trace (TRC lines arrive via onEspTrace; DIAG once a minute). */
    private fun traceStateLine(k: String, line: String, now: Long, traced: Boolean) {
        val type = Regex("\"type\":\"([A-Z0-9_]+)\"").find(line)?.groupValues?.get(1)
            ?: if (line.contains("\"elm\":")) "elm" else if (k == "E") "EVENT" else k
        if (type == "TRC") return
        if (k == "D" || k == "S") lastRaw[type] = line.take(1200)
        if (traced) return
        if (type == "DIAG") {
            if (now - lastDiagTraced < 60_000) return
            lastDiagTraced = now
        }
        Trace.log("RX", line.take(400))
    }

    private fun handleEvent(s: Session, e: AlertEvent) {
        val now = e.rxMs
        if (e.id in FocusSelector.OVERHEAT_EVENTS) s.focus.noteOverheatEvent(now)
        if (e.id == "ROAD") s.pendingHits += e
        alert(s, e)
    }

    private fun alert(s: Session, e: AlertEvent) {
        val text = AlertPolicy.text(e, dtc::phrase)
        s.check.onEvent(e.id, s.curTime)
        if (trial.holds(e.id, text, clock.now())) { saveTrial(); return }
        if (!s.demo && e.id != "ROAD_AHEAD") carLink.onAlert(e, text)
        val d = AlertPolicy.decide(e, prefs.voice, text)
        if (d.banner && text != null) s.banner.offer(e.prio, text, e.id, e.rxMs)
        if (!d.sound || !s.debounce.allow(e.id, e.prio, e.rxMs)) return
        if (e.id == "REDLINE_BEEP") { player.beep(d.chime ?: "redline_beep"); return }
        if (AlertPolicy.muted(e.prio, SystemClock.elapsedRealtime(), muteUntil)) {
            Trace.log("ALERT", "${e.id} not sounded: muted by the driver")
            return
        }
        val speech = d.speech?.takeIf { s.tips.allow(e.id, e.prio, e.rxMs) }
        if (speech == null && d.speech != null) Trace.log("ALERT", "${e.id} not spoken: three warnings in ten minutes")
        player.play(e.prio, d.chime, speech, d.preempt, spare = if (e.id == "DTC_PENDING" && speech != null) VoiceLines.NEW_CODE else null)
    }

    private fun saveTrial() {
        trialViews = trial.views()
        store.save(trialFile, trial.toJson())
    }

    private val trialFile get() = java.io.File(store.dir, "trials.json")

    /** The owner decides about an alert on trial (Settings). */
    fun chooseTrial(id: String, c: QuietTrial.Choice) = h.post { trial.choose(id, c); saveTrial() }

    // ---------------------------------------------------------------- the pill's quick strip

    /** Warnings and tips make no sound until then (elapsedRealtime); P1 alerts and the redline beep still do. */
    @Volatile private var muteUntil = Long.MIN_VALUE

    /** Milliseconds of "Mute 5 min" left; 0 when not muted. */
    val muteLeftMs: Long get() = (muteUntil - SystemClock.elapsedRealtime()).takeIf { muteUntil != Long.MIN_VALUE && it > 0 } ?: 0L

    fun mute(on: Boolean) {
        muteUntil = if (on) SystemClock.elapsedRealtime() + MUTE_MS else Long.MIN_VALUE
        Trace.log("ALERT", if (on) "muted for 5 minutes by the driver" else "mute ended by the driver")
    }

    /** Where the car is at this moment, for a "+ Breaker" that is tapped a little later. */
    fun here(): Place? {
        val s = shown()
        val now = SystemClock.elapsedRealtime()
        val g = s.gps ?: return null
        if (now - s.gpsAtMs > 3_000 || (g.hasAccuracy() && g.accuracy > 30)) return null
        return Place(g.latitude, g.longitude, if (g.hasBearing()) g.bearing.toDouble() else null, now)
    }

    class Place(val lat: Double, val lon: Double, val heading: Double?, val atMs: Long)

    /** The driver marks a speed breaker at [p]; the car warns of it from the next time on. */
    fun markBreaker(p: Place) = h.post {
        val s = shown()
        val felt = s.felt?.takeIf { p.atMs - s.feltAt in -4_000..12_000 }
        s.road.mark(p.lat, p.lon, p.heading, felt, SystemClock.elapsedRealtime(), clock.now())
        s.nearestAt = 0
        s.countsAt = 0
        Trace.log("ROAD", if (felt != null) "breaker marked by hand at the bump just felt" else "breaker marked by hand")
        if (!s.demo) persist(force = true)
    }

    private fun onTripFinished(s: Session, row: TripRow) {
        if (s.demo) {
            s.history = listOf(row) + s.history
            carLink.onTrip(row, demo = true)
        } else {
            trips.finished(row)
            s.history = trips.history
            s.moving = false
            if (row.km >= REPORT_MIN_KM && trialViews.isNotEmpty()) { trial.onDrive(); saveTrial() }
        }
        offerReport(s, row, finished = true)
    }

    /** Saves the trip so far and sends it to the phone (engine off, USB closed, Trip Summary opened). */
    private fun flushTrip() {
        trips.flush()
        real.history = trips.history
    }

    fun flushCurrentTrip() = h.post { flushTrip() }

    // ---------------------------------------------------------------- trip report

    /** Shows the report card unless the trip is too short, the car is moving, or it was already tapped away. */
    private fun offerReport(s: Session, row: TripRow, finished: Boolean) {
        if (row.km < REPORT_MIN_KM) return
        if ((s.state.telemetry(s.curNow)?.spd ?: 0.0) > REPORT_HIDE_KMH) return
        if (wasDismissed(row)) return
        s.report = TripGrade.report(row, finished, s.history)
        s.drove = false
    }

    private fun wasDismissed(row: TripRow): Boolean {
        val km = prefs.getDouble(PREF_REPORT_KM) ?: return false
        return prefs.getString(PREF_REPORT_TRIP) == row.key && row.km < km + REPORT_MIN_KM
    }

    /** Engine off for a while after a drive: show the trip so far. Moving again hides it. */
    private fun reportTick(s: Session, now: Long, t: Telemetry?, rpm: Double?) {
        val spd = t?.spd
        if (spd != null && spd > REPORT_HIDE_KMH) {
            s.drove = true
            s.offSince = 0
            s.report = null
            return
        }
        val off = t == null || rpm == null || rpm < 300
        if (!off) { s.offSince = 0; return }
        if (s.offSince == 0L) s.offSince = now
        if (s.drove && s.report == null && now - s.offSince >= REPORT_OFF_MS) {
            s.book.current()?.let { offerReport(s, it, finished = false) }
        }
    }

    /**
     * The drive that ended when the head unit switched off with the engine: the saved trip row,
     * while nothing is live and at least a minute after its last data (the ESP32 starts a new
     * trip only once the engine runs again).
     */
    private fun endedDrive(s: Session, now: Long, wall: Long, minKm: Double = REPORT_MIN_KM): TripRow? {
        if (s.state.telemetry(now) != null) return null
        val row = s.book.current() ?: return null
        if (row.km < minKm) return null
        val ago = s.book.sinceLast(now, wall)       // null: the head unit restarted since, long ago or with a new clock
        return row.takeIf { ago == null || ago >= 60_000 }
    }

    /**
     * Key at ACC: the welcome sound, then the last drive's report card and (unless turned off in
     * Settings) a one-line spoken summary after the welcome sound. Each drive is spoken once.
     */
    fun onKeyOn() {
        welcome.onKeyOn()
        player.retryVoice()
        h.post {
            updateDueAt = minOf(updateDueAt, SystemClock.elapsedRealtime() + UPDATE_FIRST_MS)
            updateShown = false
            val s = real
            val wall = clock.now()
            // A drive that seems to end in the future: the head unit's clock is behind and there is no GPS yet.
            val row = endedDrive(s, SystemClock.elapsedRealtime(), wall)
                ?: s.history.firstOrNull()?.takeIf { wall - it.endWallMs <= LAST_DRIVE_MAX_AGE_MS }
                ?: return@post
            if (row.km < REPORT_MIN_KM) return@post
            if (s.report == null) offerReport(s, row, finished = true)
            if (!speakLastDrive || prefs.getString(PREF_SPOKEN) == row.key) return@post
            prefs.putString(PREF_SPOKEN, row.key)
            Trace.log("TRIP", "key-on: speaking the last drive (${"%.1f".format(java.util.Locale.US, row.km)} km)")
            player.playWhenIdle(3, null, spokenSummary(row))
        }
    }

    /** Say the last drive at key-on (default on). */
    var speakLastDrive: Boolean
        get() = prefs.getLong(PREF_SPEAK_LAST) != 0L
        set(v) = prefs.putLong(PREF_SPEAK_LAST, if (v) 1 else 0)

    private fun spokenSummary(r: TripRow): String = buildString {
        append(String.format(java.util.Locale.US, "Last drive: %.1f kilometres", r.km))
        val min = Math.round(r.durationS / 60).toInt()
        if (min >= 1) append(" in ").append(if (min >= 60) "${min / 60} hour ${min % 60} minutes" else "$min minutes")
        r.kml?.let { append(String.format(java.util.Locale.US, ", %.1f kilometres per litre", it)) }
        if (r.rupees >= 1) append(", ${Math.round(r.rupees)} rupees")
        append(".")
    }

    /** The driver tapped the report card away; it stays away for this trip unless another km is driven. */
    fun dismissReport() = h.post {
        val s = shown()
        val r = s.report ?: return@post
        s.report = null
        if (!s.demo) {
            prefs.putString(PREF_REPORT_TRIP, r.row.key)
            prefs.putDouble(PREF_REPORT_KM, r.row.km)
        }
        s.side = s.side.copy(report = null)
    }

    // ---------------------------------------------------------------- GPS

    /** From the GPS thread. */
    fun onLocation(loc: Location) {
        val now = SystemClock.elapsedRealtime()
        val fixMs = loc.elapsedRealtimeNanos / 1_000_000L
        clock.onGps(loc.time, fixMs)
        h.post {
            val espT = real.espClock.toEsp(fixMs, now)
            real.gps = loc
            real.gpsAtMs = now
            val f = Fix(espT ?: -1, loc.latitude, loc.longitude,
                if (loc.hasSpeed()) loc.speed * 3.6 else null,
                if (loc.hasBearing()) loc.bearing.toDouble() else null,
                if (loc.hasAccuracy()) loc.accuracy.toDouble() else null)
            if (espT != null) {
                real.track.add(f)
                if (prefs.logMode != "off" && linkOpen) {
                    logger.appendLine(JSONObject().put("k", "G").put("t", espT).put("lat", f.lat).put("lon", f.lon)
                        .apply {
                            f.speedKmh?.let { put("gspd", Math.round(it * 10) / 10.0) }
                            f.bearing?.let { put("brg", Math.round(it)) }
                            f.accuracyM?.let { put("acc", Math.round(it)) }
                        }.toString(), now)
                }
            }
            processFix(real, f, now)
            if (now - lastLocSaved > 600_000) {
                lastLocSaved = now
                prefs.setLastLocation(f.lat, f.lon)
            }
        }
    }

    private var lastLocSaved = Long.MIN_VALUE / 4

    private fun demoFix(s: Session, line: String, now: Long) {
        val o = try { JSONObject(line) } catch (_: Exception) { return }
        val lat = o.num("lat") ?: return
        val lon = o.num("lon") ?: return
        val f = Fix(o.long("t") ?: 0L, lat, lon, o.num("gspd"), o.num("brg"), o.num("acc"))
        s.track.add(f)
        s.gps = Location("demo").apply {
            latitude = lat; longitude = lon
            f.speedKmh?.let { speed = (it / 3.6).toFloat() }
            f.bearing?.let { bearing = it.toFloat() }
            f.accuracyM?.let { accuracy = it.toFloat() }
        }
        s.gpsAtMs = now
        processFix(s, f, now)
    }

    private fun processFix(s: Session, f: Fix, now: Long) {
        val wall = clock.now()
        s.book.onFix(f.lat, f.lon, f.accuracyM, now)
        val w = s.road.onFix(f.lat, f.lon, f.bearing, f.speedKmh, now, wall)
        if (w != null) {
            s.roadWarn = w.point
            s.roadWarnDist = w.distanceM
            s.roadWarnUntil = now + 10_000
            s.focus.noteRoadAhead(now)
            val text = when {
                w.point.scrape -> "Scraper ahead, crawl"
                w.point.type == "POTHOLE" -> "Pothole ahead"
                else -> "Speed breaker ahead"
            }
            alert(s, AlertEvent("ROAD_AHEAD", 2, text, "soft_bell", true, null, null, now, wall))
        } else {
            val p = s.roadWarn
            if (p != null && f.bearing != null) {
                val along = s.road.alongTo(p, f.lat, f.lon, f.bearing)
                if (along < 0) clearRoadWarn(s) else s.roadWarnDist = along
            }
        }
        s.speedCalReading = s.speedCal.sample(now, f.speedKmh, f.accuracyM, s.state.obd(Obd.SPD, now))
        resolveHits(s, now)
        if (now - s.nearestAt > 5_000) {
            s.nearestAt = now
            s.nearest = s.road.nearest(f.lat, f.lon, 20).map { (p, d) -> RoadNear(p.type, d, p.hits, p.passes) }
        }
    }

    private fun clearRoadWarn(s: Session) {
        s.roadWarn = null
        s.roadWarnDist = null
        s.focus.clearRoadAhead()
    }

    private fun resolveHits(s: Session, now: Long) {
        if (s.pendingHits.isEmpty()) return
        val latest = s.track.latestEspT()
        val iter = s.pendingHits.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            val x = e.extras
            val tHit = x?.long("t_hit") ?: e.espT
            if (tHit == null) {
                iter.remove()
                continue
            }
            val hasAfter = latest != null && latest >= tHit
            if (!hasAfter && now - e.rxMs < 2_500) continue
            iter.remove()
            val pos = s.track.at(tHit) ?: continue
            s.felt = s.road.addHit(pos.lat, pos.lon, pos.bearing, x?.str("type") ?: "BUMP", x?.num("peak_g"),
                x?.num("spd"), x?.bool("scrape") ?: false, now, clock.now())
            s.feltAt = e.rxMs
        }
    }

    // ---------------------------------------------------------------- tick

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            tickSession(real, now)
            demo?.let { tickSession(it, now) }
            heartbeat(now)
            engineSound.poke()
            speedVolume.tick(now, real.state.telemetry(now)?.spd)
            persist(force = false)
            if (now - lastRateAt >= 1_000) {
                rates = HashMap(kindCounts)
                kindCounts.clear()
                imuRate = imuCount.getAndSet(0)
                lastRateAt = now
                val last = real.state.lastLineMs()
                if (logger.fileOpen && (flashStatus.active || last == null || now - last > 30_000)) logger.close()
                val activeLink = linkOpen && demo == null && !flashStatus.active
                doctor.tick(now, activeLink, last, junkLines.get(), jsonLines.get(),
                    real.state.telemetry(now)?.bt == true, espObdProblemAt, activeLink && !player.ready)
                watchClock()
                watchSpeech()
                watchUpdates(now)
                saveConsole(force = false)
                if (now - lastPulse >= 30_000) { lastPulse = now; pulse(now) }
            }
            h.postDelayed(this, 200)
        }
    }

    private fun tickSession(s: Session, now: Long) {
        val t = s.state.telemetry(now)
        if (t == null && !s.teleLost) {
            s.book.onDataLost()
            s.teleLost = true
            // Engine off: save, and send the phone the final numbers while the hotspot is still up.
            if (!s.demo) {
                flushTrip()
                persist(force = true)
            }
        }
        if (s.roadWarn != null && now > s.roadWarnUntil) clearRoadWarn(s)
        resolveHits(s, now)
        val ect = s.state.obd(Obd.ECT, now)
        val rpm = s.state.obd(Obd.RPM, now)
        val mode = s.focus.update(now, ect, t?.grade, t?.brakeIdx, t?.spd, rpm, prefs.alwaysEfficiency)
        reportTick(s, now, t, rpm)
        val time = clock.read()
        val price = s.state.price()
        val ended = if (t == null) endedDrive(s, now, time.wall, minKm = 0.1) else null
        if (!s.demo) {
            val spd = t?.spd
            val stopped = s.moving && spd != null && spd < 1.0
            if (stopped) s.moving = false else if (spd != null && spd >= 5.0) s.moving = true
            trips.tick(now, stopped)
            s.history = trips.history
        }
        val loc = s.gps
        s.side = AppSide(
            demo = s.demo,
            focus = mode,
            roadAhead = s.roadWarn?.let { p -> RoadAhead(s.roadWarnDist ?: 0.0, p.type, p.scrape) },
            steepestClimb = s.focus.steepestClimb,
            trip = s.book.view(now, day.key(time), price),
            report = s.report,
            lastDrive = ended,
            banner = s.banner.active(now),
            gps = loc?.let {
                GpsInfo(if (it.hasSpeed()) it.speed * 3.6 else null, if (it.hasBearing()) it.bearing.toDouble() else null,
                    if (it.hasAccuracy()) it.accuracy.toDouble() else null, now - s.gpsAtMs)
            },
            speedCal = s.speedCalReading?.takeIf { now - s.gpsAtMs < 3_000 },
            tripHistory = s.history,
            roadCounts = if (now - s.countsAt >= 5_000) s.road.counts().also { s.countsAt = now } else s.side.roadCounts,
            calMount = calMount && !s.demo,
            calMountKm = if (calMount && !s.demo) s.calMountStartKm?.let { k -> t?.tripKm?.minus(k) } else null,
            calGear = calGear && !s.demo,
            currentTrip = s.book.current()
        )
        s.lastNearest = s.nearest
    }

    // ---------------------------------------------------------------- time

    /** `Settings.Global.BOOT_COUNT`: tells whether [SystemClock.elapsedRealtime] started again. */
    private val bootCount: Long get() = android.provider.Settings.Global.getInt(app.contentResolver, "boot_count", 0).toLong()

    private var clockSource: TimeSource? = null
    private var clockAhead = 0L
    private var unitZone = TimeZone.getDefault()
    private var shownZone = unitZone

    /** The head unit's own clock was reset, or is minutes off from GPS or the phone. */
    @Volatile var clockWrong = false; private set

    /** Once a second: notes when a better clock turns up or the head unit's one moves, and shows times in the right zone. */
    private fun watchClock() {
        val r = clock.read()
        val ahead = clock.unitAhead()
        if (r.source != clockSource || abs(ahead - clockAhead) > 2_000) {
            clockSource = r.source
            clockAhead = ahead
            clockWrong = !r.known || abs(ahead) > 120_000
            Trace.log("CLOCK", clock.describe())
            if (clockWrong && r.known) doctor.log("clock_wrong", clock.describe())
        }
        val current = TimeZone.getDefault()
        if (current != shownZone) unitZone = current        // Android puts its own zone back when that setting changes
        shownZone = TrustedClock.zone(unitZone, prefs.getString(PREF_PHONE_ZONE), ahead, r.wall)
        if (shownZone != current) TimeZone.setDefault(shownZone)
    }

    /** A paired phone said hello (Car Link thread). */
    fun onPhoneTime(wall: Long, zone: String?) {
        clock.onPhone(wall)
        if (zone != null && zone != prefs.getString(PREF_PHONE_ZONE)) prefs.putString(PREF_PHONE_ZONE, zone)
    }

    private fun heartbeat(now: Long) {
        val why = when {
            link == null || !linkOpen -> "link closed"
            demo != null -> "demo drive playing"
            flashStatus.active -> "flashing firmware"
            !player.ready -> "sound isn't ready"
            else -> null
        }
        if (why != heartbeatWhy) {
            Trace.log("HB", if (why == null) "heartbeats to the ESP32 start" else "heartbeats paused: $why")
            heartbeatWhy = why
        }
        val l = link ?: return
        if (!linkOpen || demo != null || flashStatus.active || !player.ready) return
        if (now - lastHeartbeat < 3_000) return
        lastHeartbeat = now
        heartbeats.incrementAndGet()
        l.send(Commands.HEARTBEAT)
    }

    private fun saveConsole(force: Boolean) {
        val v = console.version
        if (v == consoleSaved) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - consoleSavedAt < 10_000) return
        consoleSaved = v
        consoleSavedAt = now
        store.save(consoleFile, console.save())
    }

    private var checkSavedAt = 0L

    private fun persist(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (force) saveConsole(force = true)
        if (real.road.dirty && (force || now - real.lastRoadPersist >= 60_000)) {
            real.lastRoadPersist = now
            store.save(store.roadFile, real.road.toCsv())
        }
        if (real.check.dirty && (force || now - checkSavedAt >= 5 * 60_000)) {
            checkSavedAt = now
            store.save(store.checkFile, real.check.toJson())
        }
    }

    // ---------------------------------------------------------------- UI API

    /** Screenshot tests only: when set, [snapshot] returns it. */
    @Volatile internal var testSnapshot: Snapshot? = null

    /** Immutable view for the UI. Cheap; call from any thread. */
    fun snapshot(): Snapshot {
        testSnapshot?.let { return it }
        val s = shown()
        val now = SystemClock.elapsedRealtime()
        val side = s.side.copy(
            link = if (s.demo) LinkState.OPEN else linkState,
            linkText = if (s.demo) "Demo drive" else linkText,
            recording = !s.demo && logger.fileOpen && prefs.logMode != "off",
            counters = Counters(
                linesPerSec = rates, imuPerSec = imuRate, parseErrors = s.parser.errors,
                tooLong = splitter.oversize, logDrops = logger.dropped, heartbeats = heartbeats.get(),
                lastRoundTripMs = lastRtt
            ),
            audioReady = player.ready,
            ttsReady = player.speaks,
            voiceReady = player.warns,
            muteLeftMs = muteLeftMs,
            ttsText = player.voiceText,
            phonePaired = carLink.pairedCount,
            phoneConnected = carLink.connectedCount,
            phoneLive = carLink.liveCount > 0
        )
        return s.state.snapshot(now, side)
    }

    /** The real car's snapshot, even while the demo plays (Car Link status). */
    fun realSnapshot(): Snapshot = real.state.snapshot(SystemClock.elapsedRealtime(), real.side)

    /** What has never worked, on the car shown (the real one, or the demo drive). */
    fun selfCheck(): SelfCheck.Report = shown().check.report(Store::date)

    /** The ESP32's lifetime km counter, if it has sent one. */
    private fun lifetimeKm(): Double? = real.state.lifetimeJson()?.num("total_km")

    /** Car Link to the Ubiverse phone app (CARLINK.md). */
    val carLink: com.copilot.amaze.carlink.CarLinkHost by lazy { com.copilot.amaze.carlink.CarLinkHost(app, this) }

    val isDemo: Boolean get() = demo != null
    val isLinkOpen: Boolean get() = linkOpen

    fun send(cmd: String): Send {
        if (demo != null) { Trace.log("TX", "not sent (demo drive): $cmd"); return Send.DEMO }
        if (flashStatus.active) { Trace.log("TX", "not sent (flashing firmware): $cmd"); return Send.NOT_CONNECTED }
        val l = link
        if (l == null || !linkOpen) { Trace.log("TX", "not sent (ESP32 not connected): $cmd"); return Send.NOT_CONNECTED }
        l.send(cmd)
        when (cmd) {
            Commands.STATUS -> statusSentAt = SystemClock.elapsedRealtime()
            Commands.RESET_TRIP -> h.post { real.book.onResetTrip() }
            Commands.CAL_MOUNT_START -> h.post {
                calMount = true
                real.calMountStartKm = real.state.telemetry(SystemClock.elapsedRealtime())?.tripKm
            }
            Commands.CAL_MOUNT_STOP -> calMount = false
            Commands.CAL_GEAR_START -> calGear = true
            Commands.CAL_GEAR_STOP -> calGear = false
        }
        return Send.SENT
    }

    @Volatile private var calMount = false
    @Volatile private var calGear = false

    fun askUsbPermission() = link?.askPermission()

    /** Flashes the bundled firmware in `assets/firmware/`; returns an error string or null if started. */
    fun flashBundled(): String? {
        if (realSnapshot().isDriving) return "Available when parked"
        if (demo != null) return "Stop the demo drive first"
        if (flashStatus.active) return "Firmware update already running"
        val l = link
        if (l == null || !linkOpen) return "Connect the ESP32 over USB first"
        val loaded = BundledFirmware.loadBinary(app.assets).getOrElse {
            return it.message ?: "No bundled firmware in this APK"
        }
        val (info, bytes) = loaded
        return startFlash("${info.fw} (${info.build})", bytes, info.offset, l)
    }

    /** Flashes a user-chosen `.bin` image at 0x10000; returns an error string or null if started. */
    fun flashFirmware(label: String, bytes: ByteArray, offset: Int = BundledFirmware.DEFAULT_OFFSET): String? {
        if (realSnapshot().isDriving) return "Available when parked"
        if (demo != null) return "Stop the demo drive first"
        if (flashStatus.active) return "Firmware update already running"
        val l = link
        if (l == null || !linkOpen) return "Connect the ESP32 over USB first"
        BundledFirmware.validateImage(bytes)?.let { return it }
        return startFlash(label, bytes, offset, l)
    }

    private fun startFlash(label: String, bytes: ByteArray, offset: Int, l: UsbLink): String? {
        if (flashStatus.active) return "Firmware update already running"
        Trace.log("FLASH", "starting firmware flash: $label (${bytes.size} B at 0x${Integer.toHexString(offset)})")
        flashStatus = FlashStatus(active = true, stage = "Starting update", detail = label, fraction = 0f)
        h.post { logger.close() }
        l.flash(
            image = bytes,
            offset = offset,
            onProgress = { p ->
                flashStatus = FlashStatus(
                    active = true,
                    stage = p.stage,
                    detail = p.detail,
                    fraction = p.fraction
                )
            },
            onDone = { res ->
                res.onSuccess { r ->
                    val secs = maxOf(1L, r.elapsedMs / 1000L)
                    val msg = "Updated to $label in $secs s (MD5 verified)"
                    Trace.log("FLASH", "success: $msg (baud=${r.baudUsed}, zlib=${r.compressedBytes} B, md5=${r.md5})")
                    flashStatus = FlashStatus(active = false, stage = "Done", detail = msg, fraction = 1f, result = msg)
                }.onFailure { e ->
                    val msg = e.message ?: "ESP32 firmware update failed"
                    Trace.log("FLASH", "failed: $msg")
                    flashStatus = FlashStatus(active = false, stage = "Failed", detail = msg, fraction = 0f, error = msg)
                }
            }
        )
        return null
    }

    // ---------------------------------------------------------------- speech

    private var speechSaid: Boolean? = null

    /** Says once in the console that nothing can speak, and when it works again. */
    private fun watchSpeech() {
        val works = player.speaks ?: return
        if (works == speechSaid) return
        if (!works) doctor.log("speech_off", player.voiceText) else if (speechSaid == false) doctor.log("speech_on", player.voiceText)
        speechSaid = works
    }

    // ---------------------------------------------------------------- app OTA

    /** When GitHub last answered, and when to ask again (elapsedRealtime: it also runs while the head unit sleeps). */
    @Volatile private var updateAnswerAt: Long? = null
    private var updateDueAt = SystemClock.elapsedRealtime() + UPDATE_FIRST_MS
    private var updateShown = false

    /**
     * Looks for a newer app by itself: soon after the start and each key-on, unless GitHub answered in
     * the last 6 hours. Without an answer (the internet often comes up late) it asks again every 10 minutes.
     * A new version is announced once per key-on, when the car stands and this app is on the screen.
     */
    private fun watchUpdates(now: Long) {
        if (now >= updateDueAt) {
            updateDueAt = now + UPDATE_RETRY_MS
            val last = updateAnswerAt
            if (last == null || now - last >= com.copilot.amaze.update.AppUpdater.AUTO_CHECK_INTERVAL_MS) checkAppUpdate(silent = true)
        }
        if (!updateShown && updater.hasUpdate && dashboardVisible && !flashStatus.active && (real.state.telemetry(now)?.spd ?: 0.0) < 1.0) {
            updateShown = true
            val name = when (val st = updater.state) {
                is com.copilot.amaze.update.AppUpdater.State.Available -> st.release.versionName
                is com.copilot.amaze.update.AppUpdater.State.ReadyToInstall -> st.release.versionName
                else -> return
            }
            shown().banner.offer(3, "App update $name is here: Settings, App", "APP_UPDATE", now)
        }
    }

    /** Asks GitHub for a newer app. */
    fun checkAppUpdate(silent: Boolean = false) = updater.check(silent) { updateAnswerAt = SystemClock.elapsedRealtime() }

    /** Downloads the available update APK; returns an error string if blocked. */
    fun downloadAppUpdate(): String? {
        if (realSnapshot().isDriving) return "Available when parked"
        if (flashStatus.active) return "Wait for the ESP32 firmware update to finish"
        val release = when (val st = updater.state) {
            is com.copilot.amaze.update.AppUpdater.State.Available -> st.release
            is com.copilot.amaze.update.AppUpdater.State.Error -> st.release
            else -> null
        } ?: return "Check for updates first"
        updater.download(release)
        return null
    }

    /** Launches Android's installer for the verified update APK; returns an error string if blocked. */
    fun installAppUpdate(ctx: Context): String? {
        if (realSnapshot().isDriving) return "Available when parked"
        if (flashStatus.active) return "Wait for the ESP32 firmware update to finish"
        val ready = updater.state as? com.copilot.amaze.update.AppUpdater.State.ReadyToInstall
            ?: return "Download the update first"
        h.post {
            flushTrip()
            persist(force = true)
        }
        return com.copilot.amaze.update.AppUpdater.install(ctx, ready.apkFile)
    }

    // ---------------------------------------------------------------- console

    /** The full diagnostic report (Copy, Share, Send to phone, Car Link `diag`). */
    fun consoleReport(entries: List<ConsoleEntry> = console.entries()): String = fullReport(REPORT_TRACE_LINES, entries)

    /** What the Findings are computed from. */
    fun chainInput(): LinkChain.Input {
        val now = SystemClock.elapsedRealtime()
        val s = realSnapshot()
        val l = link
        return LinkChain.Input(
            now = now,
            usbDevices = l?.devices ?: emptyList(),
            serialDevice = l?.serialDevice,
            permission = l?.permission,
            linkState = linkState,
            linkText = linkText,
            openSinceMs = if (linkOpen) l?.openAtMs else null,
            driver = l?.driverName,
            portSetup = l?.portSetup,
            lastOpenError = l?.lastOpenError,
            bytesIn = bytesIn.get(),
            lastByteMs = lastByteMs,
            jsonLines = jsonLines.get(),
            junkLines = junkLines.get(),
            parseErrors = real.parser.errors - parseErrorsAtOpen,
            junkSample = junkSample,
            boot = s.boot,
            diag = s.diag,
            diagRxMs = s.diagRxMs.takeIf { it > 0 },
            heartbeatsSent = heartbeats.get(),
            heartbeatBlocked = if (linkOpen) heartbeatWhy else null,
            elm = s.elm,
            discovery = s.discovery,
            obdConnected = s.obdConnected,
            teleAgeMs = if (s.t != null) 0L else null,
            demo = demo != null,
            elmName = s.config?.str("elm_name")
        )
    }

    /**
     * Header, Findings, Problems, System, Settings, the latest raw ESP32 state
     * lines, then the newest [traceLines] trace entries.
     */
    fun fullReport(traceLines: Int, entries: List<ConsoleEntry> = console.entries()): String {
        val s = realSnapshot()
        val b = s.boot
        val wall = clock.now()
        val nowMs = SystemClock.elapsedRealtime()
        val sb = StringBuilder()
        sb.append("== Amaze Co-Pilot diagnostic report ==\n")
        sb.append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US).format(java.util.Date(wall))).append('\n')
        sb.append("Head unit app ${com.copilot.amaze.BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n")
        sb.append(if (b != null) "ESP32 firmware ${b.fw ?: "?"}${b.build?.let { " ($it)" } ?: ""} · boot ${b.boots ?: "?"} · last reset ${b.rstName ?: "?"}\n" else "ESP32: no BOOT line since the app started\n")
        sb.append("Now: USB ${linkState.name.lowercase()} (${linkText}) · ESP32 ${real.state.lastLineMs()?.let { "last line ${(nowMs - it) / 1000} s ago" } ?: "no line yet"} · OBD ${s.elm ?: if (s.obdConnected) "connected" else "no data"}\n")

        sb.append("\n== Findings ==\n")
        sb.append(try { LinkChain.render(LinkChain.evaluate(chainInput())) } catch (e: Exception) { "could not evaluate: $e\n" })

        sb.append("\n== What has never worked ==\n")
        sb.append(real.check.report(Store::date).render())

        sb.append("\n== Problems (console) ==\n")
        sb.append(Console.report(entries.sortedWith(compareBy({ it.wallMs }, { it.seq })), emptyList()))

        sb.append("\n== System ==\n")
        systemInfo().forEach { sb.append(it).append('\n') }

        sb.append("\n== Settings ==\n")
        sb.append(prefs.dump().entries.joinToString(", ") { "${it.key}=${it.value}" }).append('\n')

        sb.append("\n== Latest ESP32 state lines ==\n")
        if (lastRaw.isEmpty()) sb.append("(none received)\n")
        for (k in listOf("BOOT", "CONFIG", "LIFETIME", "DIAG", "DISCOVERY", "elm", "DTC", "DS18B20")) lastRaw[k]?.let { sb.append(k).append(": ").append(it).append('\n') }
        for ((k, v) in lastRaw) if (k !in setOf("BOOT", "CONFIG", "LIFETIME", "DIAG", "DISCOVERY", "elm", "DTC", "DS18B20")) sb.append(k).append(": ").append(v).append('\n')

        if (traceLines <= 0) return sb.toString()
        val trace = Trace.app.last(traceLines)
        sb.append("\n== Trace (newest ${trace.size} of ${Trace.app.size()}; Save full log has everything) ==\n")
        sb.append(Trace.render(trace))
        return sb.toString()
    }

    /** Everything about the head unit that can matter for USB, sound and staying alive. */
    private fun systemInfo(): List<String> {
        val out = ArrayList<String>()
        out += "Device ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (${android.os.Build.DEVICE}, board ${android.os.Build.BOARD}, hw ${android.os.Build.HARDWARE}), ABI ${android.os.Build.SUPPORTED_ABIS.joinToString()}"
        out += "Android ${android.os.Build.VERSION.RELEASE} SDK ${android.os.Build.VERSION.SDK_INT}, build ${android.os.Build.DISPLAY}"
        out += "App ${com.copilot.amaze.BuildConfig.VERSION_NAME} (${com.copilot.amaze.BuildConfig.VERSION_CODE})${if (com.copilot.amaze.BuildConfig.DEBUG) " debug" else ""}, up ${SystemClock.elapsedRealtime() / 60_000} min since boot"
        try {
            val pm = app.packageManager
            out += "USB host feature ${pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_USB_HOST)}, Bluetooth ${pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_BLUETOOTH)}"
        } catch (_: Exception) { }
        try {
            val pw = app.getSystemService(android.os.PowerManager::class.java)
            val thermal = if (android.os.Build.VERSION.SDK_INT >= 29) ", thermal status ${pw.currentThermalStatus}" else ""
            out += "Power save ${pw.isPowerSaveMode}, battery optimisation ignored ${pw.isIgnoringBatteryOptimizations(app.packageName)}$thermal"
        } catch (_: Exception) { }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                val us = app.getSystemService(android.app.usage.UsageStatsManager::class.java)
                out += "App standby bucket ${us.appStandbyBucket} (10 active, 20 working set, 30 frequent, 40 rare, 45 restricted)"
            }
        } catch (_: Exception) { }
        try {
            val bi = app.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            if (bi != null) {
                val lvl = bi.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
                val scale = bi.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
                val plug = bi.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0)
                val temp = bi.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
                out += "Battery ${if (lvl >= 0) lvl * 100 / scale else -1}%, plugged $plug, ${temp}°C"
            }
        } catch (_: Exception) { }
        try {
            out += "Storage: ${MountInfo.describe(java.io.File("/proc/mounts").readText(), store.dir.path) ?: "?"}, renames forced ${SafeFile.renamesForced ?: "not yet"}"
        } catch (_: Exception) { }
        try {
            val am = app.getSystemService(android.app.ActivityManager::class.java)
            val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val rt = Runtime.getRuntime()
            out += "Memory: system ${mi.availMem / 1_048_576}/${mi.totalMem / 1_048_576} MB free${if (mi.lowMemory) " (LOW)" else ""}; app heap ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576}/${rt.maxMemory() / 1_048_576} MB"
        } catch (_: Exception) { }
        val sn = realSnapshot()
        out += "Sound ready ${player.ready}, speech ${sn.app.ttsReady} (${sn.app.ttsText}), demo ${demo != null}, recording ${logger.fileOpen} (mode ${prefs.logMode})"
        out += "OTA: ${updater.state.summary()}"
        out += "Car Link: ${try { carLink.describe() } catch (e: Exception) { "?" }}"
        out += "Clock: ${clock.describe()}; time zone ${shownZone.id}${if (shownZone != unitZone) " (head unit ${unitZone.id})" else ""}, locale ${java.util.Locale.getDefault()}"
        return out
    }

    /** Every 30 s into the trace: is data flowing, and is the app healthy. */
    private fun pulse(now: Long) {
        val b = bytesIn.get()
        val j = jsonLines.get()
        val k = junkLines.get()
        val s = real.state.snapshot(now, real.side)
        Trace.log("PULSE", "link ${linkState.name.lowercase()}${link?.openAtMs?.let { if (linkOpen) " ${(now - it) / 1000}s" else "" } ?: ""}" +
            ", in ${(b - pulseBytes) / 30} B/s, ${(j - pulseJson)} JSON + ${(k - pulseJunk)} junk lines/30s" +
            ", kinds ${rates.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}${it.value}" }.ifEmpty { "-" }}/s" +
            ", last line ${real.state.lastLineMs()?.let { "${(now - it) / 1000}s" } ?: "never"} ago" +
            ", parse errors ${real.parser.errors}, heartbeats ${heartbeats.get()}${heartbeatWhy?.let { " (paused: $it)" } ?: ""}")
        Trace.log("PULSE", "obd ${if (s.obdConnected) "connected" else "no"} (elm ${s.elm ?: "-"}, phase ${s.diag?.str("obd_phase") ?: "-"})" +
            ", telemetry ${if (s.t != null) "fresh" else "none"}, sound ${player.ready}, gps ${real.gps?.let { "${(now - real.gpsAtMs) / 1000}s old" } ?: "none"}" +
            ", app heap ${Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1_048_576 }} MB, demo ${demo != null}")
        pulseBytes = b
        pulseJson = j
        pulseJunk = k
    }

    /** Asks the ESP32 to replay what it kept: BOOT, CONFIG, LOG entries and (1.2+) its trace. */
    fun requestEspLogs(): Send = send(Commands.STATUS)

    fun clearConsole() = h.post {
        console.clear()
        Trace.app.clear()
        doctor.log("app_start", "console and trace cleared")
        Trace.log("LIFE", "console and trace cleared by the user")
        saveConsole(force = true)
    }

    /** Report plus the whole saved trace (Save full log). */
    fun fullLogText(): String = fullReport(0) + "\n== Full trace (saved file) ==\n" + Trace.app.fileText()

    /** Reads what the crash handler left, the previous run's exit reason, and the saved console. */
    private fun loadConsole() {
        console.load(store.read(consoleFile))
        val crash = java.io.File(store.dir, CRASH_FILE)
        store.read(crash)?.let { text ->
            val lines = text.lines()
            doctor.log("app_crash", lines.take(14).joinToString("\n").take(1500))
            crash.delete()
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                val am = app.getSystemService(android.app.ActivityManager::class.java)
                val info = am.getHistoricalProcessExitReasons(app.packageName, 0, 1).firstOrNull()
                val seen = prefs.getLong("console_exit_seen") ?: 0L
                if (info != null && info.timestamp > seen) {
                    prefs.putLong("console_exit_seen", info.timestamp)
                    val why = exitReason(info.reason)
                    val detail = why + (info.description?.let { " · ${it.take(120)}" } ?: "")
                    val bad = info.reason in setOf(
                        android.app.ApplicationExitInfo.REASON_CRASH, android.app.ApplicationExitInfo.REASON_CRASH_NATIVE,
                        android.app.ApplicationExitInfo.REASON_ANR, android.app.ApplicationExitInfo.REASON_LOW_MEMORY,
                        android.app.ApplicationExitInfo.REASON_SIGNALED, android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE
                    )
                    if (bad) doctor.log("app_exit", detail)
                }
            } catch (_: Exception) {
            }
        }
        doctor.log("app_start", com.copilot.amaze.BuildConfig.VERSION_NAME)
    }

    private fun exitReason(r: Int): String = when (r) {
        android.app.ApplicationExitInfo.REASON_CRASH -> "crash"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        android.app.ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "killed for memory"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "killed by the system"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "killed for battery/CPU use"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user"
        android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
        android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "app updated"
        else -> "reason $r"
    }

    fun dismissBanner() = h.post { shown().banner.dismiss() }

    fun testChimes() = player.testChimes()
    fun testVoice() = player.testVoice()
    fun testReader() = player.testReader()
    fun startKnobTest() = h.post { speedVolume.startKnobTest(SystemClock.elapsedRealtime()) }

    fun onAudioSettingsChanged() = player.reconfigure(prefs.alertChannel, prefs.boost)

    fun onLogSettingsChanged() {
        logger.capMb = prefs.logCapMb
        if (prefs.logMode == "off") logger.close()
        h.post { syncImuOut() }
    }

    fun recordFill(fill: Store.Fill, newCal: Double?, price: Double) {
        h.post {
            val f = if (fill.totalKm == null) fill.copy(totalKm = lifetimeKm()) else fill
            store.appendFill(f)
            carLink.record(com.copilot.amaze.carlink.CarLink.fill(f))
            prefs.putLong("prev_fill_full", if (fill.full) 1 else 0)
            real.book.onFill()
            flushTrip()
        }
        newCal?.let { setLater("fuel_cal", it) }
        setLater("price", price)
    }

    /** Sends a `set` now, or keeps it and sends it after the next CONFIG from a connected ESP32. */
    fun setLater(key: String, value: Double) {
        if (demo == null && send(Commands.set(key, value)) == Send.SENT) return
        val o = pendingSets()
        o.put(key, value)
        prefs.putString("pending_sets", o.toString())
    }

    private fun pendingSets(): JSONObject = try { JSONObject(prefs.getString("pending_sets") ?: "{}") } catch (_: Exception) { JSONObject() }

    private fun flushPendingSets() {
        val o = pendingSets()
        if (o.length() == 0) return
        val l = link ?: return
        for (k in o.keys()) l.send(Commands.set(k, o.optDouble(k)))
        prefs.putString("pending_sets", null)
    }

    val previousFillFull: Boolean get() = prefs.getLong("prev_fill_full") == 1L

    fun roadNearest(): List<RoadNear> = shown().lastNearest

    fun forgetNearestRoad() = h.post {
        val loc = real.gps ?: return@post
        real.road.forgetNearest(loc.latitude, loc.longitude)
        real.nearestAt = 0
        persist(force = true)
    }

    fun clearRoad() = h.post {
        real.road.clear()
        real.nearest = emptyList()
        persist(force = true)
    }

    /** Service ledger records: key -> (wall ms, total km or null). Main thread only. */
    val service: MutableMap<String, Pair<Long, Double?>> by lazy { loadService() }

    fun markServiceDone(key: String, totalKm: Double?) {
        val wall = clock.now()
        val o = JSONObject()
        synchronized(service) {
            service[key] = wall to totalKm
            for ((k, v) in service) o.put(k, JSONObject().put("wall", v.first).put("km", v.second ?: JSONObject.NULL))
        }
        store.save(store.serviceFile, o.toString())
        carLink.record(com.copilot.amaze.carlink.CarLink.service(key, wall, totalKm))
    }

    /** A copy of the service ledger, safe from any thread. */
    fun serviceCopy(): Map<String, Pair<Long, Double?>> = synchronized(service) { HashMap(service) }

    private fun loadService(): MutableMap<String, Pair<Long, Double?>> {
        val map = HashMap<String, Pair<Long, Double?>>()
        val o = try { JSONObject(store.read(store.serviceFile) ?: "{}") } catch (_: Exception) { JSONObject() }
        for (k in o.keys()) {
            val v = o.optJSONObject(k) ?: continue
            map[k] = (v.long("wall") ?: continue) to v.num("km")
        }
        return map
    }

    // ---------------------------------------------------------------- demo

    /** Plays the bundled demo drive. Refused while the ESP32 is connected. */
    fun startDemo(): Boolean {
        Trace.log("LIFE", "demo drive requested")
        if (linkOpen) return false
        h.post {
            if (demo != null) return@post
            val s = Session(demo = true)
            try {
                s.road.loadCsv(app.assets.open("demo_road.csv").bufferedReader().readText())
            } catch (_: Exception) {
            }
            demo = s
            demoPlayer = DemoPlayer(app.assets, "demo_drive.jsonl",
                onLine = { line -> val now = SystemClock.elapsedRealtime(); h.post { if (demo === s) handleLine(s, line, now) } },
                onEnd = { h.post { if (demo === s) stopDemoNow() } }
            ).also { it.start() }
        }
        return true
    }

    fun stopDemo() = h.post { stopDemoNow() }

    private fun stopDemoNow() {
        if (demo != null) Trace.log("LIFE", "demo drive stopped")
        demoPlayer?.stop()
        demoPlayer = null
        demo = null
    }

    // ---------------------------------------------------------------- start

    private val day = DayKey()

    init {
        Trace.log("LIFE", "engine start: app ${com.copilot.amaze.BuildConfig.VERSION_NAME} (${com.copilot.amaze.BuildConfig.VERSION_CODE}), Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
        Trace.log("CFG", prefs.dump().entries.joinToString(", ") { "${it.key}=${it.value}" })
        h.post {
            SafeFile.onDamage = { name, recovered -> h.post { doctor.log(if (recovered) "file_recovered" else "file_lost", name) } }
            loadConsole()
            trips.load()
            real.history = trips.history
            store.read(store.roadFile)?.let { real.road.loadCsv(it) }
            real.check.load(store.read(store.checkFile))
            trial.load(store.read(trialFile))
            trialViews = trial.views()
            // The head unit switched off with the engine: show that drive now, before the engine starts again.
            endedDrive(real, SystemClock.elapsedRealtime(), clock.now())?.let { offerReport(real, it, finished = true) }
        }
        h.post(tick)
        player.start(prefs.alertChannel, prefs.boost)
    }

    companion object {
        /** Tests only: where to look for updates instead of GitHub. */
        @Volatile internal var testUpdateUrl: String? = null

        /** Lines recorded raw after each USB open. */
        const val RAW_TRACE_LINES = 30
        /** The pill's "Mute 5 min". */
        const val MUTE_MS = 5 * 60_000L
        /** Trace lines in Copy / Share / Send to phone (the saved file has all). */
        const val REPORT_TRACE_LINES = 800

        /** Written by [com.copilot.amaze.App]'s crash handler, read at the next start. */
        const val CRASH_FILE = "console_crash.txt"

        /** Trip report: shortest trip worth one, speed that hides it, and how long the engine must be off. */
        private const val REPORT_MIN_KM = 1.0
        private const val REPORT_HIDE_KMH = 5.0
        private const val REPORT_OFF_MS = 4_000L
        /** A finished drive older than this isn't brought back at key-on. */
        private const val LAST_DRIVE_MAX_AGE_MS = 12 * 3_600_000L
        private const val PREF_SPEAK_LAST = "speak_last_drive"
        private const val PREF_SPOKEN = "spoken_drive"
        private const val PREF_REPORT_TRIP = "report_dismissed_trip"
        private const val PREF_REPORT_KM = "report_dismissed_km"
        private const val PREF_PHONE_ZONE = "phone_zone"

        private const val UPDATE_FIRST_MS = 15_000L
        private const val UPDATE_RETRY_MS = 10 * 60_000L
    }

    /** Local date key (yyyyMMdd), recomputed only when the day changes. */
    private class DayKey {
        private var from = Long.MAX_VALUE
        private var until = Long.MIN_VALUE
        private var zone: TimeZone? = null
        private var cached = ""

        /** Empty while the date isn't known. */
        fun key(t: TrustedClock.Reading): String {
            if (!t.known) return ""
            val wall = t.wall
            val z = TimeZone.getDefault()
            if (wall in from until until && z == zone) return cached
            zone = z
            val c = Calendar.getInstance().apply { timeInMillis = wall }
            cached = String.format(java.util.Locale.US, "%04d%02d%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
            c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
            from = c.timeInMillis
            c.add(Calendar.DAY_OF_MONTH, 1)
            until = c.timeInMillis
            return cached
        }
    }
}
