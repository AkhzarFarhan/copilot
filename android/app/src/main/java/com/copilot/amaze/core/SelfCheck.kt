package com.copilot.amaze.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * "What has never worked" (claude_plan.md, idea 2). An alert that can't fire looks just like one
 * with nothing to report. For each of them this notes whether the rule behind it ever gets data it
 * can work with, and when it last did something, so a blind one shows up by itself.
 *
 * It also measures what the throttle reads with the foot off the pedal, because several rules of
 * the ESP32 wait for a value near zero. The limits in [RULES] are those of `copilot/src/main.cpp`
 * (firmware 1.2): when they change there, change them here and raise [VERSION].
 *
 * Thread-safe: written by the engine worker, read by the screens.
 */
class SelfCheck {
    enum class State(val mark: Char) {
        /** Should have worked by now, and hasn't. */
        SILENT('✗'),
        /** Too early to say. */
        LEARNING('?'),
        /** Gets its data, had no reason to do anything yet. */
        READY('✓'),
        WORKED('✓'),
        /** Needs a part that this car doesn't have. */
        NOT_FITTED('–')
    }

    data class Item(val id: String, val label: String, val state: State, val note: String)

    /** The throttle at warm idle, in %: the middle reading, and the range of nearly all of them. */
    data class Rest(val typical: Double, val low: Double, val high: Double, val seconds: Int) {
        override fun toString() = "${percent(typical)} (${percent(low)} to ${percent(high)}, over ${minutes(seconds * 1000L)})"
    }

    data class Report(val items: List<Item>, val rest: Rest?, val km: Double, val since: String?, val firmware: String?) {
        val silent: List<Item> get() = items.filter { it.state == State.SILENT }

        /** For the Diagnostics screen and the report. */
        fun render(): String {
            val sb = StringBuilder("Counted over ${Fmt.int(km)} km")
            since?.let { sb.append(" since ").append(it) }
            firmware?.let { sb.append(", ESP32 firmware ").append(it) }
            sb.append(".\nThrottle with your foot off, engine warm: ")
            sb.append(rest ?: "not known yet, it takes a minute of warm idling").append(".\n\n")
            val w = items.maxOf { it.label.length }
            for (i in items) sb.append("  ").append(i.state.mark).append(' ').append(i.label.padEnd(w)).append("  ").append(i.note).append('\n')
            return sb.toString()
        }
    }

    // ---------------------------------------------------------------- the rules

    /** Everything known at one telemetry line. */
    private class Moment(val t: Telemetry, val gps: Boolean, val speech: Boolean?, obd: (Obd) -> Double?) {
        val rpm = obd(Obd.RPM) ?: 0.0
        val thr = obd(Obd.THR)
        val load = obd(Obd.LOD)
        val ect = obd(Obd.ECT)
        val volt = t.vbat ?: obd(Obd.VOLT)
        val trims = obd(Obd.STFT) != null && obd(Obd.LTFT) != null
        val motion = t.fx != null
        val running = rpm > 400
        val moving = running && t.spd != null && t.spd >= 10
        val standing = running && t.spd != null && t.spd <= 0.5
        val warmIdle = standing && rpm in 550.0..1100.0 && ect != null && ect >= 75

        fun closed(limit: Double) = thr != null && thr < limit
    }

    /** The moments that can tell whether a rule gets its data. */
    private enum class During(val words: String, val now: (Moment) -> Boolean) {
        DRIVING("of driving", { it.moving }),
        /** Above idle speed, where letting go of the pedal cuts the fuel. */
        CRUISING("of driving", { it.moving && it.rpm > 1200 }),
        STANDING("of standing still with the engine on", { it.standing }),
        IDLING("of warm idling", { it.warmIdle }),
        RUNNING("with the engine on", { it.running })
    }

    private class Rule(
        val id: String,
        val label: String,
        val during: During,
        /** After this long without data it can use, that is no coincidence... */
        val enoughMs: Long,
        /** ...and this is what it lacks. */
        val needs: String,
        /** Its alerts: any of them proves that it works. */
        val events: Set<String> = emptySet(),
        /** Waits for a throttle under this, in %. */
        val closed: Double? = null,
        /** With usable data for [expectMs] it should have done something; if not, [expected] says what. */
        val expectMs: Long = Long.MAX_VALUE,
        val expected: String = "",
        val ready: String = "Ready, not needed so far.",
        /** It worked before, but got no usable data for this long: it stopped. */
        val stoppedMs: Long = 3 * enoughMs,
        /** Needs a part the car may not have. */
        val optional: Boolean = false,
        /** What it measures is there right now. */
        val works: (Moment) -> Boolean = { false },
        /** Can it work with the data right now? */
        val input: (Moment) -> Boolean
    )

    private class Evidence {
        /** Time that could tell, time with usable data, and time that could tell since then. */
        var toldMs = 0L
        var usableMs = 0L
        var quietMs = 0L
        /** Wall time of the last usable data, and of the last time it did something. */
        var lastInput: Long? = null
        var times = 0L
        var lastWorked: Long? = null
    }

    private val evidence = HashMap<String, Evidence>()
    private var firmware: String? = null
    private var since: Long? = null
    private var km = 0.0
    /** Lowest throttle on the road that lasted, %. */
    private var lowest: Double? = null
    /** Warm idle: ms per half percent of throttle. */
    private val idle = LongArray(BINS)

    // Not saved
    private var lastMs: Long? = null
    private var idleMs = 0L
    private val recent = DoubleArray(4) { Double.MAX_VALUE }
    private var recentAt = 0
    private val working = HashSet<String>()

    @get:Synchronized
    var dirty = false
        private set

    // ---------------------------------------------------------------- input

    /** Each telemetry line. [gps]: there is a position now. [speech]: null while it starts. */
    @Synchronized
    fun onTelemetry(t: Telemetry, now: Long, time: TrustedClock.Reading, gps: Boolean, speech: Boolean?, obd: (Obd) -> Double?) {
        val dt = lastMs?.let { min(now - it, MAX_STEP_MS) } ?: 0L
        lastMs = now
        if (dt <= 0) return
        val m = Moment(t, gps, speech, obd)
        val wall = time.wall.takeIf { time.known }
        if (m.running) {
            if (since == null) since = wall
            km += (t.spd ?: 0.0) * dt / 3_600_000.0
            dirty = true
        }
        measureThrottle(m, dt)
        for (r in RULES) {
            val works = r.works(m)
            if (!works) working.remove(r.id)
            if (!works && !r.during.now(m)) continue
            val e = evidence.getOrPut(r.id) { Evidence() }
            e.toldMs += dt
            if (works || r.input(m)) {
                e.usableMs += dt
                e.quietMs = 0
                e.lastInput = wall ?: e.lastInput
            } else {
                e.quietMs += dt
            }
            if (works) {
                if (working.add(r.id)) e.times++         // one long fuel cut is one time, not one per line
                e.lastWorked = wall ?: e.lastWorked
            }
        }
    }

    private fun measureThrottle(m: Moment, dt: Long) {
        val thr = m.thr
        if (thr != null && During.CRUISING.now(m)) {
            recent[recentAt++ % recent.size] = thr
            val lasted = recent.max()
            if (lasted < (lowest ?: 1000.0)) lowest = lasted
        } else {
            recent.fill(Double.MAX_VALUE)
        }
        idleMs = if (thr != null && m.warmIdle) idleMs + dt else 0
        // In the first seconds the pedal and the revs are still coming down.
        if (thr != null && idleMs > SETTLE_MS) idle[(thr / BIN).toInt().coerceIn(0, BINS - 1)] += dt
    }

    /** An alert of the ESP32 or of the app, by its name. */
    @Synchronized
    fun onEvent(id: String, time: TrustedClock.Reading) {
        for (r in RULES) if (id in r.events) worked(r.id, time)
    }

    /** An `S` line. */
    @Synchronized
    fun onSummary(type: String, o: JSONObject, time: TrustedClock.Reading) {
        if (type == "TRIM" && o.num("idle") != null) worked("idle_trim", time)
        if (type == "DTC" && o.bool("ok") != false) worked("codes", time)
    }

    private fun worked(id: String, time: TrustedClock.Reading) {
        val e = evidence.getOrPut(id) { Evidence() }
        val wall = time.wall.takeIf { time.known }
        e.times++
        e.quietMs = 0
        e.lastInput = wall ?: e.lastInput
        e.lastWorked = wall ?: e.lastWorked
        dirty = true
    }

    /** Another firmware has other rules: what the old ones did says nothing about them. */
    @Synchronized
    fun onFirmware(fw: String?) {
        if (fw == null || fw == firmware) return
        if (firmware != null) clear()
        firmware = fw
        dirty = true
    }

    private fun clear() {
        evidence.clear()
        since = null
        km = 0.0
        lowest = null
        idle.fill(0)
    }

    // ---------------------------------------------------------------- answers

    /** What the throttle reads with the foot off the pedal, after a minute of warm idling. */
    @Synchronized
    fun rest(): Rest? {
        val total = idle.sum()
        if (total < REST_MIN_MS) return null
        fun at(share: Double): Double {
            var left = total * share
            for (i in idle.indices) {
                left -= idle[i]
                if (left <= 0) return i * BIN
            }
            return BINS * BIN
        }
        return Rest(at(0.5), at(0.05), at(0.95), (total / 1000).toInt())
    }

    /** All of it, what has never worked first. [date] formats a wall time. */
    @Synchronized
    fun report(date: (Long) -> String): Report {
        val rest = rest()
        val items = RULES.map { r ->
            val (state, note) = judge(r, evidence[r.id] ?: Evidence(), rest, date)
            Item(r.id, r.label, state, note)
        }
        return Report(items.sortedBy { it.state.ordinal }, rest, km, since?.let(date), firmware)
    }

    private fun judge(r: Rule, e: Evidence, rest: Rest?, date: (Long) -> String): Pair<State, String> {
        val had = e.times > 0 || e.usableMs >= USABLE_MS
        return when {
            had && e.quietMs >= r.stoppedMs ->
                State.SILENT to "Stopped working${(e.lastWorked ?: e.lastInput)?.let { ", last seen ${date(it)}" } ?: ""}. ${why(r, rest)}"
            e.times > 0 ->
                State.WORKED to (if (e.times == 1L) "Once" else "${Fmt.group(e.times)} times") + (e.lastWorked?.let { ", last ${date(it)}" } ?: "") + "."
            had && e.usableMs >= r.expectMs -> State.SILENT to r.expected
            had -> State.READY to r.ready
            r.optional && e.usableMs == 0L -> State.NOT_FITTED to r.needs
            r.enoughMs == NEVER_ENOUGH -> State.LEARNING to r.needs
            e.toldMs >= r.enoughMs -> State.SILENT to why(r, rest)
            else -> State.LEARNING to "Too early to say, it needs ${minutes(r.enoughMs - e.toldMs)} more ${r.during.words}."
        }
    }

    private fun why(r: Rule, rest: Rest?): String {
        val limit = r.closed ?: return r.needs
        val need = "It waits for a throttle under ${percent(limit)}"
        val low = lowest
        val onTheRoad = r.during == During.DRIVING || r.during == During.CRUISING
        return when {
            low == null && rest == null -> "The car gives no throttle reading."
            !onTheRoad && rest != null && rest.low >= limit -> "$need, but with your foot off it reads ${percent(rest.typical)}."
            onTheRoad && low != null && low >= limit -> "$need, but the lowest on the road was ${percent(low)}."
            else -> "$need. ${r.needs}"
        }
    }

    // ---------------------------------------------------------------- saving

    @Synchronized
    fun toJson(): String {
        dirty = false
        val o = JSONObject().put("v", VERSION).put("km", km)
        firmware?.let { o.put("fw", it) }
        since?.let { o.put("since", it) }
        lowest?.let { o.put("low", it) }
        val hist = JSONObject()
        idle.forEachIndexed { i, ms -> if (ms > 0) hist.put(i.toString(), ms) }
        o.put("idle", hist)
        val rules = JSONObject()
        for ((id, e) in evidence) {
            rules.put(id, JSONArray().put(e.toldMs).put(e.usableMs).put(e.quietMs).put(e.lastInput ?: 0L).put(e.times).put(e.lastWorked ?: 0L))
        }
        return o.put("rules", rules).toString()
    }

    @Synchronized
    fun load(text: String?) {
        val o = try { JSONObject(text ?: return) } catch (_: Exception) { return }
        if (o.int("v") != VERSION) return
        clear()
        firmware = o.str("fw")
        since = o.long("since")
        km = o.num("km") ?: 0.0
        lowest = o.num("low")
        o.optJSONObject("idle")?.let { h -> for (k in h.keys()) k.toIntOrNull()?.takeIf { it in 0 until BINS }?.let { idle[it] = h.optLong(k) } }
        o.optJSONObject("rules")?.let { all ->
            for (id in all.keys()) {
                val a = all.optJSONArray(id) ?: continue
                evidence[id] = Evidence().apply {
                    toldMs = a.optLong(0)
                    usableMs = a.optLong(1)
                    quietMs = a.optLong(2)
                    lastInput = a.optLong(3).takeIf { it > 0 }
                    times = a.optLong(4)
                    lastWorked = a.optLong(5).takeIf { it > 0 }
                }
            }
        }
        dirty = false
    }

    companion object {
        private const val VERSION = 1

        private const val MINUTE = 60_000L
        /** Telemetry comes 5 times a second; a longer pause counts as this much. */
        private const val MAX_STEP_MS = 1_000L
        /** Less usable data than this could be a stray reading. */
        private const val USABLE_MS = 5_000L
        private const val SETTLE_MS = 3_000L
        private const val REST_MIN_MS = MINUTE
        private const val BIN = 0.5
        private const val BINS = 200
        /** For what may simply never come up. */
        private const val NEVER_ENOUGH = Long.MAX_VALUE / 4

        private const val NO_MOTION = "The motion sensor gives no data."
        private const val NO_COOLANT = "The car gives no coolant temperature."

        /** The most important ones first. */
        private val RULES = listOf(
            Rule("brake_heat", "Brake heat", During.DRIVING, 10 * MINUTE, NO_MOTION, setOf("BRAKE_HOT_60", "BRAKE_HOT_80"), closed = 2.0,
                expectMs = 5 * MINUTE, expected = "It gets its data, but the heat stayed at zero.",
                works = { (it.t.brakeIdx ?: 0.0) >= 1 }) { it.closed(2.0) && it.motion },
            Rule("rollback", "Rolling back on a hill", During.STANDING, 3 * MINUTE, NO_MOTION, setOf("HILL_ROLLBACK"), closed = 5.0) {
                it.closed(5.0) && it.t.grade != null
            },
            Rule("overheat", "Engine too hot", During.RUNNING, 5 * MINUTE, NO_COOLANT,
                setOf("COOLANT_OVERHEAT", "FAN_NOT_RUNNING", "OVERHEAT_HIGHWAY")) { it.ect != null },
            Rule("lower_gear", "Lower gear on long descents", During.DRIVING, 10 * MINUTE, NO_MOTION, setOf("USE_LOWER_GEAR"), closed = 2.0) {
                it.closed(2.0) && it.t.grade != null
            },
            Rule("cut", "Fuel cut while coasting", During.CRUISING, 10 * MINUTE, "That hardly ever happens on this car.", closed = 1.0,
                expectMs = MINUTE, expected = "The throttle does close, but the engine computer never reports a fuel cut.",
                works = { it.t.cut == true }) { it.closed(1.0) },
            Rule("idle_trim", "Fuel trim at idle", During.IDLING, 3 * MINUTE, "The car gives no fuel trim.", closed = 3.0,
                expectMs = 60 * MINUTE, expected = "It gets its data, but no idle value ever came.") { it.closed(3.0) && it.trims },
            Rule("speech", "Spoken alerts", During.RUNNING, 5 * MINUTE, "No voice answers on this head unit, so alerts only beep.",
                ready = "A voice answers.") { it.speech == true },
            Rule("charging", "Battery charging", During.RUNNING, 5 * MINUTE, "No battery voltage arrives.",
                setOf("CHARGING_LOW", "CHARGING_HIGH")) { it.volt != null },
            Rule("codes", "Reading engine codes", During.RUNNING, 10 * MINUTE, "The engine computer's codes could not be read.",
                setOf("DTC_PENDING"), stoppedMs = 600 * MINUTE) { false },       // read once per connection
            Rule("road_ahead", "Speed breaker ahead", During.DRIVING, 10 * MINUTE, "There is no GPS position.", setOf("ROAD_AHEAD")) { it.gps },
            Rule("bumps", "Feeling bumps and potholes", During.DRIVING, 5 * MINUTE, NO_MOTION, setOf("ROAD"),
                expectMs = 180 * MINUTE, expected = "The motion sensor works, but no bump was ever felt.") { it.motion },
            Rule("clutch_heat", "Clutch heat", During.DRIVING, 5 * MINUTE, NO_MOTION, setOf("CLUTCH_SLIP"),
                expectMs = 60 * MINUTE, expected = "It gets its data, but no clutch use was ever measured.",
                works = { (it.t.clutchKj ?: 0.0) >= 1 && it.moving }) { it.motion },
            Rule("clutch_worn", "Worn clutch", During.DRIVING, NEVER_ENOUGH, "It needs full throttle in third gear or higher, not seen yet.",
                setOf("CLUTCH_WORN"), stoppedMs = NEVER_ENOUGH) { (it.t.gear ?: 0) >= 3 && (it.thr ?: 0.0) > 80 },
            Rule("lugging", "Downshift tip", During.DRIVING, 15 * MINUTE, "The gear is never known. Gear calibration in Tools may help.",
                setOf("LUG_DOWNSHIFT")) { (it.t.gear ?: 0) >= 3 && it.load != null },
            Rule("cold_rev", "Cold engine tip", During.RUNNING, 5 * MINUTE, NO_COOLANT, setOf("COLD_ENGINE_REV")) { it.ect != null },
            Rule("redline", "Redline beep", During.DRIVING, 5 * MINUTE, "The car gives no throttle reading.", setOf("REDLINE_BEEP")) { it.thr != null },
            Rule("break", "Break reminder", During.RUNNING, 5 * MINUTE, "The car gives no speed.", setOf("BREAK_REMINDER")) { it.t.spd != null },
            Rule("handbrake", "Handbrake left on", During.DRIVING, 5 * MINUTE, "No handbrake wire.", setOf("HANDBRAKE_DRIVING"), optional = true,
                expectMs = 120 * MINUTE, expected = "The wire never read as pulled.",
                works = { it.t.hb == true && !it.moving }) { it.t.hb != null },
            Rule("battery", "Battery at engine start", During.RUNNING, 5 * MINUTE, "No battery sensor (INA226).", setOf("CRANK", "BATTERY_WEAK"),
                optional = true, expectMs = 120 * MINUTE, expected = "The sensor works, but no engine start was ever caught.") { it.t.vbat != null },
            Rule("ac", "AC cooling check", During.RUNNING, 10 * MINUTE, "No temperature probes at the vent and in the cabin.", setOf("AC_WEAK"),
                optional = true) { it.t.ventC != null && it.t.cabinC != null }
        )

        private fun percent(v: Double): String =
            (if (v == Math.rint(v)) "%.0f" else "%.1f").format(Locale.US, v) + " %"

        private fun minutes(ms: Long): String =
            max(1L, (ms + MINUTE - 1) / MINUTE).let { if (it == 1L) "1 minute" else "$it minutes" }
    }
}
