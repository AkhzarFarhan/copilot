package com.copilot.amaze.carlink

import org.json.JSONArray
import org.json.JSONObject

/** What a session needs from the head unit, so the protocol is testable without Android. */
interface CarLinkBackend {
    val huId: String
    val huName: String
    val version: String
    /** Wall clock (ms since 1970); `welcome.wall` lets the phone see clock skew. */
    fun wall(): Long
    /** A paired phone said what time it is and, maybe, its time zone. */
    fun onPhoneTime(wall: Long, zone: String?) {}
    /** The `status` reply body: lifetime counters, service due, fault codes, battery, links. */
    fun status(): JSONObject
    /** The `snap` body, or null when there is nothing live to show. */
    fun live(): JSONObject?
    /** Asks the driver to Allow or Deny [phoneName]; blocks until answered. */
    fun confirmPairing(phoneName: String): Boolean
    /** A phone just paired: put everything saved so far in the journal. */
    fun onPaired(phone: PhoneRegistry.Phone)
    /**
     * A console report as (rid, text): `live` makes a fresh one (with its own `live:<wall>`
     * rid, so its chunks stay consistent); `diag:<wall>` is one the driver sent. Null if unknown.
     */
    fun diag(rid: String): Pair<String, String>? = null
}

/**
 * One phone connection: reads request lines, answers them (CARLINK.md §3).
 * Every reply echoes the request's `id`; `snap` pushes have none.
 * [send] must be safe to call from the connection thread and the live ticker.
 */
class CarLinkSession(
    private val backend: CarLinkBackend,
    private val journal: SyncJournal,
    private val phones: PhoneRegistry,
    private val gate: PairingGate,
    private val send: (JSONObject) -> Unit
) {
    @Volatile var phone: PhoneRegistry.Phone? = null; private set
    @Volatile var closed = false; private set
    private var helloDone = false
    @Volatile private var liveHz = 0
    private var lastSnapAt = Long.MIN_VALUE / 4

    val isLive: Boolean get() = !closed && liveHz > 0 && phone != null

    /** Handles one line from the phone. */
    fun onLine(line: String) {
        if (closed) return
        val m = try { JSONObject(line) } catch (_: Exception) {
            com.copilot.amaze.core.Trace.log("CARLINK", "unreadable line from the phone (${line.length} chars)")
            return err(null, "bad")
        }
        val id = m.opt("id")?.takeIf { it != JSONObject.NULL }
        val t = m.optString("t")
        // Request types only: never tokens or pairing codes.
        if (t != "ping") com.copilot.amaze.core.Trace.log("CARLINK", "← $t" + when (t) {
            "hello" -> " v${m.optInt("v")} ${m.optString("app")} ${m.optString("ver")}, ${m.optString("phone")}, token ${if (m.has("token")) "given" else "none"}"
            "pull" -> " after ${m.optLong("after")} max ${m.optInt("max")}"
            "ack" -> " upTo ${m.optLong("upTo")}"
            "live" -> " on ${m.optBoolean("on")} hz ${m.optInt("hz")}"
            "diag" -> " ${m.optString("rid")} off ${m.optInt("off")}"
            else -> ""
        })
        when (t) {
            "hello" -> hello(id, m)
            "ping" -> reply("pong", id)
            "pair" -> pair(id, m)
            "pull" -> authed(id) { pull(id, m) }
            "ack" -> authed(id) { ack(id, it, m) }
            "status" -> authed(id) { reply("status", id, backend.status()) }
            "live" -> authed(id) { live(id, m) }
            "diag" -> authed(id) { diag(id, m) }
            "file", "cmd" -> authed(id) { err(id, "unsupported") }
            else -> err(id, "unknown")
        }
    }

    /** Called a few times a second; pushes `snap` while live is on. */
    fun tick(nowMs: Long) {
        val hz = liveHz
        if (closed || hz <= 0 || phone == null) return
        if (nowMs - lastSnapAt < 1000L / hz) return
        lastSnapAt = nowMs
        val s = backend.live() ?: return
        send(JSONObject().put("t", "snap").also { o -> s.keys().forEach { k -> o.put(k, s.get(k)) } })
    }

    fun close() {
        closed = true
        liveHz = 0
    }

    // ---------------------------------------------------------------- messages

    private fun hello(id: Any?, m: JSONObject) {
        val v = m.optInt("v", 0)
        if (v < 1) {
            err(id, "version", JSONObject().put("v", CarLink.VERSION))
            close()
            return
        }
        helloDone = true
        phone = phones.byToken(m.optString("token").takeIf { it.isNotEmpty() })
        if (phone != null) (m.opt("wall") as? Number)?.let { w ->
            backend.onPhoneTime(w.toLong(), (m.opt("tz") as? String)?.takeIf { it.length <= 64 })
        }
        reply("welcome", id, JSONObject()
            .put("v", CarLink.VERSION).put("hu", backend.huId).put("name", backend.huName)
            .put("ver", backend.version).put("wall", backend.wall()).put("seqHead", journal.head())
            .put("paired", phone != null).put("caps", JSONArray(CarLink.CAPS)))
    }

    private fun pair(id: Any?, m: JSONObject) {
        if (!helloDone) return err(id, "hello_first")
        when (gate.check(m.optString("code"))) {
            PairingGate.Check.CLOSED -> return err(id, "pairing_closed")
            PairingGate.Check.LOCKED -> return err(id, "locked", JSONObject().put("retryInS", gate.lockLeftS()))
            PairingGate.Check.WRONG -> return err(id, "bad_code")
            PairingGate.Check.OK -> Unit
        }
        val name = m.optString("phoneName").trim().ifEmpty { "Phone" }
        if (!backend.confirmPairing(name)) return err(id, "denied")
        val (p, token) = phones.add(name, backend.wall())
        phone = p
        backend.onPaired(p)
        reply("paired", id, JSONObject().put("token", token).put("phone", p.id).put("seqHead", journal.head()))
    }

    private fun pull(id: Any?, m: JSONObject) {
        val after = m.optLong("after", 0).coerceAtLeast(0)
        val max = m.optInt("max", CarLink.MAX_PULL).coerceIn(1, CarLink.MAX_PULL)
        val list = journal.after(after, max)
        val items = JSONArray()
        var last = journal.head()
        var bytes = 0
        for (i in list) {
            val o = i.toJson()
            bytes += o.toString().toByteArray(Charsets.UTF_8).size + 1
            // Always at least one, or the phone would never get past a big record.
            if (items.length() > 0 && bytes > CarLink.MAX_BATCH_BYTES) break
            items.put(o)
            last = i.seq
        }
        val more = list.isNotEmpty() && journal.after(last, 1).isNotEmpty()
        reply("batch", id, JSONObject().put("items", items).put("last", last).put("more", more))
    }

    private fun ack(id: Any?, p: PhoneRegistry.Phone, m: JSONObject) {
        val upTo = m.optLong("upTo", -1)
        if (upTo < 0 || upTo > journal.head()) return err(id, "bad_ack", JSONObject().put("seqHead", journal.head()))
        phones.noteSync(p.id, backend.wall(), upTo)
        phones.minAck()?.let { journal.trimUpTo(it) }
        reply("ok", id)
    }

    private fun live(id: Any?, m: JSONObject) {
        val on = m.optBoolean("on", false)
        liveHz = if (on) m.optInt("hz", 1).coerceIn(1, 5) else 0
        lastSnapAt = Long.MIN_VALUE / 4
        reply("ok", id)
    }

    /** One chunk of a console report; the phone asks again from `next` until it is null. */
    private fun diag(id: Any?, m: JSONObject) {
        val (rid, text) = backend.diag(m.optString("rid").ifEmpty { "live" }) ?: return err(id, "not_found")
        val off = m.optInt("off", 0).coerceIn(0, text.length)
        var end = minOf(text.length, off + CarLink.DIAG_CHUNK)
        if (end < text.length && end > off && text[end - 1].isHighSurrogate()) end--   // never split a surrogate pair
        reply("diag", id, JSONObject()
            .put("rid", rid).put("off", off).put("total", text.length).put("text", text.substring(off, end))
            .put("next", if (end < text.length) end else JSONObject.NULL))
    }

    // ---------------------------------------------------------------- helpers

    private inline fun authed(id: Any?, block: (PhoneRegistry.Phone) -> Unit) {
        if (!helloDone) return err(id, "hello_first")
        val p = phone ?: return err(id, "unauthorized")
        // A phone forgotten on the head unit loses access at its next request.
        if (phones.all().none { it.id == p.id }) {
            phone = null
            return err(id, "unauthorized")
        }
        block(p)
    }

    private fun reply(t: String, id: Any?, body: JSONObject? = null) {
        val o = JSONObject().put("t", t)
        if (id != null) o.put("id", id)
        body?.keys()?.forEach { k -> o.put(k, body.get(k)) }
        send(o)
    }

    private fun err(id: Any?, code: String, extra: JSONObject? = null) {
        com.copilot.amaze.core.Trace.log("CARLINK", "→ err $code")
        val o = JSONObject().put("code", code)
        extra?.keys()?.forEach { k -> o.put(k, extra.get(k)) }
        reply("err", id, o)
    }
}
