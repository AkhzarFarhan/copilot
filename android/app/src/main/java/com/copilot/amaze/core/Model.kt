package com.copilot.amaze.core

import org.json.JSONArray
import org.json.JSONObject

/** Reads a number; absent, null or non-numeric -> null. Never throws. */
fun JSONObject.num(name: String): Double? {
    if (!has(name) || isNull(name)) return null
    val v = optDouble(name, Double.NaN)
    return if (v.isNaN() || v.isInfinite()) null else v
}

fun JSONObject.int(name: String): Int? = num(name)?.toInt()

fun JSONObject.long(name: String): Long? = num(name)?.toLong()

/** Booleans may arrive as true/false or 0/1. */
fun JSONObject.bool(name: String): Boolean? {
    if (!has(name) || isNull(name)) return null
    return when (val v = opt(name)) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v == "true" || v == "1"
        else -> null
    }
}

fun JSONObject.str(name: String): String? =
    if (!has(name) || isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }

fun JSONArray?.strings(): List<String> {
    if (this == null) return emptyList()
    val out = ArrayList<String>(length())
    for (i in 0 until length()) optString(i).takeIf { it.isNotBlank() }?.let { out += it }
    return out
}

/** One `E` line. [rxMs] is Android elapsedRealtime when it arrived. */
data class AlertEvent(
    val id: String,
    val prio: Int,
    val msg: String?,
    val chime: String?,
    val audio: Boolean,
    val extras: JSONObject?,
    val espT: Long?,
    val rxMs: Long,
    val wallMs: Long
)

/** The fields of one `T` line. Absent in the line = null here (PROTOCOL: unknown). */
data class Telemetry(
    val gear: Int?,
    val recGear: Int?,
    val shift: String?,
    val spd: Double?,
    val grade: Double?,
    val fx: Double?,
    val vdot: Double?,
    val lph: Double?,
    val kml: Double?,
    val cut: Boolean?,
    val brakeIdx: Double?,
    val tripKm: Double?,
    val tripL: Double?,
    val tripRs: Double?,
    val cutKm: Double?,
    val idleS: Double?,
    val clutchKj: Double?,
    val ventC: Double?,
    val ambC: Double?,
    val cabinC: Double?,
    val vbat: Double?,
    val hb: Boolean?,
    val hbFault: Boolean?,
    val obdHz: Double?,
    val bt: Boolean?,
    val espT: Long?,
    /** Sideways specific force, g, + = left. Null from firmware before it was added, or while the IMU is stale. */
    val fy: Double? = null,
    /** Headlights on. Null until firmware 1.3 with the headlight wire fitted (`ill_dim` = 1). */
    val illOn: Boolean? = null
) {
    companion object {
        fun from(o: JSONObject) = Telemetry(
            gear = o.int("gear"), recGear = o.int("rec_gear"), shift = o.str("shift"),
            spd = o.num("spd"), grade = o.num("grade"), fx = o.num("fx"), vdot = o.num("vdot"),
            lph = o.num("lph"), kml = o.num("kml"), cut = o.bool("cut"), brakeIdx = o.num("brake_idx"),
            tripKm = o.num("trip_km"), tripL = o.num("trip_l"), tripRs = o.num("trip_rs"),
            cutKm = o.num("cut_km"), idleS = o.num("idle_s"), clutchKj = o.num("clutch_kj"),
            ventC = o.num("vent_c"), ambC = o.num("amb_c"), cabinC = o.num("cabin_c"),
            vbat = o.num("vbat"), hb = o.bool("hb"), hbFault = o.bool("hb_fault"),
            obdHz = o.num("obd_hz"), bt = o.bool("bt"), espT = o.long("t"), fy = o.num("fy"),
            illOn = o.bool("ill_on")
        )
    }
}

data class Probe(val idx: Int, val rom: String, val celsius: Double?, val role: String?)

data class DtcReport(val stored: List<String>, val pending: List<String>, val ok: Boolean, val rxMs: Long)

data class BootInfo(
    val fw: String?,
    val boots: Long?,
    val rstName: String?,
    val tripRestored: Boolean,
    val rxMs: Long,
    val build: String? = null
)

data class MisfireCyl(val n: Int, val ewma: Double?, val cur: Double?)

data class TrimSample(val idle: Double?, val cruise: Double?, val wallMs: Long)

data class Crank(val vmin: Double?, val ms: Long?, val wallMs: Long)

data class Oversize(val what: String, val len: Int)

/** The banner currently shown (one at a time). */
data class Banner(val prio: Int, val text: String, val id: String, val shownMs: Long, val untilMs: Long)

enum class FocusMode(val label: String) {
    COOLANT("COOLANT"),
    ROAD_AHEAD("ROAD AHEAD"),
    DESCENT("DESCENT"),
    CLIMB("CLIMB"),
    IDLE("IDLE"),
    EFFICIENCY("EFFICIENCY")
}

/** A remembered road feature the car is approaching. */
/** A trip summary shown over the Drive screen: when the engine stops, or for the last trip at the next start. */
data class TripReport(
    val row: TripRow,
    /** True once the trip is closed (shown at the next start); false right after the engine stopped. */
    val finished: Boolean,
    /** km/L over recent earlier trips, to compare against. */
    val usualKml: Double?,
    val score: Int,
    val grade: String
)

data class RoadAhead(val distanceM: Double, val type: String, val scrape: Boolean)

/** App-side numbers about the current stop, today and this trip. */
data class TripView(
    val stopActive: Boolean,
    val stopSeconds: Double,
    val stopLitres: Double,
    val stopRupees: Double,
    val idleRupeesPerMin: Double?,
    val todayIdleSeconds: Double,
    val todayIdleRupees: Double,
    val tripSeconds: Double,
    val movingSeconds: Double,
    val cutMovingSeconds: Double,
    val lugging: Int,
    val harshAccel: Int,
    val harshBrake: Int,
    val maxCoolant: Double?,
    val idleLitres: Double,
    val fuelSinceFillL: Double,
    val kmSinceFill: Double,
    /** Live g-meter, g: forward (+ = speeding up, − = braking) and sideways (+ = toward the left, as `fy`). */
    val gLong: Double? = null,
    val gLat: Double? = null,
    /** Smoothness 0–100 this trip, once there is enough moving time. */
    val smooth: Int? = null,
    val peakBrakeG: Double? = null,
    val peakAccelG: Double? = null,
    val peakCornerG: Double? = null
) {
    companion object {
        val EMPTY = TripView(false, 0.0, 0.0, 0.0, null, 0.0, 0.0, 0.0, 0.0, 0.0, 0, 0, 0, null, 0.0, 0.0, 0.0)
    }
}

data class Place(val lat: Double, val lon: Double)

/** One finished (or in-progress) drive for the trip history. */
data class TripRow(
    val startWallMs: Long,
    val durationS: Double,
    val km: Double,
    val litres: Double,
    val rupees: Double,
    val idleS: Double,
    val cutPct: Double,
    val clutchKj: Double,
    val maxCoolant: Double?,
    val p1: Int,
    val p2: Int,
    val p3: Int,
    /** ESP32 lifetime km counter when the trip ended (Car Link); null in rows saved before it existed. */
    val totalKm: Double? = null,
    val harshAccel: Int = 0,
    val harshBrake: Int = 0,
    val lugging: Int = 0,
    val idleLitres: Double = 0.0,
    /** Smoothness 0–100; null without the motion sensor or on short trips. */
    val smooth: Int? = null,
    val peakBrakeG: Double? = null,
    val peakCornerG: Double? = null,
    /** False for rows saved before the driving-habit columns existed: their zeros mean "not counted". */
    val habitsKnown: Boolean = true,
    /** The trip's own random name; null in rows saved before it existed. */
    val tid: String? = null,
    /** Which clock the start time comes from; null in rows saved before it was noted. */
    val clock: TimeSource? = null,
    /** Where the trip began and ended, if GPS knew. For this app only: never sent, shared or exported. */
    val from: Place? = null,
    val to: Place? = null
) {
    val kml: Double? get() = if (litres >= 0.05) km / litres else null

    /** The same for one trip however often it is saved again, even when its start time is corrected. */
    val key: String get() = tid ?: startWallMs.toString()

    val endWallMs: Long get() = startWallMs + Math.round(durationS * 1000)
}
