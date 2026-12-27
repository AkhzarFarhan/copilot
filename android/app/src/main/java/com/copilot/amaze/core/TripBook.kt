package com.copilot.amaze.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * App-side trip accounting, robust to app restarts and ESP32 restarts.
 *
 * The ESP32's `T` line carries cumulative trip values (km, litres, ₹, zero-fuel
 * km, idle seconds, clutch heat) that survive ESP32 crashes and reset only at a
 * key-on (POWERON boot) or `reset_trip`. This book applies the *difference*
 * between consecutive values, so nothing is counted twice and nothing is lost
 * when the app restarts mid-drive: the first `T` after a restart simply
 * continues from the persisted last values.
 *
 * A new drive starts when the values go down, when a key-on boot is seen, or
 * after `reset_trip`; the previous drive is then handed to [onTripFinished].
 *
 * A drive has its own random name and its length is counted with Android's monotonic clock
 * ([boot] tells whether that clock restarted), so a head-unit clock that jumps by years changes
 * neither. Its start time is worked out again when a better clock becomes known.
 *
 * Not thread-safe: call from one thread (the engine worker).
 */
class TripBook(
    private val boot: Long = 0,
    private val newId: () -> String = { UUID.randomUUID().toString().replace("-", "").take(12) },
    private val onTripFinished: (TripRow) -> Unit = {}
) {

    private class Row {
        /** Null for a drive that was already running when this version was installed. */
        var tid: String? = null
        var startWall = 0L
        var clock: TimeSource? = null
        var durMs = 0L
        var lastWall = 0L
        var km = 0.0
        var litres = 0.0
        var rupees = 0.0
        var idleS = 0.0
        var clutch = 0.0
        var movingS = 0.0
        var cutMovingS = 0.0
        var idleLitres = 0.0
        var maxEct: Double? = null
        var p1 = 0
        var p2 = 0
        var p3 = 0
        var lugging = 0
        var harshAccel = 0
        var harshBrake = 0
        var gN = 0              // moving g samples
        var gSmooth = 0         // of those, gentle ones
        var peakBrake = 0.0
        var peakAccel = 0.0
        var peakCorner = 0.0
        var from: Place? = null
        var to: Place? = null

        fun smooth(): Int? = if (gN >= MIN_G_SAMPLES) (gSmooth * 100.0 / gN).roundToInt() else null

        fun toRow() = TripRow(
            startWallMs = startWall,
            durationS = durMs / 1000.0,
            km = km, litres = litres, rupees = rupees, idleS = idleS,
            cutPct = if (movingS > 1) (cutMovingS / movingS * 100).coerceIn(0.0, 100.0) else 0.0,
            clutchKj = clutch, maxCoolant = maxEct, p1 = p1, p2 = p2, p3 = p3,
            harshAccel = harshAccel, harshBrake = harshBrake, lugging = lugging, idleLitres = idleLitres,
            smooth = smooth(),
            peakBrakeG = peakBrake.takeIf { gN > 0 },
            peakCornerG = peakCorner.takeIf { gN > 0 && it > 0 },
            tid = tid, clock = clock, from = from, to = to
        )
    }

    private class Totals(
        val km: Double, val l: Double, val rs: Double,
        val cut: Double, val idle: Double, val clutch: Double
    )

    private var row: Row? = null
    private var last: Totals? = null
    private var boots: Long? = null
    private var pendingNewTrip = false
    /** When the last telemetry came ([boot]'s monotonic clock), and in which boot that was. */
    private var lastEl: Long? = null
    private var lastBoot = 0L
    /** Where the drive before this one ended: the car is still there when the next one begins. */
    private var parkedAt: Place? = null

    var fuelSinceFillL = 0.0
        private set
    var kmSinceFill = 0.0
        private set

    private var dayKey = ""
    private var todayIdleS = 0.0
    private var todayIdleRs = 0.0

    // Transient (not persisted)
    private var lastTeleMs = -1L
    private var fix: Place? = null
    private var fixMs = 0L
    private var stopActive = false
    private var stopStartMs = 0L
    private var stopLitres = 0.0
    private var stopRupees = 0.0
    private var stopLph: Double? = null
    private var accelSince: Long? = null
    private var accelCounted = false
    private var brakeSince: Long? = null
    private var brakeCounted = false
    private var gLong: Double? = null
    private var gLat: Double? = null
    private var fyBias = 0.0
    private var fyBiasSet = false

    /** True when something worth saving changed since the last [toJson]. */
    var dirty = false
        private set

    fun onBootInfo(bootCount: Long?, tripRestored: Boolean, again: Boolean) {
        if (!again && !tripRestored) pendingNewTrip = true
        if (bootCount != null) {
            val known = boots
            if (known != null && known != bootCount && !tripRestored) pendingNewTrip = true
            if (known == null || !pendingNewTrip) boots = bootCount
        }
        if (pendingNewTrip && bootCount != null) boots = bootCount
        dirty = true
    }

    fun onResetTrip() {
        pendingNewTrip = true
        dirty = true
    }

    /** [now] is monotonic, [wall] the time of day and [source] where that comes from. */
    fun onTelemetry(
        t: Telemetry, now: Long, wall: Long, day: String, price: Double, ect: Double?, rpm: Double?,
        source: TimeSource = TimeSource.UNIT
    ) {
        rollDay(day)
        val gap = sinceLast(now, wall)
        var started = false
        val dt = if (lastTeleMs >= 0) ((now - lastTeleMs) / 1000.0).coerceIn(0.0, 1.0) else 0.0
        lastTeleMs = now

        val km = t.tripKm
        if (km != null) {
            val cur = Totals(km, t.tripL ?: 0.0, t.tripRs ?: 0.0, t.cutKm ?: 0.0, t.idleS ?: 0.0, t.clutchKj ?: 0.0)
            val prev = last
            val reset = prev != null && (cur.km < prev.km - 0.05 || cur.l < prev.l - 0.01 || cur.idle < prev.idle - 2.0)
            if (pendingNewTrip || prev == null || reset || row == null) {
                startTrip(now, wall, source)
                started = true
            }
            val base = last ?: ZERO
            val r = row!!
            val dKm = (cur.km - base.km).coerceAtLeast(0.0)
            val dL = (cur.l - base.l).coerceAtLeast(0.0)
            r.km += dKm
            r.litres += dL
            r.rupees += (cur.rs - base.rs).coerceAtLeast(0.0)
            r.clutch += (cur.clutch - base.clutch).coerceAtLeast(0.0)
            val dIdle = (cur.idle - base.idle).coerceAtLeast(0.0)
            r.idleS += dIdle
            todayIdleS += dIdle
            fuelSinceFillL += dL
            kmSinceFill += dKm
            last = cur
        }
        if (pendingNewTrip) return          // the old drive is over, the new one has no numbers yet
        lastEl = now
        lastBoot = boot
        val r = row ?: return
        if (!started) r.durMs += gap ?: 0
        r.lastWall = wall
        stamp(r, wall, source)
        ect?.let { r.maxEct = maxOf(r.maxEct ?: it, it) }

        val spd = t.spd
        if (spd != null && spd > 0.5) {
            r.movingS += dt
            if (t.cut == true) r.cutMovingS += dt
        }

        val stopped = spd != null && spd == 0.0 && rpm != null && rpm > 400.0
        if (stopped) {
            if (!stopActive) {
                stopActive = true
                stopStartMs = now
                stopLitres = 0.0
                stopRupees = 0.0
            }
            val lph = t.lph ?: 0.0
            stopLph = t.lph
            val litres = lph * dt / 3600.0
            stopLitres += litres
            stopRupees += litres * price
        } else {
            endStop()
        }

        harsh(t.vdot, now, r)
        gForce(t, r)
        dirty = true
    }

    /**
     * A GPS position. The drive ends at the last one while the engine runs. It begins at one from
     * its first 300 m; if GPS wakes up later than that, where the car was parked, unless it can't
     * have come from there. Otherwise its start stays unknown.
     */
    fun onFix(lat: Double, lon: Double, accuracyM: Double?, now: Long) {
        if (accuracyM != null && accuracyM > MAX_FIX_M) return
        val here = Place(lat, lon)
        fix = here
        fixMs = now
        val r = row ?: return
        if (pendingNewTrip || (measured(now) ?: Long.MAX_VALUE) > LIVE_MS) return
        if (r.from == null) {
            val parked = parkedAt
            if (r.km <= NEAR_START_KM) r.from = here
            else if (parked != null && RoadMemory.distance(parked.lat, parked.lon, lat, lon) / 1000 <= r.km * 1.05 + NEAR_START_KM) r.from = parked
        }
        r.to = here
        dirty = true
    }

    /** Telemetry stopped (ELM327 or ESP32 lost): close the current stop. */
    fun onDataLost() {
        endStop()
        lastTeleMs = -1L
        accelSince = null
        brakeSince = null
        gLong = null
        gLat = null
    }

    fun onEvent(e: AlertEvent) {
        val r = row ?: return
        if (e.id == "LUG_DOWNSHIFT") r.lugging++
        if (!e.audio || e.id == "REDLINE_BEEP") return
        when (e.prio) {
            1 -> r.p1++
            2 -> r.p2++
            else -> r.p3++
        }
        dirty = true
    }

    /** After a fill-up the counters start again from zero. */
    fun onFill() {
        fuelSinceFillL = 0.0
        kmSinceFill = 0.0
        dirty = true
    }

    /** The trip so far, with the fuel of a stop that is still going on. */
    fun current(): TripRow? = row?.toRow()?.let { if (stopActive) it.copy(idleLitres = it.idleLitres + stopLitres) else it }

    fun view(now: Long, day: String, price: Double): TripView {
        rollDay(day)
        val r = row
        return TripView(
            stopActive = stopActive,
            stopSeconds = if (stopActive) (now - stopStartMs) / 1000.0 else 0.0,
            stopLitres = if (stopActive) stopLitres else 0.0,
            stopRupees = if (stopActive) stopRupees else 0.0,
            idleRupeesPerMin = idleRupeesPerMin(price),
            todayIdleSeconds = todayIdleS,
            todayIdleRupees = todayIdleRs + if (stopActive) stopRupees else 0.0,
            tripSeconds = (r?.durMs ?: 0) / 1000.0,
            movingSeconds = r?.movingS ?: 0.0,
            cutMovingSeconds = r?.cutMovingS ?: 0.0,
            lugging = r?.lugging ?: 0,
            harshAccel = r?.harshAccel ?: 0,
            harshBrake = r?.harshBrake ?: 0,
            maxCoolant = r?.maxEct,
            idleLitres = (r?.idleLitres ?: 0.0) + if (stopActive) stopLitres else 0.0,
            fuelSinceFillL = fuelSinceFillL,
            kmSinceFill = kmSinceFill,
            gLong = gLong,
            gLat = gLat,
            smooth = r?.smooth(),
            peakBrakeG = r?.let { x -> x.peakBrake.takeIf { x.gN > 0 } },
            peakAccelG = r?.let { x -> x.peakAccel.takeIf { x.gN > 0 } },
            peakCornerG = r?.let { x -> x.peakCorner.takeIf { x.gN > 0 && it > 0 } }
        )
    }

    /** ₹ per minute at the current idle (from the latest L/h while stopped). */
    fun idleRupeesPerMin(price: Double): Double? = stopLph?.takeIf { stopActive }?.let { it * price / 60.0 }

    /**
     * Ms since the last telemetry. After a restart of the head unit only the time of day is left
     * to tell, so then it counts only when it makes sense (up to half an hour). Null: unknown.
     */
    fun sinceLast(now: Long, wall: Long): Long? =
        measured(now) ?: row?.let { wall - it.lastWall }?.takeIf { it in 0..MAX_WALL_GAP_MS }

    private fun measured(now: Long): Long? = lastEl?.let { now - it }?.takeIf { lastBoot == boot && it >= 0 }

    /** Works out the start again when [source] is better than what it came from, or that clock was corrected. */
    private fun stamp(r: Row, wall: Long, source: TimeSource) {
        val old = r.clock ?: return
        val start = wall - r.durMs
        if (source > old || (source == old && abs(start - r.startWall) > CLOCK_MOVED_MS)) {
            r.startWall = start
            r.clock = source
        }
    }

    private fun startTrip(now: Long, wall: Long, source: TimeSource) {
        row?.let { old ->
            endStop()
            measured(now)?.let { stamp(old, wall - it, source) }     // it may have ended before the time was known
            val finished = old.toRow()
            if (finished.km >= 0.1 || finished.durationS >= 120) onTripFinished(finished)
            // Without a position on the way, only a car that hardly moved is still where it was.
            if (old.to != null || old.km > NEAR_START_KM) parkedAt = old.to
        }
        row = Row().apply {
            tid = newId(); startWall = wall; lastWall = wall; clock = source
            from = fix?.takeIf { now - fixMs in 0..FRESH_FIX_MS }
        }
        last = null
        pendingNewTrip = false
        stopActive = false
    }

    private fun endStop() {
        if (!stopActive) return
        stopActive = false
        todayIdleRs += stopRupees
        row?.let { it.idleLitres += stopLitres }
        stopLph = null
    }

    private fun harsh(vdot: Double?, now: Long, r: Row) {
        if (vdot != null && vdot > 2.5) {
            val s = accelSince ?: now.also { accelSince = it }
            if (!accelCounted && now - s >= 500) { r.harshAccel++; accelCounted = true }
        } else {
            accelSince = null
            accelCounted = false
        }
        if (vdot != null && vdot < -3.0) {
            val s = brakeSince ?: now.also { brakeSince = it }
            if (!brakeCounted && now - s >= 500) { r.harshBrake++; brakeCounted = true }
        } else {
            brakeSince = null
            brakeCounted = false
        }
    }

    /**
     * g-meter. Forward g is the IMU's forward force minus the slope's share of
     * gravity (or, without the IMU, the speed slope). Sideways g is `fy` less a
     * slow baseline, which removes mount roll and road camber. While moving,
     * each sample counts toward the trip's smoothness and peaks.
     */
    private fun gForce(t: Telemetry, r: Row) {
        val fx = t.fx
        val long = if (fx != null) fx - sin(Math.toRadians(t.grade ?: 0.0)) else t.vdot?.let { it / 9.81 }
        val fy = t.fy
        val lat = if (fy != null) {
            if (!fyBiasSet) { fyBias = fy; fyBiasSet = true } else fyBias += (fy - fyBias) / FY_BIAS_SAMPLES
            fy - fyBias
        } else null
        gLong = long
        gLat = lat
        val spd = t.spd ?: return
        if (spd < 8.0 || long == null) return
        val l = long.coerceIn(-G_CLAMP, G_CLAMP)
        val s = (lat ?: 0.0).coerceIn(-G_CLAMP, G_CLAMP)
        r.gN++
        if (sqrt(l * l + s * s) < SMOOTH_G) r.gSmooth++
        if (-l > r.peakBrake) r.peakBrake = -l
        if (l > r.peakAccel) r.peakAccel = l
        if (abs(s) > r.peakCorner) r.peakCorner = abs(s)
    }

    /** An empty [day] means that the date isn't known. */
    private fun rollDay(day: String) {
        if (day.isEmpty() || day == dayKey) return
        if (dayKey.isNotEmpty()) {
            todayIdleS = 0.0
            todayIdleRs = 0.0
        }
        dayKey = day
        dirty = true
    }

    fun toJson(): String {
        dirty = false
        val o = JSONObject()
        o.put("v", 1)
        boots?.let { o.put("boots", it) }
        o.put("pending", pendingNewTrip)
        o.put("fuelSinceFill", fuelSinceFillL)
        o.put("kmSinceFill", kmSinceFill)
        o.put("day", dayKey)
        o.put("todayIdleS", todayIdleS)
        o.put("todayIdleRs", todayIdleRs + if (stopActive) stopRupees else 0.0)
        last?.let {
            o.put("last", JSONObject().put("km", it.km).put("l", it.l).put("rs", it.rs)
                .put("cut", it.cut).put("idle", it.idle).put("clutch", it.clutch))
        }
        lastEl?.let { o.put("lastEl", it).put("lastBoot", lastBoot) }
        parkedAt?.let { o.put("parked", it.toJson()) }
        row?.let {
            o.put("row", JSONObject()
                .put("tid", it.tid ?: JSONObject.NULL).put("clock", it.clock?.key ?: JSONObject.NULL).put("durMs", it.durMs)
                .put("start", it.startWall).put("lastWall", it.lastWall)
                .put("km", it.km).put("l", it.litres).put("rs", it.rupees).put("idle", it.idleS)
                .put("clutch", it.clutch).put("moving", it.movingS).put("cutMoving", it.cutMovingS)
                .put("idleL", it.idleLitres).put("maxEct", it.maxEct ?: JSONObject.NULL)
                .put("p1", it.p1).put("p2", it.p2).put("p3", it.p3).put("lug", it.lugging)
                .put("ha", it.harshAccel).put("hb", it.harshBrake)
                .put("gN", it.gN).put("gS", it.gSmooth).put("pb", it.peakBrake).put("pa", it.peakAccel).put("pc", it.peakCorner)
                .put("from", it.from?.toJson() ?: JSONObject.NULL).put("to", it.to?.toJson() ?: JSONObject.NULL))
        }
        return o.toString()
    }

    fun load(json: String) {
        val o = try { JSONObject(json) } catch (_: Exception) { return }
        boots = o.long("boots")
        pendingNewTrip = o.bool("pending") ?: false
        fuelSinceFillL = o.num("fuelSinceFill") ?: 0.0
        kmSinceFill = o.num("kmSinceFill") ?: 0.0
        dayKey = o.str("day") ?: ""
        todayIdleS = o.num("todayIdleS") ?: 0.0
        todayIdleRs = o.num("todayIdleRs") ?: 0.0
        last = o.optJSONObject("last")?.let {
            Totals(it.num("km") ?: 0.0, it.num("l") ?: 0.0, it.num("rs") ?: 0.0,
                it.num("cut") ?: 0.0, it.num("idle") ?: 0.0, it.num("clutch") ?: 0.0)
        }
        lastEl = o.long("lastEl")
        lastBoot = o.long("lastBoot") ?: 0L
        parkedAt = o.place("parked")
        row = o.optJSONObject("row")?.let {
            Row().apply {
                tid = it.str("tid")
                clock = TimeSource.of(it.str("clock"))
                startWall = it.long("start") ?: 0L
                lastWall = it.long("lastWall") ?: startWall
                durMs = it.long("durMs") ?: (lastWall - startWall).coerceAtLeast(0L)
                km = it.num("km") ?: 0.0
                litres = it.num("l") ?: 0.0
                rupees = it.num("rs") ?: 0.0
                idleS = it.num("idle") ?: 0.0
                clutch = it.num("clutch") ?: 0.0
                movingS = it.num("moving") ?: 0.0
                cutMovingS = it.num("cutMoving") ?: 0.0
                idleLitres = it.num("idleL") ?: 0.0
                maxEct = it.num("maxEct")
                p1 = it.int("p1") ?: 0
                p2 = it.int("p2") ?: 0
                p3 = it.int("p3") ?: 0
                lugging = it.int("lug") ?: 0
                harshAccel = it.int("ha") ?: 0
                harshBrake = it.int("hb") ?: 0
                gN = it.int("gN") ?: 0
                gSmooth = it.int("gS") ?: 0
                peakBrake = it.num("pb") ?: 0.0
                peakAccel = it.num("pa") ?: 0.0
                peakCorner = it.num("pc") ?: 0.0
                from = it.place("from")
                to = it.place("to")
            }
        }
        if (row == null) last = null
        dirty = false
    }

    companion object {
        private val ZERO = Totals(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        /** Combined g below this counts as smooth driving. */
        const val SMOOTH_G = 0.18
        /** 30 s of moving samples at 5 Hz before a smoothness score is given. */
        const val MIN_G_SAMPLES = 150
        /** Sideways baseline time constant in samples (about 30 s at 5 Hz). */
        private const val FY_BIAS_SAMPLES = 150.0
        /** Ignore readings beyond this (bumps, a knocked sensor). */
        private const val G_CLAMP = 1.2
        /** Positions worse than this could be the next street. */
        private const val MAX_FIX_M = 50.0
        private const val NEAR_START_KM = 0.3
        private const val FRESH_FIX_MS = 60_000L
        /** Telemetry comes 5 times a second; older than this, the engine is off. */
        private const val LIVE_MS = 5_000L

        private fun Place.toJson() = JSONArray().put(lat).put(lon)
        private fun JSONObject.place(key: String): Place? = optJSONArray(key)?.let {
            val lat = it.optDouble(0)
            val lon = it.optDouble(1)
            if (lat.isNaN() || lon.isNaN()) null else Place(lat, lon)
        }

        private const val MAX_WALL_GAP_MS = 30 * 60_000L
        private const val CLOCK_MOVED_MS = 60_000L
    }
}
