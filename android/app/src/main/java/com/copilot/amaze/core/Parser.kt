package com.copilot.amaze.core

import org.json.JSONObject

/** Receives what the parser found that the engine must act on. */
interface ParserSink {
    fun onEspTime(espT: Long) {}
    fun onTelemetry(t: Telemetry) {}
    fun onEvent(e: AlertEvent) {}
    /** A real boot (not an `again` replay). */
    fun onBoot(b: BootInfo) {}
    fun onBootInfo(b: BootInfo, again: Boolean) {}
    fun onConfig() {}
    /** A `D` `LOG` line (PROTOCOL 2.5.1); [again] for replays. */
    fun onEspLog(o: JSONObject, again: Boolean) {}
    /** An `S` line, after [CarState] has it. */
    fun onSummary(type: String, o: JSONObject) {}
    /** A firmware 1.2+ `TRC` line: one step the ESP32 took (Bluetooth, ELM, …). */
    fun onEspTrace(o: JSONObject, again: Boolean) {}
}

/**
 * Turns one JSON line (PROTOCOL section 2) into [CarState] updates and sink calls.
 * Never throws: malformed lines are counted in [errors]; unknown kinds,
 * types and fields are ignored.
 */
class Parser(private val state: CarState, private val sink: ParserSink) {
    var errors = 0L
        private set

    /** Returns the line's `k`, or null when it could not be parsed. */
    fun handle(line: String, now: Long, wallMs: Long): String? {
        val o = try {
            JSONObject(line)
        } catch (_: Exception) {
            errors++
            return null
        }
        return try {
            state.noteLine(now)
            o.long("t")?.let { sink.onEspTime(it) }
            val k = o.optString("k")
            when (k) {
                "O" -> state.applyObd(o, now)
                "T" -> {
                    val t = Telemetry.from(o)
                    state.applyTelemetry(t, now)
                    sink.onTelemetry(t)
                }
                "E" -> event(o, now, wallMs)
                "D" -> diag(o, now, wallMs)
                "S" -> summary(o, now, wallMs)
                "C" -> o.optJSONArray("ids")?.let { state.setCan(it) }
            }
            k
        } catch (_: Exception) {
            errors++
            null
        }
    }

    private fun event(o: JSONObject, now: Long, wallMs: Long) {
        val id = o.str("event") ?: return
        val extras = JSONObject()
        val keys = o.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in COMMON_EVENT_KEYS) extras.put(key, o.get(key))
        }
        val e = AlertEvent(
            id = id,
            prio = (o.int("prio") ?: 3).coerceIn(1, 3),
            msg = o.str("msg"),
            chime = o.str("chime"),
            audio = o.bool("audio") ?: true,
            extras = if (extras.length() > 0) extras else null,
            espT = o.long("t"),
            rxMs = now,
            wallMs = wallMs
        )
        state.addAlert(e)
        if (id == "CRANK") state.addCrank(Crank(extras.num("vmin"), extras.long("ms"), wallMs))
        sink.onEvent(e)
    }

    private fun diag(o: JSONObject, now: Long, wallMs: Long) {
        val again = o.bool("again") ?: false
        val type = o.str("type")
        if (type == null) {
            o.str("elm")?.let { state.setElm(it) }
            return
        }
        when (type) {
            "BOOT" -> {
                val b = BootInfo(
                    fw = o.str("fw"), boots = o.long("boots"), rstName = o.str("rst_name"),
                    tripRestored = o.bool("trip_restored") ?: false, rxMs = now, build = o.str("build")
                )
                state.setBoot(b)
                sink.onBootInfo(b, again)
                if (!again) sink.onBoot(b)
            }
            "CONFIG" -> {
                state.setConfig(o, now)
                sink.onConfig()
            }
            "LIFETIME" -> state.setLifetime(o)
            "DISCOVERY" -> state.setDiscovery(o)
            "DIAG" -> state.setDiag(o, now)
            "LOG" -> sink.onEspLog(o, again)
            "TRC" -> sink.onEspTrace(o, again)
            "OVERSIZE" -> state.noteOversize(Oversize(o.str("what") ?: "?", o.int("len") ?: 0))
            "DS18B20" -> {
                val arr = o.optJSONArray("probes")
                val list = ArrayList<Probe>()
                if (arr != null) for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    list += Probe(p.int("idx") ?: i, p.str("rom") ?: "", p.num("c"), p.str("role"))
                }
                state.setProbes(list, now)
            }
        }
    }

    private fun summary(o: JSONObject, now: Long, wallMs: Long) {
        val type = o.str("type") ?: return
        when (type) {
            "DTC" -> state.setDtc(
                DtcReport(o.optJSONArray("stored").strings(), o.optJSONArray("pending").strings(), o.bool("ok") ?: true, now)
            )
            "FREEZE_FRAME" -> state.setFreeze(o)
            "MISFIRE" -> {
                val arr = o.optJSONArray("cyl")
                val list = ArrayList<MisfireCyl>()
                if (arr != null) for (i in 0 until arr.length()) {
                    val c = arr.optJSONObject(i) ?: continue
                    list += MisfireCyl(c.int("n") ?: (i + 1), c.num("ewma"), c.num("cur"))
                }
                state.setMisfire(list)
            }
            "TRIM" -> state.addTrim(TrimSample(o.num("idle"), o.num("cruise"), wallMs))
            "DYNO" -> state.setDyno(o)
        }
        sink.onSummary(type, o)
    }

    private companion object {
        val COMMON_EVENT_KEYS = setOf("k", "t", "event", "prio", "msg", "chime", "audio")
    }
}
