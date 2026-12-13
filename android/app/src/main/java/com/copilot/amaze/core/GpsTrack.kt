package com.copilot.amaze.core

/** One GPS fix, stamped with the ESP32 clock (PROTOCOL 1). */
data class Fix(
    val espT: Long,
    val lat: Double,
    val lon: Double,
    val speedKmh: Double?,
    val bearing: Double?,
    val accuracyM: Double?
)

/** The last 120 fixes, used to geotag road features by their `t_hit`. One thread only. */
class GpsTrack(private val capacity: Int = 120) {
    private val ring = ArrayDeque<Fix>()

    fun add(f: Fix) {
        if (ring.isNotEmpty() && f.espT < ring.last().espT - 5_000) ring.clear()   // ESP32 rebooted
        ring.addLast(f)
        while (ring.size > capacity) ring.removeFirst()
    }

    fun clear() = ring.clear()

    fun latestEspT(): Long? = ring.lastOrNull()?.espT

    /**
     * Position at ESP32 time [t]: interpolated between the fixes around it.
     * Null when no fix lies within 2 s on either side or accuracy is worse than 20 m.
     */
    fun at(t: Long): Fix? {
        if (ring.isEmpty()) return null
        var before: Fix? = null
        var after: Fix? = null
        for (f in ring) {
            if (f.espT <= t) before = f
            if (f.espT >= t && after == null) after = f
        }
        val b = before
        val a = after
        val chosen: Fix = when {
            b != null && a != null && a.espT != b.espT -> {
                if (t - b.espT > 2_000 || a.espT - t > 2_000) return null
                val k = (t - b.espT).toDouble() / (a.espT - b.espT)
                Fix(t, b.lat + (a.lat - b.lat) * k, b.lon + (a.lon - b.lon) * k,
                    a.speedKmh ?: b.speedKmh, a.bearing ?: b.bearing,
                    maxOf(a.accuracyM ?: 99.0, b.accuracyM ?: 99.0))
            }
            b != null && t - b.espT <= 2_000 -> b
            a != null && a.espT - t <= 2_000 -> a
            else -> return null
        }
        if ((chosen.accuracyM ?: 99.0) > 20.0) return null
        return chosen
    }
}
