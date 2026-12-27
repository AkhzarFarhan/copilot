package com.copilot.amaze.carlink

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.SystemClock
import com.copilot.amaze.BuildConfig
import com.copilot.amaze.core.AlertEvent
import com.copilot.amaze.core.SafeFile
import com.copilot.amaze.core.TripRow
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.engine.Store
import java.io.File
import java.util.concurrent.Executors

/**
 * Car Link on the head unit (CARLINK.md): owns the journal, the paired phones,
 * the pairing gate and the TLS server, and advertises it with NSD. The server runs
 * only while [CopilotService][com.copilot.amaze.service.CopilotService] runs and a
 * phone is paired (or pairing is open).
 */
class CarLinkHost(private val app: Context, private val engine: Engine) : CarLinkBackend {
    private val dir = File(engine.store.dir, "carlink")
    val journal = SyncJournal(dir)
    val phones = PhoneRegistry(dir)
    val gate = PairingGate({ SystemClock.elapsedRealtime() })
    private val dtc = DtcTracker(dir) { engine.dtc.phrase(it) }
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "carlink-io").apply { isDaemon = true } }

    @Volatile private var server: CarLinkServer? = null
    @Volatile private var starting = false
    @Volatile var fingerprint: String? = null; private set
    @Volatile private var nsdListener: NsdManager.RegistrationListener? = null

    override val huId: String = engine.prefs.getString("carlink_hu_id") ?: PhoneRegistry.randomToken().take(16).also {
        engine.prefs.putString("carlink_hu_id", it)
    }
    override val huName = "Amaze Co-Pilot"
    override val version: String = BuildConfig.VERSION_NAME

    override fun wall(): Long = engine.clock.now()

    override fun onPhoneTime(wall: Long, zone: String?) = engine.onPhoneTime(wall, zone)

    override fun status() = CarLinkViews.status(engine.realSnapshot(), engine.serviceCopy(), wall(),
        engine.console.problems(wall() - 30 * 60_000L), engine.linkState.name.lowercase())

    // ---------------------------------------------------------------- console reports

    private val diagDir = File(dir, "diag")
    private val liveDiag = LinkedHashMap<String, String>()

    override fun diag(rid: String): Pair<String, String>? {
        if (rid == "live") {
            val r = "live:${wall()}"
            val text = engine.consoleReport()
            synchronized(liveDiag) {
                liveDiag[r] = text
                while (liveDiag.size > 3) liveDiag.remove(liveDiag.keys.first())
            }
            return r to text
        }
        if (rid.startsWith("live:")) return synchronized(liveDiag) { liveDiag[rid] }?.let { rid to it }
        val stamp = rid.removePrefix("diag:")
        if (!rid.startsWith("diag:") || stamp.isEmpty() || !stamp.all { it.isDigit() }) return null
        val f = File(diagDir, "$stamp.txt")
        return try { if (f.exists()) rid to f.readText() else null } catch (_: Exception) { null }
    }

    /**
     * "Send to phone": saves the console as a report and journals a small `diag` record;
     * the phone fetches the text at its next sync. False when no phone is paired.
     */
    fun sendDiag(): Boolean {
        if (phones.isEmpty()) return false
        val entries = engine.console.entries()
        val text = engine.consoleReport(entries)
        val w = wall()
        io.execute {
            diagDir.mkdirs()
            SafeFile.writeText(File(diagDir, "$w.txt"), text)
            diagDir.listFiles()?.sortedByDescending { it.name }?.drop(CarLink.DIAG_KEEP)?.forEach { it.delete() }
        }
        val errors = entries.count { it.lvl == 'E' }
        val warnings = entries.count { it.lvl == 'W' }
        record(CarLink.diag(w, "Head-unit report", entries.size, errors, warnings, text.length))
        com.copilot.amaze.core.Trace.log("CARLINK", "report diag:$w queued for the phone (${text.length} chars)")
        return true
    }

    override fun live(): org.json.JSONObject {
        val snap = engine.snapshot()
        return CarLinkViews.live(snap, seqHead = journal.head(), tripStartWall = snap.app.currentTrip?.startWallMs)
    }

    override fun confirmPairing(phoneName: String): Boolean = gate.await(phoneName)

    override fun onPaired(phone: PhoneRegistry.Phone) {
        val now = wall()
        val st = engine.store
        val entries = CarLink.backfill(st.trips(Int.MAX_VALUE), st.fills(), engine.serviceCopy()) +
            dtc.current(now) + listOfNotNull(engine.realSnapshot().lifetime?.let { CarLink.lifetime(Store.dayKey(now), now, it) })
        journal.putMissing(entries)
    }

    @Volatile private var tripsChecked = false

    /**
     * After an update that adds trip fields, journals the saved trips once more: the phone already
     * acked the short version and upserts by `rid`. Trips still waiting are left alone.
     */
    private fun resendTripsOnce() {
        if (tripsChecked) return
        tripsChecked = true
        if ((engine.prefs.getLong("carlink_trip_fields") ?: 0L) >= CarLink.TRIP_FIELDS) return
        io.execute {
            try {
                // No phone yet: pairing backfills every trip with all its fields anyway.
                if (!phones.isEmpty()) {
                    val st = engine.store
                    val n = journal.putMissing(CarLink.backfill(st.trips(Int.MAX_VALUE), emptyList(), emptyMap()))
                    com.copilot.amaze.core.Trace.log("CARLINK", "$n saved trip(s) journaled again with the full summary")
                }
                engine.prefs.putLong("carlink_trip_fields", CarLink.TRIP_FIELDS)
            } catch (e: Exception) {
                com.copilot.amaze.core.Trace.log("CARLINK", "resending trips failed: ${e.javaClass.simpleName}: ${e.message?.take(160)}")
            }
        }
    }

    // ---------------------------------------------------------------- records

    /** Journals a record, off the caller's thread; nothing is kept while no phone is paired (backfill covers the files). */
    fun record(e: CarLink.Entry) = io.execute { if (!phones.isEmpty()) journal.put(e) }

    fun onTrip(row: TripRow, demo: Boolean) {
        if (demo && !(BuildConfig.DEBUG && engine.prefs.getLong("carlink_demo") == 1L)) return
        record(CarLink.trip(row, demo))
    }

    private val lastAlert = HashMap<String, Long>()

    /** Priority 1–2 alerts from the real car, at most one per id every 10 minutes. */
    fun onAlert(e: AlertEvent, text: String?) {
        if (e.prio > 2) return
        synchronized(lastAlert) {
            val prev = lastAlert[e.id]
            if (prev != null && e.wallMs - prev < 600_000) return
            lastAlert[e.id] = e.wallMs
        }
        record(CarLink.alert(e.wallMs, e.id, e.prio, text ?: e.msg))
    }

    private var dtcRx = 0L
    private var lifeAt = 0L
    private var lifeText: String? = null

    /** Every few seconds from the service: fault codes and lifetime counters. Main thread. */
    private fun watch() {
        val s = engine.realSnapshot()
        val d = s.dtc
        if (d != null && d.ok && d.rxMs != dtcRx) {
            dtcRx = d.rxMs
            dtc.update(d.stored, d.pending, wall()).forEach { record(it) }
        }
        val now = SystemClock.elapsedRealtime()
        val l = s.lifetime
        // Filed by date, so it waits until the date is known.
        if (l != null && now - lifeAt > 300_000 && engine.clock.read().known) {
            val text = l.toString()
            if (text != lifeText) {
                lifeAt = now
                lifeText = text
                val w = wall()
                record(CarLink.lifetime(Store.dayKey(w), w, l))
            }
        }
    }

    // ---------------------------------------------------------------- pairing

    fun openPairing(): String {
        val c = gate.open()
        update()
        return c
    }

    fun forget(id: String) {
        phones.forget(id)
        if (phones.isEmpty()) journal.clear() else phones.minAck()?.let { journal.trimUpTo(it) }
        update()
    }

    // ---------------------------------------------------------------- lifecycle

    val running: Boolean get() = server?.running == true
    val port: Int get() = server?.port ?: 0
    val pairedCount: Int get() = phones.all().size
    val connectedCount: Int get() = server?.authedConnections ?: 0
    val liveCount: Int get() = server?.liveConnections ?: 0

    /** One line for the report's System section. */
    fun describe(): String {
        val srv = server
        val ips = try {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }
                .flatMap { ni -> ni.inetAddresses.toList().filterIsInstance<java.net.Inet4Address>().map { "${ni.name} ${it.hostAddress}" } }
        } catch (_: Exception) { emptyList() }
        return "${phones.all().size} phone(s) paired, server ${if (srv?.running == true) "on port ${srv.port}, ${srv.connections} connection(s)" else "off"}" +
            ", pairing ${if (gate.isOpen) "open" else "closed"}, journal ${journal.size()} waiting, IPv4 ${ips.joinToString().ifEmpty { "none" }}"
    }

    /** From the service every 2 s: keeps the server listening so phones discover and sync anytime. Main thread. */
    fun update() {
        watch()
        resendTripsOnce()
        val want = true
        if (want && server == null && !starting) {
            starting = true
            io.execute {
                try {
                    val id = TlsIdentity.loadOrCreate(dir, huName)
                    fingerprint = id.sha256
                    val srv = CarLinkServer(id.sslContext(), { send -> CarLinkSession(this, journal, phones, gate, send) })
                    if (srv.start() > 0) {
                        server = srv
                        advertise(srv.port, id.sha256)
                    }
                } catch (e: Exception) {
                    com.copilot.amaze.core.Trace.log("CARLINK", "server start failed: ${e.javaClass.simpleName}: ${e.message?.take(160)}")
                } finally {
                    starting = false
                }
            }
        } else if (!want && server != null) {
            stop()
        }
    }

    fun stop() {
        val srv = server ?: return
        com.copilot.amaze.core.Trace.log("CARLINK", "stopping the server (no paired phone and pairing closed)")
        server = null
        unadvertise()
        io.execute { srv.stop() }
    }

    private fun advertise(port: Int, sha: String) {
        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = huName
            serviceType = CarLink.SERVICE_TYPE
            setPort(port)
            setAttribute("v", CarLink.VERSION.toString())
            setAttribute("hu", huId)
            setAttribute("fp", sha.take(16))
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { com.copilot.amaze.core.Trace.log("CARLINK", "advertised as ${i.serviceName} (NSD)") }
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) { com.copilot.amaze.core.Trace.log("CARLINK", "NSD advertising failed, code $code") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            nsdListener = l
        } catch (_: Exception) {
        }
    }

    private fun unadvertise() {
        val l = nsdListener ?: return
        nsdListener = null
        try { (app.getSystemService(Context.NSD_SERVICE) as? NsdManager)?.unregisterService(l) } catch (_: Exception) { }
    }
}
