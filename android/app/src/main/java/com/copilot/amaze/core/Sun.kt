package com.copilot.amaze.core

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/** Sunrise/sunset (NOAA simplified, ±2 min) to pick the night palette. Pure. */
object Sun {
    /** True between sunset and sunrise at this place and moment (UTC millis). */
    fun isNight(lat: Double, lon: Double, utcMs: Long): Boolean {
        val days = utcMs / 86_400_000.0 + 2440587.5 - 2451545.0        // days since J2000
        val n = kotlin.math.floor(days + 0.0008)
        val jStar = n - lon / 360.0
        val m = Math.toRadians((357.5291 + 0.98560028 * jStar) % 360.0)
        val c = 1.9148 * sin(m) + 0.0200 * sin(2 * m) + 0.0003 * sin(3 * m)
        val lambda = Math.toRadians((Math.toDegrees(m) + c + 180.0 + 102.9372) % 360.0)
        val jTransit = 2451545.0 + jStar + 0.0053 * sin(m) - 0.0069 * sin(2 * lambda)
        val decl = asin(sin(lambda) * sin(Math.toRadians(23.44)))
        val phi = Math.toRadians(lat)
        val cosH = (sin(Math.toRadians(-0.833)) - sin(phi) * sin(decl)) / (cos(phi) * cos(decl))
        if (cosH <= -1.0) return false   // midnight sun
        if (cosH >= 1.0) return true     // polar night
        val h = Math.toDegrees(acos(cosH))
        val rise = jTransit - h / 360.0
        val set = jTransit + h / 360.0
        val jNow = utcMs / 86_400_000.0 + 2440587.5
        // Compare within the same solar day; handle the day boundary by shifting ±1 day.
        for (shift in -1..1) {
            if (jNow >= rise + shift && jNow <= set + shift) return false
        }
        return true
    }
}
