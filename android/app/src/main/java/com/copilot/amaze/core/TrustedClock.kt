package com.copilot.amaze.core

import java.util.SimpleTimeZone
import java.util.TimeZone
import kotlin.math.abs

/** Where a time of day comes from, worst first. */
enum class TimeSource(val key: String, val label: String) {
    /** The head unit shows a date from before this app version existed: its clock was reset. */
    UNSET("unset", "head unit, not set"),
    UNIT("unit", "head unit"),
    PHONE("phone", "phone"),
    GPS("gps", "GPS");

    companion object {
        fun of(key: String?): TimeSource? = values().firstOrNull { it.key == key }
    }
}

/**
 * The time of day from the best source at hand: GPS, else the paired phone, else the head
 * unit's own clock. GPS and phone times are kept as a distance from [elapsed], which only moves
 * forward, so nothing here jumps when somebody sets the head unit's clock. Thread-safe.
 */
class TrustedClock(private val elapsed: () -> Long, private val unit: () -> Long) {

    data class Reading(val wall: Long, val source: TimeSource) {
        /** False when all there is, is a head unit whose clock was reset. */
        val known: Boolean get() = source != TimeSource.UNSET
    }

    /** Wall time less [elapsed]. */
    @Volatile private var gps: Long? = null
    @Volatile private var phone: Long? = null
    private var candidate = 0L
    private var agreeing = 0

    fun now(): Long = read().wall

    fun read(): Reading {
        val e = elapsed()
        val u = unit()
        val g = gps
        val p = phone
        return when {
            // Two against one: some GPS chips report a wrong date.
            g != null && p != null && abs(g - p) > APART_MS && abs(p + e - u) <= APART_MS -> Reading(p + e, TimeSource.PHONE)
            g != null -> Reading(g + e, TimeSource.GPS)
            p != null -> Reading(p + e, TimeSource.PHONE)
            else -> Reading(u, if (u >= FLOOR) TimeSource.UNIT else TimeSource.UNSET)
        }
    }

    /** How far the head unit's own clock is ahead (minus: behind). */
    fun unitAhead(): Long = unit() - now()

    /** A satellite fix: [time] is its UTC time and [at] the [elapsed] time it was taken. */
    @Synchronized fun onGps(time: Long, at: Long) {
        val t = satelliteTime(time) ?: return
        val e = elapsed()
        val d = t - if (e - at in 0..10_000) at else e
        val known = gps
        if (known != null && abs(d - known) <= NOISE_MS) {
            agreeing = 0
            return
        }
        // Something new must repeat itself before it counts.
        if (agreeing > 0 && abs(d - candidate) <= NOISE_MS) agreeing++
        else {
            candidate = d
            agreeing = 1
        }
        if (agreeing >= FIXES) {
            gps = d
            agreeing = 0
        }
    }

    /** The paired phone just said it is [wall]. */
    fun onPhone(wall: Long) {
        if (wall in FLOOR..FLOOR + YEARS_10) phone = wall - elapsed()
    }

    /** GPS weeks start again every 1024 weeks; an old chip then reports a date 19.6 years back. */
    private fun satelliteTime(raw: Long): Long? {
        if (raw < GPS_START) return null
        var t = raw
        if (t < FLOOR) {
            if (abs(t - unit()) < 60_000) return null       // the head unit's own reset clock, not a satellite's
            while (t < FLOOR) t += WEEKS_1024
        }
        return t.takeIf { it <= FLOOR + YEARS_10 }
    }

    /** For Diagnostics and the report, such as "GPS · head unit 3 min behind". */
    fun describe(): String {
        val r = read()
        if (r.source < TimeSource.PHONE) return r.source.label
        val d = unit() - r.wall
        return "${r.source.label} · head unit " + if (abs(d) <= NOISE_MS) "agrees" else "${span(abs(d))} ${if (d > 0) "ahead" else "behind"}"
    }

    companion object {
        /** 1 December 2026: this version of the app did not exist before. */
        const val FLOOR = 1_796_083_200_000L
        private const val YEARS_10 = 3_652L * 86_400_000
        private const val GPS_START = 315_964_800_000L       // 6 January 1980
        private const val WEEKS_1024 = 1024L * 7 * 86_400_000
        private const val NOISE_MS = 2_000L
        private const val APART_MS = 120_000L
        private const val FIXES = 3

        fun span(ms: Long): String {
            val min = ms / 60_000
            val days = min / 1440
            return when {
                min < 2 -> "${ms / 1000} s"
                min < 120 -> "$min min"
                days < 2 -> "${min / 60} h ${min % 60} min"
                days < 730 -> "$days days"
                else -> "${days / 365} years"
            }
        }

        /**
         * The time zone to show times in. The phone's, once it told us. Else, if the head unit's
         * clock is off by whole quarter hours, somebody set the right time in the wrong zone:
         * then times are shown as the head unit's own clock shows them.
         */
        fun zone(unitZone: TimeZone, phoneZone: String?, unitAhead: Long, now: Long): TimeZone {
            if (phoneZone != null) {
                val z = TimeZone.getTimeZone(phoneZone)
                if (z.id == phoneZone) return z                 // an unknown name gives GMT
            }
            val quarters = Math.round(unitAhead / 900_000.0)
            if (quarters == 0L || abs(quarters) > 14 * 4 || abs(unitAhead - quarters * 900_000) > 180_000) return unitZone
            return SimpleTimeZone(unitZone.getOffset(now) + (quarters * 900_000).toInt(), "head unit's clock")
        }
    }
}
