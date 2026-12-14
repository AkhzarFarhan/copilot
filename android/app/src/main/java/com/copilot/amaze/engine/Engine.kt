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
import com.copilot.amaze.core.LinkState
import com.copilot.amaze.core.Obd
import com.copilot.amaze.core.Parser
import com.copilot.amaze.core.ParserSink
import com.copilot.amaze.core.RoadAhead
import com.copilot.amaze.core.RoadMemory
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.SpeedCal
import com.copilot.amaze.core.Telemetry
import com.copilot.amaze.core.TripBook
import com.copilot.amaze.core.TripRow
import com.copilot.amaze.core.bool
import com.copilot.amaze.core.long
import com.copilot.amaze.core.num
import com.copilot.amaze.core.str
import com.copilot.amaze.demo.DemoPlayer
import com.copilot.amaze.link.UsbLink
import com.copilot.amaze.log.SessionLogger
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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
    val prefs = Prefs(app)
    val store = Store(app)
    val logger = SessionLogger(app, prefs.logCapMb)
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
    val dtc: Dtc by lazy {
        try { Dtc.parse(app.assets.open("dtc_en.json").bufferedReader().readText()) } catch (_: Exception) { Dtc.EMPTY }
    }

    private val thread = HandlerThread("engine").apply { start() }
    private val h = Handler(thread.looper)

    /** Connection problems in plain words (Diagnostics → Console; Car Link `diag`). */
    val console = Console()
    private val doctor = LinkDoctor(console) { System.currentTimeMillis() }
    private val consoleFile get() = java.io.File(store.dir, "console.jsonl")
    private var consoleSaved = -1L
    private var consoleSavedAt = 0L
    private val junkLines = AtomicLong()
    private val jsonLines = AtomicLong()
    /** Wall ms of the newest ESP32 scanner/ECU warning or error. */
    @Volatile private var espObdProblemAt: Long? = null

    enum class Send { SENT, NOT_CONNECTED, DEMO }

    // ---------------------------------------------------------------- sessions

    inner class Session(val demo: Boolean) : ParserSink {
        val state = CarState()
        val parser = Parser(state, this)
        val clock = ClockAlign()
        val focus = FocusSelector()
        val banner = BannerSlot()
        val debounce = Debouncer()
        val road = RoadMemory()
        val track = GpsTrack()
        val speedCal = SpeedCal()
        val book = TripBook { row -> onTripFinished(this, row) }
        val pendingHits = ArrayList<AlertEvent>()
        var history: List<TripRow> = emptyList()
        var roadWarn: RoadMemory.Point? = null
        var roadWarnDist: Double? = null
        var roadWarnUntil = 0L
        var gps: Location? = null
        var gpsAtMs = 0L
        var speedCalReading: SpeedCal.Reading? = null
        var teleLost = true
        var curNow = 0L
        var curWall = 0L
        var lastPersist = 0L
        var lastRoadPersist = 0L
        var nearest: List<RoadNear> = emptyList()
        var nearestAt = 0L
        var calMountStartKm: Double? = null
        var countsAt = 0L
        @Volatile var lastNearest: List<RoadNear> = emptyList()
        @Volatile var side = AppSide(demo = demo)

        override fun onEspTime(espT: Long) {
            clock.note(espT, curNow)
            if (!demo && !keyOnChecked) {
                keyOnChecked = true
                if (espT < 90_000) welcome.onKeyOn()      // ESP32 just powered up with the head unit: key-on
            }
        }

        override fun onTelemetry(t: Telemetry) {
            teleLost = false
            book.onTelemetry(t, curNow, curWall, day.key(curWall), state.price(),
                state.obd(Obd.ECT, curNow), state.obd(Obd.RPM, curNow))
        }

        override fun onEvent(e: AlertEvent) = handleEvent(this, e)

        override fun onBoot(b: BootInfo) {
            clock.reset()
            track.clear()
            if (!demo) doctor.onBoot(curNow, b.fw, b.rstName, b.boots)
        }

        override fun onBootInfo(b: BootInfo, again: Boolean) {
            if (!demo) doctor.onFirmware(b.fw)
            book.onBootInfo(b.boots, b.tripRestored, again)
        }

        override fun onEspLog(o: JSONObject, again: Boolean) {
            if (!demo) espLog(this, o, again)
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
    @Volatile private var demo: Session? = null
    private var demoPlayer: DemoPlayer? = null

    private fun shown(): Session = demo ?: real

    // ---------------------------------------------------------------- link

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
            linkState = state
            linkText = text
        }

        override fun onOpened() {
            splitter.reset()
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
            linkOpen = false
            h.post {
                doctor.onClosed()
                onLinkClosed()
            }
        }

        override fun onBytes(buf: ByteArray, len: Int) = splitter.feed(buf, 0, len)

        override fun onLog(code: String, detail: String?) {
            h.post { doctor.onUsb(code, detail) }
        }
    }

    /** Called on the USB read thread for each complete line. */
    private fun onLine(buf: ByteArray, len: Int) {
        val now = SystemClock.elapsedRealtime()
        val mode = prefs.logMode
        when {
            len > 1 && buf[0] == 'I'.code.toByte() && buf[1] == ','.code.toByte() -> {
                imuCount.incrementAndGet()
                if (mode == "full") logger.append(buf, 0, len, now)
            }
            buf[0] == '{'.code.toByte() -> {
                jsonLines.incrementAndGet()
                if (mode != "off") logger.append(buf, 0, len, now)
                val line = String(buf, 0, len, Charsets.UTF_8)
                h.post { handleLine(real, line, now) }
            }
            len > 0 -> junkLines.incrementAndGet()     // not IMU, not JSON: boot noise or a wrong baud rate
        }
    }

    /** An ESP32 `LOG` line → console. Replays from this ESP32 boot get their real time back. */
    private fun espLog(s: Session, o: JSONObject, again: Boolean) {
        val code = o.str("code") ?: return
        val lvl = o.str("lvl")?.firstOrNull()?.takeIf { it in "EWI" } ?: 'I'
        val espT = o.long("t")
        val boot = o.long("boot")
        val wallNow = System.currentTimeMillis()
        val wall = if (again && espT != null && boot != null && boot == s.state.bootInfo()?.boots) {
            s.clock.offset(s.curNow)?.let { off -> wallNow - (s.curNow - (espT + off)) } ?: wallNow
        } else wallNow
        val src = LinkDoctor.espSource(code)
        val e = console.add(lvl, src, code, o.str("msg") ?: code, o.str("hint"), o.str("detail"), wall, boot, o.long("n"), espT)
        if (e != null && !again && e.isProblem && src == "OBD") espObdProblemAt = wall
    }

    private fun onLinkClosed() {
        logger.close()
        real.book.onDataLost()
        real.teleLost = true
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

    private fun handleLine(s: Session, line: String, now: Long) {
        s.curNow = now
        s.curWall = System.currentTimeMillis()
        if (s.demo && line.contains("\"k\":\"G\"")) {
            demoFix(s, line, now)
            return
        }
        val k = s.parser.handle(line, now, s.curWall) ?: return
        if (!s.demo) kindCounts[k] = (kindCounts[k] ?: 0) + 1
    }

    private fun handleEvent(s: Session, e: AlertEvent) {
        val now = e.rxMs
        if (e.id in FocusSelector.OVERHEAT_EVENTS) s.focus.noteOverheatEvent(now)
        if (e.id == "ROAD") s.pendingHits += e
        alert(s, e)
    }

    private fun alert(s: Session, e: AlertEvent) {
        val text = AlertPolicy.text(e, dtc::phrase)
        if (!s.demo && e.id != "ROAD_AHEAD") carLink.onAlert(e, text)
        val d = AlertPolicy.decide(e, prefs.voice, text)
        if (d.banner && text != null) s.banner.offer(e.prio, text, e.id, e.rxMs)
        if (!d.sound || !s.debounce.allow(e.id, e.prio, e.rxMs)) return
        if (e.id == "REDLINE_BEEP") player.beep(d.chime ?: "redline_beep")
        else player.play(e.prio, d.chime, d.speech, d.preempt)
    }

    private fun onTripFinished(s: Session, row: TripRow) {
        if (s.demo) {
            s.history = listOf(row) + s.history
            carLink.onTrip(row, demo = true)
        } else {
            val r = if (row.totalKm == null) row.copy(totalKm = lifetimeKm()) else row
            store.appendTrip(r)
            s.history = store.trips()
            carLink.onTrip(r, demo = false)
        }
    }

    // ---------------------------------------------------------------- GPS

    /** From the GPS thread. */
    fun onLocation(loc: Location) {
        val now = SystemClock.elapsedRealtime()
        h.post {
            val fixMs = loc.elapsedRealtimeNanos / 1_000_000L
            val espT = real.clock.toEsp(fixMs, now)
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
        val wall = System.currentTimeMillis()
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
            s.road.addHit(pos.lat, pos.lon, pos.bearing, x?.str("type") ?: "BUMP", x?.num("peak_g"),
                x?.num("spd"), x?.bool("scrape") ?: false, now, System.currentTimeMillis())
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
            persist(force = false)
            if (now - lastRateAt >= 1_000) {
                rates = HashMap(kindCounts)
                kindCounts.clear()
                imuRate = imuCount.getAndSet(0)
                lastRateAt = now
                val last = real.state.lastLineMs()
                if (logger.fileOpen && (last == null || now - last > 30_000)) logger.close()
                doctor.tick(now, linkOpen && demo == null, last, junkLines.get(), jsonLines.get(),
                    real.state.telemetry(now)?.bt == true, espObdProblemAt, linkOpen && demo == null && !player.ready)
                saveConsole(force = false)
            }
            h.postDelayed(this, 200)
        }
    }

    private fun tickSession(s: Session, now: Long) {
        val t = s.state.telemetry(now)
        if (t == null && !s.teleLost) {
            s.book.onDataLost()
            s.teleLost = true
        }
        if (s.roadWarn != null && now > s.roadWarnUntil) clearRoadWarn(s)
        resolveHits(s, now)
        val ect = s.state.obd(Obd.ECT, now)
        val rpm = s.state.obd(Obd.RPM, now)
        val mode = s.focus.update(now, ect, t?.grade, t?.brakeIdx, t?.spd, rpm, prefs.alwaysEfficiency)
        val wall = System.currentTimeMillis()
        val price = s.state.price()
        val loc = s.gps
        s.side = AppSide(
            demo = s.demo,
            focus = mode,
            roadAhead = s.roadWarn?.let { p -> RoadAhead(s.roadWarnDist ?: 0.0, p.type, p.scrape) },
            steepestClimb = s.focus.steepestClimb,
            trip = s.book.view(now, day.key(wall), price),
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
            calGear = calGear && !s.demo
        )
        s.lastNearest = s.nearest
    }

    private fun heartbeat(now: Long) {
        val l = link ?: return
        if (!linkOpen || demo != null || !player.ready) return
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
        store.writeAtomic(consoleFile, console.save())
    }

    private fun persist(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (real.book.dirty && (force || now - real.lastPersist >= 30_000)) {
            real.lastPersist = now
            store.writeAtomic(store.tripBookFile, real.book.toJson())
        }
        if (force) saveConsole(force = true)
        if (real.road.dirty && (force || now - real.lastRoadPersist >= 60_000)) {
            real.lastRoadPersist = now
            store.writeAtomic(store.roadFile, real.road.toCsv())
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
            ttsReady = player.ttsReady
        )
        return s.state.snapshot(now, side)
    }

    /** The real car's snapshot, even while the demo plays (Car Link status). */
    fun realSnapshot(): Snapshot = real.state.snapshot(SystemClock.elapsedRealtime(), real.side)

    /** The ESP32's lifetime km counter, if it has sent one. */
    private fun lifetimeKm(): Double? = real.state.lifetimeJson()?.num("total_km")

    /** Car Link to the Ubiverse phone app (CARLINK.md). */
    val carLink: com.copilot.amaze.carlink.CarLinkHost by lazy { com.copilot.amaze.carlink.CarLinkHost(app, this) }

    val isDemo: Boolean get() = demo != null
    val isLinkOpen: Boolean get() = linkOpen

    fun send(cmd: String): Send {
        if (demo != null) return Send.DEMO
        val l = link
        if (l == null || !linkOpen) return Send.NOT_CONNECTED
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

    // ---------------------------------------------------------------- console

    /** The console as plain text (Copy, Share, Send to phone), oldest first. */
    fun consoleReport(entries: List<ConsoleEntry> = console.entries()): String {
        val s = realSnapshot()
        val b = s.boot
        val wall = System.currentTimeMillis()
        val header = listOf(
            "Amaze Co-Pilot console · " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US).format(java.util.Date(wall)),
            "Head unit app ${com.copilot.amaze.BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
            if (b != null) "ESP32 firmware ${b.fw ?: "?"} · boot ${b.boots ?: "?"} · last reset ${b.rstName ?: "?"}" else "ESP32: no BOOT line since the app started",
            "Now: USB ${linkState.name.lowercase()} (${linkText}) · ESP32 ${real.state.lastLineMs()?.let { "last line ${(SystemClock.elapsedRealtime() - it) / 1000} s ago" } ?: "no line yet"} · OBD ${s.elm ?: if (s.obdConnected) "connected" else "no data"}"
        )
        return Console.report(entries.sortedWith(compareBy({ it.wallMs }, { it.seq })), header)
    }

    /** Asks the ESP32 to replay its kept LOG entries (firmware 1.1+). */
    fun requestEspLogs(): Send = send(Commands.LOGS)

    fun clearConsole() = h.post {
        console.clear()
        doctor.log("app_start", "console cleared")
        saveConsole(force = true)
    }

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
            persist(force = true)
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
        val wall = System.currentTimeMillis()
        val o = JSONObject()
        synchronized(service) {
            service[key] = wall to totalKm
            for ((k, v) in service) o.put(k, JSONObject().put("wall", v.first).put("km", v.second ?: JSONObject.NULL))
        }
        store.writeAtomic(store.serviceFile, o.toString())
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
        demoPlayer?.stop()
        demoPlayer = null
        demo = null
    }

    // ---------------------------------------------------------------- start

    private val day = DayKey()

    init {
        h.post {
            loadConsole()
            store.read(store.tripBookFile)?.let { real.book.load(it) }
            store.read(store.roadFile)?.let { real.road.loadCsv(it) }
            real.history = store.trips()
        }
        h.post(tick)
        player.start(prefs.alertChannel, prefs.boost)
    }

    companion object {
        /** Written by [com.copilot.amaze.App]'s crash handler, read at the next start. */
        const val CRASH_FILE = "console_crash.txt"
    }

    /** Local date key (yyyyMMdd), recomputed only when the day changes. */
    private class DayKey {
        private var from = Long.MAX_VALUE
        private var until = Long.MIN_VALUE
        private var cached = ""

        fun key(wall: Long): String {
            if (wall in from until until) return cached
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
