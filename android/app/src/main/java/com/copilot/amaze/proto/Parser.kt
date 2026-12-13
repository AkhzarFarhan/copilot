package com.copilot.amaze.proto

import com.copilot.amaze.state.AlertSnapshot
import com.copilot.amaze.state.CarState
import com.copilot.amaze.state.ProbeSnapshot
import org.json.JSONArray
import org.json.JSONObject

class Parser(
    private val state: CarState,
    private val onEvent: (AlertSnapshot) -> Unit = {},
    private val onBoot: (Boolean) -> Unit = {}
) {
    var parseErrors: Long = 0
        private set
    var linesByKind: MutableMap<String, Long> = mutableMapOf()
        private set

    /** Parses and applies one JSON line; returns the parsed object (or null) so callers don't parse twice. */
    fun handle(line: String, nowMs: Long): JSONObject? {
        state.noteAnyLine(nowMs)
        val obj = try {
            JSONObject(line)
        } catch (_: Exception) {
            parseErrors++
            return null
        }
        val kind = obj.optString("k")
        linesByKind[kind] = (linesByKind[kind] ?: 0L) + 1L
        try {
            when (kind) {
                Proto.KIND_OBD -> applyObd(obj, nowMs)
                Proto.KIND_TELEMETRY -> applyTelemetry(obj, nowMs)
                Proto.KIND_EVENT -> applyEvent(obj, nowMs)
                Proto.KIND_DIAGNOSTIC -> applyDiagnostic(obj)
                Proto.KIND_SUMMARY -> state.applySummary(obj.optString("type"), obj)
                Proto.KIND_CAN -> obj.optJSONArray("ids")?.let { state.applyCan(it) }
                else -> Unit
            }
        } catch (_: Exception) {
            parseErrors++
        }
        return obj
    }

    fun countLines() = linesByKind.toMap()

    private fun applyObd(obj: JSONObject, nowMs: Long) {
        val fields = mutableMapOf<String, Double>()
        for (name in listOf("rpm", "spd", "thr", "lod", "ect", "iat", "map", "maf", "stft", "ltft", "baro", "fsys", "v")) {
            if (obj.has(name) && !obj.isNull(name)) {
                val v = obj.optDouble(name, Double.NaN)
                if (!v.isNaN()) fields[name] = v
            }
        }
        state.applyObd(fields, nowMs)
    }

    private fun applyTelemetry(obj: JSONObject, nowMs: Long) {
        val doubles = mutableMapOf<String, Double>()
        val ints = mutableMapOf<String, Int>()
        val strings = mutableMapOf<String, String>()
        val booleans = mutableMapOf<String, Boolean>()
        for (name in listOf("spd", "grade", "fx", "vdot", "lph", "kml", "brake_idx", "trip_km", "trip_l", "trip_rs", "cut_km", "idle_s", "clutch_kj", "vent_c", "amb_c", "cabin_c", "vbat", "obd_hz")) {
            if (obj.has(name) && !obj.isNull(name)) {
                val v = obj.optDouble(name, Double.NaN)
                if (!v.isNaN()) doubles[name] = v
            }
        }
        for (name in listOf("gear", "rec_gear")) if (obj.has(name)) ints[name] = obj.optInt(name)
        if (obj.has("shift")) strings["shift"] = obj.optString("shift")
        for (name in listOf("cut", "bt", "hb", "hb_fault")) if (obj.has(name)) booleans[name] = obj.optBoolean(name, false)
        if (booleans["bt"] == false) state.clearObd()
        state.applyTelemetry(doubles, ints, strings, booleans, nowMs)
    }

    private fun applyEvent(obj: JSONObject, nowMs: Long) {
        val extras = JSONObject()
        val known = setOf("k", "t", "event", "prio", "msg", "chime", "audio")
        for (key in obj.keys()) if (key !in known) extras.put(key, obj.get(key))
        val alert = AlertSnapshot(
            id = obj.optString("event"),
            priority = obj.optInt("prio", 3),
            message = obj.optString("msg"),
            chime = obj.optString("chime").takeIf { it.isNotBlank() },
            audio = if (obj.has("audio")) obj.optBoolean("audio", true) else true,
            receivedElapsedMs = nowMs,
            extras = if (extras.length() > 0) extras else null
        )
        state.addAlert(alert)
        onEvent(alert)
    }

    private fun applyDiagnostic(obj: JSONObject) {
        val again = obj.optBoolean("again", false)
        when (obj.optString("type")) {
            "BOOT" -> { state.applyBoot(obj, again); if (!again) onBoot(true) }
            "CONFIG" -> state.applyConfig(obj)
            "LIFETIME" -> state.applyLifetime(obj)
            "DISCOVERY" -> state.applyDiscovery(obj)
            "DIAG" -> state.applyDiag(obj, obj)
            "OVERSIZE" -> state.noteOversize()
            "DS18B20" -> applyProbes(obj)
            "" -> {
                when (obj.optString("elm")) {
                    "lost" -> state.clearObd()
                    else -> Unit
                }
            }
            else -> Unit
        }
    }

    private fun applyProbes(obj: JSONObject) {
        val arr: JSONArray = obj.optJSONArray("probes") ?: return
        val list = ArrayList<ProbeSnapshot>(arr.length())
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            list += ProbeSnapshot(
                idx = p.optInt("idx", i),
                rom = p.optString("rom"),
                celsius = if (p.has("c")) p.optDouble("c", Double.NaN).takeIf { !it.isNaN() } else null,
                role = p.optString("role").takeIf { it.isNotBlank() }
            )
        }
        state.applyProbes(list)
    }
}
