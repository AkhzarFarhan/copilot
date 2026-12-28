package com.copilot.amaze.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Speed-breaker / pothole memory (plan 10.5). Pure Kotlin, one thread only.
 *
 * Points live in a spatial hash of 0.0005° cells (~55 m). Distances use a
 * local flat-earth projection, accurate to well under a metre at these ranges.
 */
class RoadMemory(private val cap: Int = 20_000) {

    class Point(
        var lat: Double,
        var lon: Double,
        var heading: Double?,
        var type: String,
        var hits: Int,
        var passes: Int,
        var maxPeakG: Double,
        var scrape: Boolean,
        var minHitSpeed: Double?,
        var lastSeenWall: Long,
        /** Marked by the driver: always warned of, and only the driver forgets it. */
        var manual: Boolean = false
    ) {
        internal var lastPassMs = Long.MIN_VALUE / 4
        internal var lastWarnMs = Long.MIN_VALUE / 4
        val confidence: Double get() = if (manual) 1.0 else hits.toDouble() / maxOf(passes, hits, 1)
    }

    data class Warning(val point: Point, val distanceM: Double, val etaS: Double)

    private val grid = HashMap<Long, MutableList<Point>>()
    var size = 0
        private set
    var dirty = false
        private set

    fun all(): List<Point> = grid.values.flatten()

    fun counts(): Map<String, Int> = all().groupingBy { it.type }.eachCount()

    /** Records a detected feature at a GPS position. Returns the point it was merged into. */
    fun addHit(
        lat: Double, lon: Double, heading: Double?, type: String,
        peakG: Double?, speedKmh: Double?, scrape: Boolean, now: Long, wall: Long
    ): Point {
        var best: Point? = null
        var bestD = Double.MAX_VALUE
        forNear(lat, lon, 1) { p ->
            if (p.type != type) return@forNear
            val d = distance(lat, lon, p.lat, p.lon)
            if (d <= MERGE_M && headingDiff(p.heading, heading) < 30.0 && d < bestD) {
                best = p
                bestD = d
            }
        }
        val p = best
        dirty = true
        if (p == null) {
            val np = Point(lat, lon, heading, type, 1, 1, peakG ?: 0.0, scrape, speedKmh, wall)
            np.lastPassMs = now
            insert(np)
            trim()
            return np
        }
        val oldKey = cell(p.lat, p.lon)
        val n = p.hits + 1
        p.lat = (p.lat * p.hits + lat) / n
        p.lon = (p.lon * p.hits + lon) / n
        if (heading != null) p.heading = heading
        p.hits = n
        if (now - p.lastPassMs >= PASS_GAP_MS) p.passes++
        p.passes = maxOf(p.passes, p.hits)
        p.lastPassMs = now
        p.maxPeakG = maxOf(p.maxPeakG, peakG ?: 0.0)
        p.scrape = p.scrape || scrape
        if (speedKmh != null) p.minHitSpeed = minOf(p.minHitSpeed ?: speedKmh, speedKmh)
        p.lastSeenWall = wall
        val newKey = cell(p.lat, p.lon)
        if (newKey != oldKey) {
            grid[oldKey]?.remove(p)
            grid.getOrPut(newKey) { ArrayList(2) }.add(p)
        }
        return p
    }

    /**
     * The driver says there is a breaker here. A point the car just felt ([felt]) or knows within
     * [MARK_M] becomes that breaker, because its place is better than that of a tap; else a new one.
     */
    fun mark(lat: Double, lon: Double, heading: Double?, felt: Point?, now: Long, wall: Long): Point {
        var best: Point? = felt?.takeIf { grid[cell(it.lat, it.lon)]?.contains(it) == true }
        var bestD = MARK_M
        if (best == null) forNear(lat, lon, 1) { p ->
            val d = distance(lat, lon, p.lat, p.lon)
            if (d <= bestD && headingDiff(p.heading, heading) < 30.0) {
                best = p
                bestD = d
            }
        }
        val p = best ?: Point(lat, lon, heading, "BREAKER", 1, 1, 0.0, false, null, wall).also { insert(it) }
        p.type = "BREAKER"
        p.manual = true
        p.lastPassMs = now
        p.lastWarnMs = now          // no warning about the breaker under the car
        p.lastSeenWall = wall
        dirty = true
        trim()
        return p
    }

    /**
     * Call on every GPS fix: counts passes over known points and returns a
     * warning for the nearest confident point ahead (at most once per point
     * every 2 minutes), or null.
     */
    fun onFix(lat: Double, lon: Double, heading: Double?, speedKmh: Double?, now: Long, wall: Long): Warning? {
        if (speedKmh != null && speedKmh >= 10.0 && heading != null) {
            val forgotten = ArrayList<Point>()
            forNear(lat, lon, 1) { p ->
                if (distance(lat, lon, p.lat, p.lon) <= PASS_M &&
                    headingDiff(p.heading, heading) < 30.0 &&
                    now - p.lastPassMs >= PASS_GAP_MS
                ) {
                    p.passes++
                    p.lastPassMs = now
                    p.lastSeenWall = wall
                    dirty = true
                    if (p.passes >= 5 && p.confidence < 0.2) forgotten += p
                }
            }
            forgotten.forEach { remove(it) }
        }
        if (heading == null || speedKmh == null) return null
        var best: Warning? = null
        forNear(lat, lon, 3) { p ->
            if (!p.manual && (p.hits < 2 || p.confidence < 0.5)) return@forNear
            if (now - p.lastWarnMs < WARN_GAP_MS) return@forNear
            if (headingDiff(p.heading, heading) > 30.0) return@forNear
            if (speedKmh <= if (p.manual) 15.0 else maxOf(15.0, p.minHitSpeed ?: 15.0)) return@forNear
            val (along, cross) = alongCross(lat, lon, heading, p.lat, p.lon)
            if (along <= 0 || along > LOOK_M || abs(cross) > 12.0) return@forNear
            val eta = along / (speedKmh / 3.6)
            if (eta > WARN_ETA_S) return@forNear
            if (best == null || along < best!!.distanceM) best = Warning(p, along, eta)
        }
        best?.point?.lastWarnMs = now
        return best
    }

    /** Distance still ahead of the car to [p] along its heading (negative once passed). */
    fun alongTo(p: Point, lat: Double, lon: Double, heading: Double): Double =
        alongCross(lat, lon, heading, p.lat, p.lon).first

    fun nearest(lat: Double, lon: Double, n: Int): List<Pair<Point, Double>> =
        all().map { it to distance(lat, lon, it.lat, it.lon) }.sortedBy { it.second }.take(n)

    fun forgetNearest(lat: Double, lon: Double): Point? {
        val p = nearest(lat, lon, 1).firstOrNull()?.first ?: return null
        remove(p)
        return p
    }

    fun clear() {
        grid.clear()
        size = 0
        dirty = true
    }

    fun toCsv(): String {
        dirty = false
        val sb = StringBuilder()
        for (p in all()) {
            sb.append(fmt(p.lat)).append(',').append(fmt(p.lon)).append(',')
                .append(p.heading?.let { "%.1f".format(java.util.Locale.US, it) } ?: "").append(',')
                .append(p.type).append(',').append(p.hits).append(',').append(p.passes).append(',')
                .append("%.3f".format(java.util.Locale.US, p.maxPeakG)).append(',')
                .append(if (p.scrape) 1 else 0).append(',')
                .append(p.minHitSpeed?.let { "%.1f".format(java.util.Locale.US, it) } ?: "").append(',')
                .append(p.lastSeenWall).append(if (p.manual) ",1" else "").append('\n')
        }
        return sb.toString()
    }

    fun loadCsv(text: String) {
        grid.clear()
        size = 0
        for (line in text.lineSequence()) {
            val f = line.split(',')
            if (f.size < 10) continue
            val lat = f[0].toDoubleOrNull() ?: continue
            val lon = f[1].toDoubleOrNull() ?: continue
            insert(
                Point(
                    lat, lon, f[2].toDoubleOrNull(), f[3].ifBlank { "BUMP" },
                    f[4].toIntOrNull() ?: 1, f[5].toIntOrNull() ?: 1, f[6].toDoubleOrNull() ?: 0.0,
                    f[7] == "1" || f[7] == "true", f[8].toDoubleOrNull(), f[9].toLongOrNull() ?: 0L,
                    f.getOrNull(10) == "1"
                )
            )
        }
        dirty = false
    }

    private fun insert(p: Point) {
        grid.getOrPut(cell(p.lat, p.lon)) { ArrayList(2) }.add(p)
        size++
    }

    private fun remove(p: Point) {
        val key = cell(p.lat, p.lon)
        if (grid[key]?.remove(p) == true) {
            size--
            if (grid[key]!!.isEmpty()) grid.remove(key)
            dirty = true
        }
    }

    private fun trim() {
        if (size <= cap) return
        all().sortedWith(compareBy<Point> { it.manual }.thenBy { it.confidence }.thenBy { it.lastSeenWall })
            .take(size - cap)
            .forEach { remove(it) }
    }

    private inline fun forNear(lat: Double, lon: Double, r: Int, fn: (Point) -> Unit) {
        val cy = floor(lat / CELL).toLong()
        val cx = floor(lon / CELL).toLong()
        for (dy in -r..r) for (dx in -r..r) {
            val list = grid[key(cy + dy, cx + dx)] ?: continue
            for (i in list.indices.reversed()) fn(list[i])
        }
    }

    companion object {
        const val CELL = 0.0005
        const val MERGE_M = 15.0
        const val PASS_M = 10.0
        const val MARK_M = 25.0
        const val LOOK_M = 150.0
        const val WARN_ETA_S = 6.0
        const val PASS_GAP_MS = 60_000L
        const val WARN_GAP_MS = 120_000L

        private fun key(cy: Long, cx: Long): Long = (cy shl 32) xor (cx and 0xFFFFFFFFL)

        fun cell(lat: Double, lon: Double): Long = key(floor(lat / CELL).toLong(), floor(lon / CELL).toLong())

        private fun fmt(v: Double) = "%.6f".format(java.util.Locale.US, v)

        /** Metres between two points (flat-earth, fine below a few km). */
        fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dy = (lat2 - lat1) * 110_540.0
            val dx = (lon2 - lon1) * 111_320.0 * cos(Math.toRadians((lat1 + lat2) / 2))
            return sqrt(dx * dx + dy * dy)
        }

        /** Along-track and cross-track metres of a target relative to a position and heading. */
        fun alongCross(lat: Double, lon: Double, heading: Double, tLat: Double, tLon: Double): Pair<Double, Double> {
            val dy = (tLat - lat) * 110_540.0
            val dx = (tLon - lon) * 111_320.0 * cos(Math.toRadians((lat + tLat) / 2))
            val h = Math.toRadians(heading)
            val ux = kotlin.math.sin(h)   // heading 0 = north (+y), 90 = east (+x)
            val uy = cos(h)
            val along = dx * ux + dy * uy
            val cross = dx * uy - dy * ux
            return along to cross
        }

        fun headingDiff(a: Double?, b: Double?): Double {
            if (a == null || b == null) return 0.0
            val d = abs(a - b) % 360.0
            return if (d > 180) 360 - d else d
        }
    }
}
