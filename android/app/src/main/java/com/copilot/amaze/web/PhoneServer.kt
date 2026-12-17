package com.copilot.amaze.web

import android.os.SystemClock
import com.copilot.amaze.BuildConfig
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.num
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.ui.screens.Report
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * A tiny web server for the phone on the head unit's hotspot (no libraries).
 *
 * Open http://<head unit address>:8080 in the phone's browser, enter the PIN
 * shown in Settings → Phone access, and see live data, trips, fill-ups,
 * health and alerts, and download the report, CSVs and drive logs.
 *
 * Read-only: nothing on this page can change settings or send commands.
 * Every request needs the PIN (cookie); 5 wrong PINs lock it for a minute.
 */
class PhoneServer(private val engine: Engine) {
    private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(3)
    private var fails = 0
    private var lockedUntil = 0L

    val running: Boolean get() = server?.isClosed == false

    @Synchronized fun start() {
        if (running) return
        val ss = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(PORT), 8)
            }
        } catch (_: Exception) {
            return
        }
        server = ss
        Thread({
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (_: Exception) { break }
                try { pool.execute { serve(s) } } catch (_: Exception) { s.close() }
            }
        }, "phone-web").apply { isDaemon = true; start() }
    }

    @Synchronized fun stop() {
        try { server?.close() } catch (_: Exception) { }
        server = null
    }

    // ---------------------------------------------------------------- HTTP

    private class Req(val method: String, val path: String, val query: Map<String, String>, val cookies: Map<String, String>, val body: String)

    private fun serve(s: Socket) {
        s.use { sock ->
            try {
                sock.soTimeout = 5_000
                val req = read(BufferedInputStream(sock.getInputStream())) ?: return
                route(req, sock.getOutputStream())
            } catch (_: Exception) {
            }
        }
    }

    private fun read(input: BufferedInputStream): Req? {
        fun line(): String? {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) return if (sb.isEmpty()) null else sb.toString()
                if (c == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(c.toChar())
                if (sb.length > 4096) return null
            }
        }
        val first = line() ?: return null
        val parts = first.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        var count = 0
        while (true) {
            val h = line() ?: break
            if (h.isEmpty() || ++count > 50) break
            val i = h.indexOf(':')
            if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 1024) ?: 0
        val body = ByteArray(len)
        var got = 0
        while (got < len) {
            val n = input.read(body, got, len - got)
            if (n < 0) break
            got += n
        }
        val target = parts[1]
        val q = target.substringAfter('?', "")
        val cookies = headers["cookie"]?.split(';')?.mapNotNull {
            val kv = it.trim().split('=', limit = 2)
            if (kv.size == 2) kv[0] to kv[1] else null
        }?.toMap() ?: emptyMap()
        return Req(parts[0], target.substringBefore('?'), form(q), cookies, String(body, 0, got, Charsets.UTF_8))
    }

    private fun form(s: String): Map<String, String> = s.split('&').mapNotNull {
        val kv = it.split('=', limit = 2)
        if (kv.size == 2) URLDecoder.decode(kv[0], "UTF-8") to URLDecoder.decode(kv[1], "UTF-8") else null
    }.toMap()

    private fun route(r: Req, out: OutputStream) {
        val pin = pin(engine)
        if (r.method == "POST" && r.path == "/login") {
            val now = SystemClock.elapsedRealtime()
            val tried = form(r.body)["pin"]?.trim()
            synchronized(this) {
                if (now < lockedUntil) return send(out, 429, "text/html", WebPage.login("Too many tries. Wait a minute."))
                if (tried != pin) {
                    if (++fails >= 5) { fails = 0; lockedUntil = now + 60_000 }
                    return send(out, 200, "text/html", WebPage.login("Wrong PIN"))
                }
                fails = 0
            }
            return send(out, 303, "text/plain", "", mapOf("Location" to "/", "Set-Cookie" to "cp_pin=$pin; Path=/; Max-Age=31536000; SameSite=Strict"))
        }
        if (r.cookies["cp_pin"] != pin) {
            return if (r.path.startsWith("/api/")) send(out, 401, "application/json", "{\"error\":\"pin\"}")
            else send(out, 200, "text/html", WebPage.login(null))
        }
        when {
            r.path == "/" -> send(out, 200, "text/html", WebPage.MAIN)
            r.path == "/api/all" -> send(out, 200, "application/json", all().toString())
            r.path == "/report.txt" -> send(out, 200, "text/plain", Report.build(engine.snapshot(), engine),
                mapOf("Content-Disposition" to "attachment; filename=\"amaze_report.txt\""))
            r.path == "/trips.csv" -> sendFile(out, engine.store.tripsFile, "text/csv", "amaze_trips.csv", TRIPS_HEADER)
            r.path == "/fills.csv" -> sendFile(out, engine.store.fillsFile, "text/csv", "amaze_fills.csv", FILLS_HEADER)
            r.path.startsWith("/logs/") -> {
                val name = r.path.removePrefix("/logs/")
                val f = engine.logger.files().firstOrNull { it.name == name }
                if (f == null || !NAME_RE.matches(name)) send(out, 404, "text/plain", "Not found")
                else sendFile(out, f, "application/x-ndjson", name, null)
            }
            else -> send(out, 404, "text/plain", "Not found")
        }
    }

    private fun send(out: OutputStream, code: Int, type: String, body: String, extra: Map<String, String> = emptyMap()) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        head(out, code, "$type; charset=utf-8", bytes.size.toLong(), extra)
        out.write(bytes)
        out.flush()
    }

    private fun sendFile(out: OutputStream, f: File, type: String, name: String, header: String?) {
        if (!f.exists() && header == null) return send(out, 404, "text/plain", "Not found")
        val pre = header?.toByteArray() ?: ByteArray(0)
        val len = pre.size + (if (f.exists()) f.length() else 0)
        head(out, 200, type, len, mapOf("Content-Disposition" to "attachment; filename=\"$name\""))
        out.write(pre)
        if (f.exists()) f.inputStream().use { it.copyTo(out, 64 * 1024) }
        out.flush()
    }

    private fun head(out: OutputStream, code: Int, type: String, len: Long, extra: Map<String, String>) {
        val reason = when (code) { 200 -> "OK"; 303 -> "See Other"; 401 -> "Unauthorized"; 404 -> "Not Found"; 429 -> "Too Many Requests"; else -> "OK" }
        val sb = StringBuilder("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: $len\r\nCache-Control: no-store\r\nConnection: close\r\n")
        for ((k, v) in extra) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    // ---------------------------------------------------------------- data

    private fun all(): JSONObject {
        val s = engine.snapshot()
        val o = JSONObject()
        o.put("app", BuildConfig.VERSION_NAME)
        o.put("wall", System.currentTimeMillis())
        o.put("esp", s.espConnected).put("obd", s.obdConnected).put("demo", s.demo).put("link", s.linkText)
        o.put("live", live(s))
        val t = s.t
        val tr = s.app.trip
        val last = s.app.lastDrive?.takeIf { t == null }
        if (last != null) o.put("trip", JSONObject()
            .put("ended", last.startWallMs + (last.durationS * 1000).toLong()).put("start", last.startWallMs)
            .put("km", last.km).put("l", last.litres).put("rs", last.rupees).put("cutPct", last.cutPct)
            .put("idleS", last.idleS).put("avg", last.kml).put("seconds", last.durationS)
            .put("lugging", last.lugging).put("harshAccel", last.harshAccel).put("harshBrake", last.harshBrake)
            .put("maxEct", last.maxCoolant).put("todayIdleS", tr.todayIdleSeconds).put("todayIdleRs", tr.todayIdleRupees)
            .put("fuelSinceFill", tr.fuelSinceFillL).put("kmSinceFill", tr.kmSinceFill))
        else o.put("trip", JSONObject()
            .put("km", t?.tripKm).put("l", t?.tripL).put("rs", t?.tripRs).put("cutKm", t?.cutKm)
            .put("idleS", t?.idleS).put("avg", s.tripAvgKml).put("seconds", tr.tripSeconds)
            .put("lugging", tr.lugging).put("harshAccel", tr.harshAccel).put("harshBrake", tr.harshBrake)
            .put("maxEct", tr.maxCoolant).put("todayIdleS", tr.todayIdleSeconds).put("todayIdleRs", tr.todayIdleRupees)
            .put("fuelSinceFill", tr.fuelSinceFillL).put("kmSinceFill", tr.kmSinceFill))
        val hist = JSONArray()
        for (r in engine.store.trips(100)) hist.put(JSONObject()
            .put("start", r.startWallMs).put("dur", r.durationS).put("km", r.km).put("l", r.litres).put("rs", r.rupees)
            .put("kml", r.kml).put("idleS", r.idleS).put("cutPct", r.cutPct).put("maxEct", r.maxCoolant)
            .put("p1", r.p1).put("p2", r.p2).put("p3", r.p3))
        o.put("history", hist)
        val fills = JSONArray()
        for (f in engine.store.fills().takeLast(50).reversed()) fills.put(JSONObject()
            .put("wall", f.wallMs).put("litres", f.litres).put("price", f.price).put("km", f.km).put("full", f.full)
            .put("realKml", f.realKml).put("newCal", f.newCal))
        o.put("fills", fills)
        val health = JSONObject()
        s.dtc?.let { d ->
            health.put("dtcRead", true)
            health.put("stored", JSONArray(d.stored.map { JSONObject().put("code", it).put("text", engine.dtc.phrase(it)) }))
            health.put("pending", JSONArray(d.pending.filter { it !in d.stored }.map { JSONObject().put("code", it).put("text", engine.dtc.phrase(it)) }))
        }
        s.lifetime?.let { l ->
            health.put("lifetime", JSONObject().put("engH", l.num("eng_h")).put("idleH", l.num("idle_h"))
                .put("totalKm", l.num("total_km")).put("coldStarts", l.num("cold_starts")).put("shortTrips", l.num("short_trips")))
        }
        health.put("battery", s.batteryV)
        health.put("crankMin", s.cranks.lastOrNull()?.vmin)
        health.put("misfire", JSONArray(s.misfire.map { JSONObject().put("n", it.n).put("cur", it.cur).put("avg", it.ewma) }))
        s.trims.lastOrNull()?.let { health.put("trimIdle", it.idle).put("trimCruise", it.cruise) }
        o.put("health", health)
        o.put("alerts", JSONArray(s.alerts.filter { it.audio }.takeLast(30).reversed().map {
            JSONObject().put("wall", it.wallMs).put("prio", it.prio).put("msg", it.msg ?: it.id)
        }))
        o.put("logs", JSONArray(engine.logger.files().take(30).map {
            JSONObject().put("name", it.name).put("size", it.length()).put("wall", it.lastModified())
        }))
        return o
    }

    private fun live(s: Snapshot): JSONObject {
        val t = s.t
        return JSONObject()
            .put("gear", t?.gear).put("spd", t?.spd).put("rpm", s.rpm).put("ect", s.ect).put("kml", t?.kml)
            .put("lph", t?.lph).put("grade", t?.grade).put("batt", s.batteryV).put("cut", t?.cut)
            .put("brake", t?.brakeIdx).put("focus", s.app.focus.label)
    }

    companion object {
        const val PORT = 8080
        private val NAME_RE = Regex("[0-9_]+\\.jsonl")
        private const val TRIPS_HEADER = "start_ms,duration_s,km,litres,rupees,idle_s,fuel_cut_pct,clutch_kj,max_coolant_c,p1,p2,p3,total_km\n"
        private const val FILLS_HEADER = "time_ms,litres,price_per_l,km_since_fill,full,real_kml,new_fuel_cal,total_km\n"

        /** The PIN, created on first use. */
        fun pin(engine: Engine): String {
            engine.prefs.getString("phone_pin")?.let { return it }
            return newPin(engine)
        }

        fun newPin(engine: Engine): String {
            val p = String.format(java.util.Locale.US, "%04d", SecureRandom().nextInt(10_000))
            engine.prefs.putString("phone_pin", p)
            return p
        }

        /** Addresses a phone could use (Wi-Fi / hotspot interfaces first). */
        fun addresses(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("ap") || it.name.startsWith("wlan") || it.name.startsWith("swlan")) 0 else 1 }
                .flatMap { ni -> ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { "http://${it.hostAddress}:$PORT" } }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
