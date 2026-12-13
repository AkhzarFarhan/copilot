package com.copilot.amaze.state

import com.copilot.amaze.data.AppStateStore

data class RoadHit(
    val type: String,
    val tHitMs: Long,
    val peakG: Double?,
    val speedKmh: Double?,
    val scrape: Boolean
)

data class RoadPoint(
    var lat: Double,
    var lon: Double,
    var headingDeg: Double?,
    val type: String,
    var hits: Int = 0,
    var passes: Int = 0,
    var maxPeakG: Double = 0.0,
    var scrape: Boolean = false,
    var minHitSpeedKmh: Double? = null,
    var lastSeenMs: Long = 0,
    var lastPassCountedMs: Long = 0,
    var lastWarnedMs: Long = 0
) {
    val confidence: Double get() = hits.toDouble() / maxOf(passes, hits, 1).toDouble()
}

data class RoadWarning(val point: RoadPoint, val distanceM: Double, val etaSeconds: Double)

/** Pure accumulators and geo helpers used by the service; persistence is delegated. */
class AppSideState(
    private val store: AppStateStore?,
    private val dayKey: () -> String = { java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date()) }
) {
    var currentStopLitres: Double = store?.currentStopLitres ?: 0.0
        private set
    var currentStopStartedMs: Long = store?.currentStopMs ?: 0L
        private set
    var currentStopCostRupees: Double = store?.currentStopCost ?: 0.0
        private set
    var todayIdleSecondsFinished: Double = store?.todayIdleSeconds ?: 0.0
        private set
    var todayIdleCostRupees: Double = store?.todayIdleCost ?: 0.0
        private set

    /** Idle seconds the current drive started from (set by the service from the session tracker). */
    @Volatile var sessionIdleBaseSeconds: Double? = null

    private var currentDay: String = dayKey()
    private var lastDayCheckMs: Long = 0
    private var lastStopPersistMs: Long = 0

    var luggingCount: Int = 0
    var harshAccelCount: Int = 0
    var harshBrakeCount: Int = 0
    var maxCoolantCelsius: Double? = null

    private var harshAccelSince: Long? = null
    private var harshBrakeSince: Long? = null
    private var lastSnapshot: Snapshot? = null
    private var lastSnapshotMs: Long = 0
    private val lastCounted = mutableMapOf<String, Long>()
    val roadPoints = mutableListOf<RoadPoint>()

    fun onSnapshot(snapshot: Snapshot, nowMs: Long) {
        val previous = lastSnapshot
        val dtSeconds = if (lastSnapshotMs > 0) ((nowMs - lastSnapshotMs) / 1000.0).coerceIn(0.0, 10.0) else 0.0
        val price = snapshot.price ?: previous?.price ?: 105.0
        val stopped = snapshot.speedCorrected == 0.0 && snapshot.rpm != null && (snapshot.rpm ?: 0.0) > 400.0
        checkDayRollover(nowMs)
        // A stop saved before a reboot carries an old clock value; restart it.
        if (currentStopStartedMs > nowMs) currentStopStartedMs = nowMs
        if (stopped) {
            if (currentStopStartedMs == 0L) {
                currentStopStartedMs = nowMs
                currentStopLitres = 0.0
                currentStopCostRupees = 0.0
                lastStopPersistMs = 0L
            }
            val litres = (snapshot.fuelLph ?: 0.0) * dtSeconds / 3600.0
            currentStopLitres += litres
            currentStopCostRupees += litres * price
            // Saved every 10 s, not on every update (keeps storage quiet while idling).
            if (nowMs - lastStopPersistMs >= 10_000L) {
                lastStopPersistMs = nowMs
                store?.saveCurrentStop(currentStopStartedMs, currentStopLitres, currentStopCostRupees)
            }
        } else if (previous != null && previous.speedCorrected == 0.0 && currentStopStartedMs != 0L) {
            todayIdleCostRupees += currentStopCostRupees
            store?.todayIdleCost = todayIdleCostRupees
            currentStopStartedMs = 0L
            currentStopLitres = 0.0
            currentStopCostRupees = 0.0
            store?.saveCurrentStop(0L, 0.0, 0.0)
        }
        countHarsh(snapshot, nowMs)
        snapshot.coolant?.let { value ->
            val current = maxCoolantCelsius
            if (current == null || value > current) maxCoolantCelsius = value
        }
        lastSnapshot = snapshot
        lastSnapshotMs = nowMs
    }

    private fun countHarsh(snapshot: Snapshot, nowMs: Long) {
        val vdot = snapshot.vdot
        if (vdot != null && vdot > 2.5) {
            if (harshAccelSince == null) harshAccelSince = nowMs
            if (nowMs - (harshAccelSince ?: nowMs) >= 500 && countOnce("accel", nowMs)) harshAccelCount++
        } else harshAccelSince = null
        if (vdot != null && vdot < -3.0) {
            if (harshBrakeSince == null) harshBrakeSince = nowMs
            if (nowMs - (harshBrakeSince ?: nowMs) >= 500 && countOnce("brake", nowMs)) harshBrakeCount++
        } else harshBrakeSince = null
    }

    fun onLugging(nowMs: Long) {
        if (countOnce("lugging", nowMs)) luggingCount++
    }

    /** Finished drives today plus the part of the current drive's idle counter since it started. */
    fun todayIdleSeconds(currentSessionIdleS: Double?): Double {
        val base = sessionIdleBaseSeconds
        val current = if (currentSessionIdleS == null || base == null) 0.0
        else (currentSessionIdleS - base).coerceAtLeast(0.0)
        return todayIdleSecondsFinished + current
    }

    /** A drive just ended: its idle seconds were added to the store, so re-read today's totals. */
    fun onSessionFinished(idleSeconds: Double) {
        todayIdleSecondsFinished += idleSeconds
        store?.let { todayIdleSecondsFinished = it.todayIdleSeconds }
        maxCoolantCelsius = null
    }

    /** Midnight while the head unit only slept: start today's idle totals from zero. */
    private fun checkDayRollover(nowMs: Long) {
        if (lastDayCheckMs != 0L && nowMs - lastDayCheckMs < 30_000L) return
        lastDayCheckMs = nowMs
        val today = dayKey()
        if (today != currentDay) {
            currentDay = today
            todayIdleSecondsFinished = 0.0
            todayIdleCostRupees = 0.0
        }
    }

    private fun countOnce(key: String, nowMs: Long): Boolean {
        val last = lastCounted[key] ?: Long.MIN_VALUE / 4
        if (nowMs - last < 1000L) return false
        lastCounted[key] = nowMs
        return true
    }

    fun addRoadHit(hit: RoadHit, lat: Double, lon: Double, headingDeg: Double?) {
        val existing = roadPoints.firstOrNull {
            it.type == hit.type &&
                distanceM(it.lat, it.lon, lat, lon) <= 15.0 &&
                headingDifference(it.headingDeg, headingDeg) <= 30.0
        }
        if (existing == null) {
            roadPoints += RoadPoint(
                lat = lat, lon = lon, headingDeg = headingDeg, type = hit.type,
                hits = 1, passes = 1, maxPeakG = hit.peakG ?: 0.0,
                scrape = hit.scrape, minHitSpeedKmh = hit.speedKmh, lastSeenMs = hit.tHitMs
            )
        } else {
            val total = existing.hits + 1
            existing.lat = (existing.lat * existing.hits + lat) / total
            existing.lon = (existing.lon * existing.hits + lon) / total
            existing.headingDeg = headingDeg ?: existing.headingDeg
            existing.hits = total
            existing.passes = maxOf(existing.passes, total)
            existing.maxPeakG = maxOf(existing.maxPeakG, hit.peakG ?: 0.0)
            existing.scrape = existing.scrape || hit.scrape
            existing.minHitSpeedKmh = listOfNotNull(existing.minHitSpeedKmh, hit.speedKmh).minOrNull()
            existing.lastSeenMs = hit.tHitMs
        }
        pruneRoadPoints()
    }

    fun updatePasses(lat: Double, lon: Double, headingDeg: Double?, speedKmh: Double?, nowMs: Long) {
        if (headingDeg == null || speedKmh == null || speedKmh < 10.0) return
        for (point in roadPoints) {
            if (distanceM(lat, lon, point.lat, point.lon) <= 10.0 &&
                headingDifference(point.headingDeg, headingDeg) <= 30.0 &&
                nowMs - point.lastPassCountedMs >= 60_000L
            ) {
                point.passes++
                point.lastPassCountedMs = nowMs
                point.lastSeenMs = nowMs
            }
        }
        pruneRoadPoints()
    }

    fun warningAhead(lat: Double, lon: Double, headingDeg: Double?, speedKmh: Double?, nowMs: Long): RoadWarning? {
        if (headingDeg == null || speedKmh == null || speedKmh <= 0.0) return null
        var best: RoadWarning? = null
        for (point in roadPoints) {
            if (point.hits < 2 || point.confidence < 0.5) continue
            if (nowMs - point.lastWarnedMs < 120_000L) continue
            val distance = distanceM(lat, lon, point.lat, point.lon)
            if (distance > 150.0) continue
            if (headingDifference(bearingDeg(lat, lon, point.lat, point.lon), headingDeg) > 30.0) continue
            if (kotlin.math.abs(lateralOffsetM(lat, lon, headingDeg, point.lat, point.lon)) > 12.0) continue
            if (speedKmh <= maxOf(15.0, point.minHitSpeedKmh ?: 15.0)) continue
            val eta = distance / (speedKmh / 3.6)
            if (eta > 6.0) continue
            if (best == null || distance < best.distanceM) best = RoadWarning(point, distance, eta)
        }
        best?.point?.lastWarnedMs = nowMs
        return best
    }

    fun forgetNearest(lat: Double, lon: Double): RoadPoint? {
        val nearest = roadPoints.minByOrNull { distanceM(lat, lon, it.lat, it.lon) } ?: return null
        roadPoints.remove(nearest)
        return nearest
    }

    fun deleteAllRoadPoints() { roadPoints.clear() }

    private fun pruneRoadPoints() {
        roadPoints.removeAll { it.confidence < 0.2 && it.passes >= 5 }
        while (roadPoints.size > 20_000) {
            val victim = roadPoints.minWithOrNull(
                compareBy<RoadPoint> { it.confidence }.thenBy { it.lastSeenMs }
            ) ?: break
            roadPoints.remove(victim)
        }
    }

    companion object {
        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val radius = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
                kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
                kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
            return 2 * radius * kotlin.math.asin(kotlin.math.sqrt(a))
        }

        fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val y = kotlin.math.sin(Math.toRadians(lon2 - lon1)) * kotlin.math.cos(Math.toRadians(lat2))
            val x = kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.sin(Math.toRadians(lat2)) -
                kotlin.math.sin(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
                kotlin.math.cos(Math.toRadians(lon2 - lon1))
            return (Math.toDegrees(kotlin.math.atan2(y, x)) + 360.0) % 360.0
        }

        fun headingDifference(a: Double?, b: Double?): Double {
            if (a == null || b == null) return 0.0
            var diff = kotlin.math.abs(a - b) % 360.0
            if (diff > 180.0) diff = 360.0 - diff
            return diff
        }

        fun lateralOffsetM(lat: Double, lon: Double, headingDeg: Double, targetLat: Double, targetLon: Double): Double {
            val bearing = Math.toRadians(bearingDeg(lat, lon, targetLat, targetLon))
            val heading = Math.toRadians(headingDeg)
            return distanceM(lat, lon, targetLat, targetLon) * kotlin.math.sin(bearing - heading)
        }
    }
}
