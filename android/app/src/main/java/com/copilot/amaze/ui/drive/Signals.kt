package com.copilot.amaze.ui.drive

import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.Levels
import com.copilot.amaze.ui.Tone
import java.util.Locale

/** A stretch of a meter's range that means trouble. */
class Zone(val from: Double, val to: Double, val tone: Tone)

/** A live value the Drive screen can show: its name, unit, range and limits. */
enum class Sig(
    val label: String, val unit: String, val lo: Double, val hi: Double,
    /** Grows from zero both ways. */
    val centre: Boolean = false,
    vararg val zones: Zone
) {
    RPM("RPM", "rpm", 0.0, 7000.0),
    SPEED("SPEED", "km/h", 0.0, 140.0),
    THROTTLE("THROTTLE", "%", 0.0, 100.0),
    LOAD("ENGINE LOAD", "%", 0.0, 100.0, false, Zone(Levels.LOAD_WARN, 100.0, Tone.WARN)),
    MAP("MANIFOLD", "kPa", 20.0, 105.0),
    INTAKE("INTAKE AIR", "°C", 0.0, 70.0, false, Zone(Levels.INTAKE_WARN, 70.0, Tone.WARN)),
    TRIM("FUEL TRIM", "%", -20.0, 20.0, true, Zone(-20.0, -Levels.TRIM_WARN, Tone.WARN), Zone(Levels.TRIM_WARN, 20.0, Tone.WARN)),
    ECONOMY("ECONOMY", "km/L", 0.0, 30.0),
    FLOW("FUEL FLOW", "L/h", 0.0, 6.0),
    AVERAGE("TRIP AVERAGE", "km/L", 0.0, 30.0),
    ACCEL("ACCELERATION", "g", -0.6, 0.6, true,
        Zone(-0.6, -Levels.ACCEL_CRIT, Tone.CRIT), Zone(-Levels.ACCEL_CRIT, -Levels.ACCEL_WARN, Tone.WARN),
        Zone(Levels.ACCEL_WARN, Levels.ACCEL_CRIT, Tone.WARN), Zone(Levels.ACCEL_CRIT, 0.6, Tone.CRIT)),
    GRADE("GRADE", "", -10.0, 10.0, true),
    COOLANT("COOLANT", "°C", 40.0, 120.0, false,
        Zone(Levels.COOLANT_WARN, Levels.COOLANT_CRIT, Tone.WARN), Zone(Levels.COOLANT_CRIT, 120.0, Tone.CRIT)),
    BRAKE("BRAKE HEAT", "", 0.0, 100.0, false,
        Zone(Levels.BRAKE_WARN, Levels.BRAKE_CRIT, Tone.WARN), Zone(Levels.BRAKE_CRIT, 100.0, Tone.CRIT)),
    CLUTCH("CLUTCH HEAT", "kJ", 0.0, 200.0),
    VENT("AC VENT", "°C", 0.0, 40.0),
    OUTSIDE("OUTSIDE", "°C", 0.0, 50.0),
    CABIN("CABIN", "°C", 0.0, 50.0),
    BATTERY("BATTERY", "V", 11.0, 15.0, false,
        Zone(11.0, Levels.BATTERY_CRIT, Tone.CRIT), Zone(Levels.BATTERY_CRIT, Levels.BATTERY_WARN, Tone.WARN));

    fun read(s: Snapshot): Double? = when (this) {
        RPM -> s.rpm
        SPEED -> s.t?.spd
        THROTTLE -> s.thr
        LOAD -> s.lod
        MAP -> s.map
        INTAKE -> s.iat
        TRIM -> s.trimTotal
        ECONOMY -> if (s.t?.cut == true) 30.0 else s.t?.kml
        FLOW -> s.t?.lph
        AVERAGE -> s.tripAvgKml
        ACCEL -> s.t?.fx
        GRADE -> s.t?.grade
        COOLANT -> s.ect
        BRAKE -> s.t?.brakeIdx
        CLUTCH -> s.t?.clutchKj
        VENT -> s.t?.ventC
        OUTSIDE -> s.t?.ambC
        CABIN -> s.t?.cabinC
        BATTERY -> s.batteryV
    }

    fun format(v: Double?): String = when (this) {
        RPM -> Fmt.rpm(v)
        TRIM -> Fmt.signedOne(v)
        ECONOMY, FLOW, AVERAGE, BATTERY -> Fmt.one(v)
        ACCEL -> if (v == null) Fmt.DASH else String.format(Locale.US, "%+.2f", v).replace("-", Fmt.MINUS)
        GRADE -> Fmt.grade(v)
        INTAKE, COOLANT, VENT, OUTSIDE, CABIN -> Fmt.celsius(v)
        else -> Fmt.int(v)
    }

    fun tone(v: Double?, s: Snapshot): Tone {
        if (v == null) return Tone.NONE
        return when (this) {
            RPM -> if (v >= redline(s)) Tone.CRIT else Tone.NONE
            LOAD -> Levels.load(v)
            INTAKE -> Levels.intake(v)
            TRIM -> Levels.trim(v)
            ACCEL -> Levels.accel(v)
            COOLANT -> Levels.coolant(v)
            BRAKE -> Levels.brake(v)
            BATTERY -> Levels.battery(v, (s.rpm ?: 0.0) > 400)
            // Good while the engine burns less than this trip's average
            ECONOMY -> if (s.t?.cut == true || s.tripAvgKml.let { it != null && v >= it }) Tone.GOOD else Tone.NONE
            VENT -> {
                // Cold, or "weak" by the same three limits as the ESP32's own alert and the Health screen
                val cabin = s.t?.cabinC
                when {
                    v <= (s.cfgThr("ac_vent_max") ?: 14.0) -> Tone.INFO
                    cabin == null || cabin - v < (s.cfgThr("ac_delta") ?: 4.0) -> Tone.NONE
                    cabin > (s.cfgThr("ac_cabin_min") ?: 27.0) -> Tone.WARN
                    else -> Tone.NONE
                }
            }
            else -> Tone.NONE
        }
    }

    /** A tick on the bar: the trip average on Economy, the learned fan temperature on Coolant. */
    fun marker(s: Snapshot): Double? = when (this) {
        ECONOMY -> s.tripAvgKml
        COOLANT -> s.cfgNum("fan_peak")?.takeIf { it > 0 }
        else -> null
    }

    companion object {
        val ALL = values()
        fun redline(s: Snapshot): Double = s.cfgNum("redline")?.takeIf { it > 1000 } ?: 5700.0
    }
}

/** The last minute of one signal, two samples a second. */
class Trend(val cap: Int = 120) {
    private val v = FloatArray(cap)
    private var head = 0
    var count = 0
        private set
    /** Lowest and highest known value; NaN while there is none. */
    var min = Float.NaN
        private set
    var max = Float.NaN
        private set

    fun clear() {
        count = 0
        min = Float.NaN
        max = Float.NaN
    }

    fun add(x: Double?) {
        v[head] = x?.toFloat() ?: Float.NaN
        head = (head + 1) % cap
        if (count < cap) count++
        min = Float.NaN
        max = Float.NaN
        for (i in 0 until count) {
            val y = v[i]
            if (y.isNaN()) continue
            if (min.isNaN() || y < min) min = y
            if (max.isNaN() || y > max) max = y
        }
    }

    /** Oldest first, i in 0 until count; NaN = unknown at that moment. */
    operator fun get(i: Int): Float = v[(head - count + i + cap * 2) % cap]
}

/**
 * One signal as it is drawn now. The slots live as long as the view and are
 * updated in place when data arrives, so drawing a frame creates nothing.
 */
class Slot(val sig: Sig) {
    var known = false
        private set
    var value = 0.0
        private set
    var text: String = Fmt.DASH
        private set
    var tone = Tone.NONE
        private set
    /** "CUT" (rolling on zero fuel) is a word, not an amount. */
    val unit: String get() = if (text == CUT) "" else sig.unit
    /** NaN = none. */
    var marker = Double.NaN
        private set
    val trend = Trend()

    fun update(s: Snapshot) {
        val v = sig.read(s)
        val cut = sig == Sig.ECONOMY && s.t?.cut == true
        if (v == null) {
            if (known) text = Fmt.DASH
            known = false
        } else {
            if (cut) text = CUT else if (!known || v != value || text == CUT) text = sig.format(v)
            known = true
            value = v
        }
        tone = sig.tone(v, s)
        marker = sig.marker(s) ?: Double.NaN
    }

    /** Puts the current value into the last minute. */
    fun sample() = trend.add(if (known) value else null)

    private companion object {
        const val CUT = "CUT"
    }
}

/** Every [Sig] with its current value and last minute. */
class Signals {
    private val slots = Array(Sig.ALL.size) { Slot(Sig.ALL[it]) }
    private var lastSample = Long.MIN_VALUE

    operator fun get(s: Sig): Slot = slots[s.ordinal]

    fun update(s: Snapshot) {
        for (x in slots) x.update(s)
        if (lastSample == Long.MIN_VALUE || s.now < lastSample || s.now - lastSample > SAMPLE_MS * slots[0].trend.cap) {
            // First data, a clock that went backwards (demo start) or a pause of over a minute: start afresh
            for (x in slots) { x.trend.clear(); x.sample() }
            lastSample = s.now
            return
        }
        val steps = ((s.now - lastSample) / SAMPLE_MS).toInt()
        if (steps == 0) return
        // Samples sit on a fixed grid, so 120 of them are a minute whatever the screen's own pace
        lastSample += steps * SAMPLE_MS
        for (x in slots) {
            // A hiccup of the screen repeats the value; a real pause leaves a gap in the line
            for (i in 1 until steps) if (steps <= HOLD_STEPS) x.sample() else x.trend.add(null)
            x.sample()
        }
    }

    private companion object {
        const val SAMPLE_MS = 500L
        const val HOLD_STEPS = 4
    }
}
