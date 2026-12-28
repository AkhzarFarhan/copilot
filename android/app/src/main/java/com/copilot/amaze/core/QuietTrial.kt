package com.copilot.amaze.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * A new alert first runs silently for 20 drives and notes when it would have spoken; then the owner
 * switches it on or off (claude_plan.md, idea 4). Until then it makes no banner and no sound, and
 * the phone isn't told.
 *
 * [alerts] are the alerts that need a trial, ID to name. One thread only.
 */
class QuietTrial(private val alerts: Map<String, String> = NEW) {
    enum class Choice { QUIET, ON, OFF }

    /** When it would have spoken, and what. */
    data class Moment(val wall: Long, val text: String)

    data class View(val id: String, val name: String, val choice: Choice, val drives: Int, val times: Int, val last: List<Moment>) {
        val done: Boolean get() = drives >= DRIVES
    }

    private class State(var choice: Choice = Choice.QUIET, var drives: Int = 0, var times: Int = 0, val last: ArrayDeque<Moment> = ArrayDeque())

    private val states = LinkedHashMap<String, State>().apply { alerts.keys.forEach { put(it, State()) } }
    var dirty = false
        private set

    /** True when [id] must stay silent; that moment is noted while the trial runs. */
    fun holds(id: String, text: String?, wall: Long): Boolean {
        val s = states[id] ?: return false
        if (s.choice == Choice.ON) return false
        if (s.choice == Choice.QUIET) {
            s.times++
            s.last.addFirst(Moment(wall, text ?: id))
            while (s.last.size > KEEP) s.last.removeLast()
            dirty = true
        }
        return true
    }

    /** A drive ended. */
    fun onDrive() {
        for (s in states.values) if (s.choice == Choice.QUIET && s.drives < DRIVES) { s.drives++; dirty = true }
    }

    /** The owner decides; possible at any time, not only after the 20 drives. */
    fun choose(id: String, c: Choice) {
        val s = states[id] ?: return
        s.choice = c
        dirty = true
    }

    fun views(): List<View> = states.map { (id, s) -> View(id, alerts.getValue(id), s.choice, s.drives, s.times, s.last.toList()) }

    fun toJson(): String {
        dirty = false
        val o = JSONObject()
        for ((id, s) in states) o.put(id, JSONObject().put("c", s.choice.name).put("d", s.drives).put("n", s.times)
            .put("l", JSONArray().apply { s.last.forEach { put(JSONObject().put("w", it.wall).put("t", it.text)) } }))
        return o.toString()
    }

    fun load(text: String?) {
        val o = try { JSONObject(text ?: return) } catch (_: Exception) { return }
        for ((id, s) in states) {
            val x = o.optJSONObject(id) ?: continue
            s.choice = Choice.values().firstOrNull { it.name == x.optString("c") } ?: Choice.QUIET
            s.drives = x.optInt("d")
            s.times = x.optInt("n")
            s.last.clear()
            val l = x.optJSONArray("l") ?: continue
            for (i in 0 until minOf(l.length(), KEEP)) l.optJSONObject(i)?.let { s.last.addLast(Moment(it.optLong("w"), it.optString("t"))) }
        }
        dirty = false
    }

    companion object {
        const val DRIVES = 20
        private const val KEEP = 20

        /** Alerts still on trial. The next ones (clutch riding first) go here. */
        val NEW: Map<String, String> = emptyMap()
    }
}
