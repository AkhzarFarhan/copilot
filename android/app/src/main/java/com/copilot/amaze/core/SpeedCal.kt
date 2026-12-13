package com.copilot.amaze.core

import kotlin.math.abs

/**
 * Speed calibration helper (plan 9.7): compares GPS speed with raw OBD speed.
 * Ready when GPS accuracy <= 10 m, both speeds are 40-90 km/h and each stays
 * within ±1 km/h of its own average for 10 s. Ratio = GPS ÷ OBD, clamped 0.8-1.2.
 */
class SpeedCal {
    data class Reading(
        val gps: Double?,
        val obd: Double?,
        val ratio: Double?,
        val steadySeconds: Double,
        val ready: Boolean,
        val hint: String
    )

    private data class S(val t: Long, val gps: Double, val obd: Double)

    private val window = ArrayDeque<S>()

    fun sample(now: Long, gps: Double?, accuracy: Double?, obd: Double?): Reading {
        val hint = when {
            gps == null -> "Waiting for GPS"
            accuracy == null || accuracy > 10.0 -> "GPS not precise enough"
            obd == null -> "Waiting for OBD speed"
            gps !in 40.0..90.0 || obd !in 40.0..90.0 -> "Hold 40-90 km/h"
            else -> null
        }
        if (hint != null || gps == null || obd == null) {
            window.clear()
            return Reading(gps, obd, null, 0.0, false, hint ?: "")
        }
        window.addLast(S(now, gps, obd))
        while (window.isNotEmpty() && now - window.first().t > 12_000) window.removeFirst()
        val g = window.map { it.gps }.average()
        val o = window.map { it.obd }.average()
        val steady = window.all { abs(it.gps - g) <= 1.0 && abs(it.obd - o) <= 1.0 }
        if (!steady) {
            // Restart the window from the latest sample.
            val keep = window.last()
            window.clear()
            window.addLast(keep)
        }
        val span = (window.last().t - window.first().t) / 1000.0
        val ratio = (window.map { it.gps }.average() / window.map { it.obd }.average()).coerceIn(0.8, 1.2)
        val ready = span >= 10.0
        return Reading(gps, obd, ratio, span, ready, if (ready) "Steady — ready" else "Hold steady")
    }
}
