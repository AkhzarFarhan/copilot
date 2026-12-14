package com.copilot.amaze.carlink

import org.json.JSONObject
import java.io.File

/**
 * Turns the ESP32's fault-code reports into journal records: one per code when it
 * first appears, again when it moves between pending and stored, and a `cleared`
 * one when it is gone. Remembers codes across restarts in `dtc.json`. Pure.
 */
class DtcTracker(dir: File, private val phrase: (String) -> String) {
    private data class Known(val firstSeen: Long, val state: String)

    private val file = File(dir.apply { mkdirs() }, "dtc.json")
    private val known = LinkedHashMap<String, Known>()

    init {
        try {
            if (file.exists()) {
                val o = JSONObject(file.readText())
                for (k in o.keys()) {
                    val v = o.optJSONObject(k) ?: continue
                    known[k] = Known(v.optLong("first"), v.optString("state", "stored"))
                }
            }
        } catch (_: Exception) {
        }
    }

    /** A fresh report (only call it when the ESP32 said the read worked). Returns the records to journal. */
    @Synchronized fun update(stored: List<String>, pending: List<String>, wall: Long): List<CarLink.Entry> {
        val now = LinkedHashMap<String, String>()
        pending.forEach { now[norm(it)] = "pending" }
        stored.forEach { now[norm(it)] = "stored" }       // stored wins over pending
        now.remove("")
        val out = ArrayList<CarLink.Entry>()
        for ((code, state) in now) {
            val k = known[code]
            if (k == null || k.state != state) {
                val first = k?.firstSeen ?: wall
                known[code] = Known(first, state)
                out += CarLink.dtc(code, phrase(code), state, first, wall)
            }
        }
        val gone = known.keys.filter { it !in now }
        for (code in gone) {
            val k = known.remove(code) ?: continue
            out += CarLink.dtc(code, phrase(code), "cleared", k.firstSeen, wall)
        }
        if (out.isNotEmpty()) save()
        return out
    }

    /** The codes present now, for a phone that just paired. */
    @Synchronized fun current(wall: Long): List<CarLink.Entry> =
        known.map { (code, k) -> CarLink.dtc(code, phrase(code), k.state, k.firstSeen, wall) }

    private fun save() {
        val o = JSONObject()
        for ((k, v) in known) o.put(k, JSONObject().put("first", v.firstSeen).put("state", v.state))
        SyncJournal.writeAtomic(file, o.toString())
    }

    private fun norm(c: String) = c.trim().uppercase()
}
