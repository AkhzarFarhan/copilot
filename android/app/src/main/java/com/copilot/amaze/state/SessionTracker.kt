package com.copilot.amaze.state

import org.json.JSONObject

/**
 * One drive ("session") as seen from the ESP32 trip counters. Base values are the
 * counters when the session started; last values are the latest T row.
 */
data class SessionProgress(
    val startWallMs: Long,
    var lastWallMs: Long,
    val baseKm: Double,
    val baseLitres: Double,
    val baseIdleS: Double,
    val baseCutKm: Double,
    val baseCost: Double,
    var lastKm: Double,
    var lastLitres: Double,
    var lastIdleS: Double,
    var lastCutKm: Double,
    var lastCost: Double,
    var clutchKj: Double = 0.0,
    var maxCoolant: Double? = null,
    var p1: Int = 0,
    var p2: Int = 0,
    var p3: Int = 0
) {
    fun toJson(): String = JSONObject()
        .put("start", startWallMs).put("lastWall", lastWallMs)
        .put("bKm", baseKm).put("bL", baseLitres).put("bIdle", baseIdleS).put("bCut", baseCutKm).put("bCost", baseCost)
        .put("km", lastKm).put("l", lastLitres).put("idle", lastIdleS).put("cut", lastCutKm).put("cost", lastCost)
        .put("clutch", clutchKj).put("maxEct", maxCoolant ?: JSONObject.NULL)
        .put("p1", p1).put("p2", p2).put("p3", p3)
        .toString()

    companion object {
        fun fromJson(text: String?): SessionProgress? {
            if (text.isNullOrBlank()) return null
            return try {
                val o = JSONObject(text)
                SessionProgress(
                    startWallMs = o.getLong("start"), lastWallMs = o.getLong("lastWall"),
                    baseKm = o.getDouble("bKm"), baseLitres = o.getDouble("bL"), baseIdleS = o.getDouble("bIdle"),
                    baseCutKm = o.optDouble("bCut", 0.0), baseCost = o.optDouble("bCost", 0.0),
                    lastKm = o.getDouble("km"), lastLitres = o.getDouble("l"), lastIdleS = o.getDouble("idle"),
                    lastCutKm = o.optDouble("cut", 0.0), lastCost = o.optDouble("cost", 0.0),
                    clutchKj = o.optDouble("clutch", 0.0),
                    maxCoolant = if (o.isNull("maxEct")) null else o.optDouble("maxEct"),
                    p1 = o.optInt("p1"), p2 = o.optInt("p2"), p3 = o.optInt("p3")
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** What a finished drive adds to the trip history, fuel ledger and today's idle total. */
data class FinishedSession(
    val progress: SessionProgress,
    val km: Double,
    val litres: Double,
    val idleSeconds: Double,
    val costRupees: Double,
    val fuelCutPercent: Double,
    val durationSec: Double
) {
    val avgKmPerLitre: Double? get() = if (litres > 0.0) km / litres else null
}

/** Where the in-progress drive is kept so a killed app or power cut loses at most 30 s. */
interface SessionPersistence {
    fun loadProgress(): String?
    fun saveProgress(json: String?)
}

/**
 * Pure session state machine (spec §10.1, §10.3), driven by the service's worker thread.
 *
 * - A session starts at the first T row with trip counters.
 * - It ends when no serial line at all has arrived for 30 s, when USB closes
 *   ([endNow]), or when the firmware's trip counters go backwards (a new key cycle).
 * - Progress is saved every 30 s. After a restart the saved drive is resumed if the
 *   firmware counters carried on, or finished with its last saved values if they reset.
 */
class SessionTracker(
    private val persistence: SessionPersistence?,
    createdAtMs: Long,
    private val onFinished: (FinishedSession) -> Unit
) {
    companion object {
        const val END_AFTER_SILENCE_MS = 30_000L
        const val PERSIST_EVERY_MS = 30_000L
        /** A saved drive with no matching telemetry this long after start-up is finished as is. */
        const val RESTORE_WAIT_MS = 60_000L
        /** A saved drive older than this is never resumed, even if counters look continuous. */
        const val RESUME_MAX_GAP_MS = 30L * 60_000L
    }

    var current: SessionProgress? = null
        private set
    private var restored: SessionProgress? = SessionProgress.fromJson(persistence?.loadProgress())
    private val createdMs = createdAtMs
    private var lastLineMs = 0L
    private var lastPersistMs = 0L
    private var pendingP1 = 0
    private var pendingP2 = 0
    private var pendingP3 = 0

    val hasRestoredSession: Boolean get() = restored != null

    /** Idle seconds the current drive started from, so today's idle can add only this drive's part. */
    val baseIdleSeconds: Double? get() = current?.baseIdleS

    fun noteLine(nowMs: Long) { lastLineMs = nowMs }

    fun onTelemetry(
        tripKm: Double?, tripLitres: Double?, idleSeconds: Double?, cutKm: Double?, costRupees: Double?,
        clutchKj: Double?, coolant: Double?, nowMs: Long, wallMs: Long
    ) {
        if (tripKm == null && tripLitres == null && idleSeconds == null) return
        lastLineMs = maxOf(lastLineMs, nowMs)
        val prev = current ?: restored
        val km = tripKm ?: prev?.lastKm ?: 0.0
        val litres = tripLitres ?: prev?.lastLitres ?: 0.0
        val idle = idleSeconds ?: prev?.lastIdleS ?: 0.0
        val cut = cutKm ?: prev?.lastCutKm ?: 0.0
        val cost = costRupees ?: prev?.lastCost ?: 0.0

        restored?.let { saved ->
            restored = null
            val continues = km + 0.01 >= saved.lastKm && litres + 0.001 >= saved.lastLitres &&
                idle + 1.0 >= saved.lastIdleS && wallMs - saved.lastWallMs in 0..RESUME_MAX_GAP_MS
            if (continues) current = saved else finish(saved)
        }

        current?.let { cur ->
            val wentBack = km < cur.lastKm - 0.05 || litres < cur.lastLitres - 0.01 || idle < cur.lastIdleS - 5.0
            if (wentBack) finish(cur)
        }

        val cur = current ?: SessionProgress(
            startWallMs = wallMs, lastWallMs = wallMs,
            baseKm = km, baseLitres = litres, baseIdleS = idle, baseCutKm = cut, baseCost = cost,
            lastKm = km, lastLitres = litres, lastIdleS = idle, lastCutKm = cut, lastCost = cost
        ).also {
            current = it
            persist(nowMs)
        }
        // Alerts that came before the first T row (e.g. a DTC at boot) belong to this drive.
        cur.p1 += pendingP1; cur.p2 += pendingP2; cur.p3 += pendingP3
        pendingP1 = 0; pendingP2 = 0; pendingP3 = 0
        cur.lastWallMs = wallMs
        cur.lastKm = km
        cur.lastLitres = litres
        cur.lastIdleS = idle
        cur.lastCutKm = cut
        cur.lastCost = cost
        clutchKj?.let { cur.clutchKj = it }
        coolant?.let { c -> if (cur.maxCoolant == null || c > (cur.maxCoolant ?: c)) cur.maxCoolant = c }
        if (nowMs - lastPersistMs >= PERSIST_EVERY_MS) persist(nowMs)
    }

    fun onAlert(priority: Int) {
        val cur = current
        when {
            cur == null -> when (priority) { 1 -> pendingP1++; 2 -> pendingP2++; else -> pendingP3++ }
            priority == 1 -> cur.p1++
            priority == 2 -> cur.p2++
            else -> cur.p3++
        }
    }

    fun tick(nowMs: Long) {
        restored?.let { saved ->
            if (nowMs - createdMs >= RESTORE_WAIT_MS) {
                restored = null
                finish(saved)
            }
        }
        val cur = current ?: return
        if (lastLineMs > 0 && nowMs - lastLineMs >= END_AFTER_SILENCE_MS) {
            finish(cur)
        } else if (nowMs - lastPersistMs >= PERSIST_EVERY_MS) {
            persist(nowMs)
        }
    }

    /** USB detached/closed or service stopping: end the drive now. */
    fun endNow() {
        current?.let { finish(it) }
    }

    /** Save without ending (service shutting down while the drive may continue). */
    fun persistNow(nowMs: Long) = persist(nowMs)

    private fun persist(nowMs: Long) {
        lastPersistMs = nowMs
        val saving = current ?: restored
        persistence?.saveProgress(saving?.toJson())
    }

    private fun finish(p: SessionProgress) {
        if (current === p) current = null
        val km = (p.lastKm - p.baseKm).coerceAtLeast(0.0)
        val litres = (p.lastLitres - p.baseLitres).coerceAtLeast(0.0)
        val idle = (p.lastIdleS - p.baseIdleS).coerceAtLeast(0.0)
        val cost = (p.lastCost - p.baseCost).coerceAtLeast(0.0)
        val cutKm = (p.lastCutKm - p.baseCutKm).coerceAtLeast(0.0)
        val cutPct = if (km > 0.0) (cutKm / km * 100.0).coerceIn(0.0, 100.0) else 0.0
        val duration = ((p.lastWallMs - p.startWallMs) / 1000.0).coerceAtLeast(0.0)
        persistence?.saveProgress((current ?: restored)?.toJson())
        if (km == 0.0 && litres == 0.0 && idle == 0.0) return // nothing happened, no row
        onFinished(FinishedSession(p, km, litres, idle, cost, cutPct, duration))
    }
}
