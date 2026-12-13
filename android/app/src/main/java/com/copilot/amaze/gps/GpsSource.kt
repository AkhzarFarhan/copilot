package com.copilot.amaze.gps

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.HandlerThread

/** GPS at 1 Hz on its own thread (plan 8.2). No Play Services. */
class GpsSource(private val context: Context, private val onFix: (Location) -> Unit) {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val thread = HandlerThread("gps").apply { start() }
    private var listening = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    fun permitted(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Starts if allowed and not already running. Safe to call repeatedly. */
    @Synchronized fun ensureStarted() {
        if (listening || !permitted()) return
        try {
            if (!lm.allProviders.contains(LocationManager.GPS_PROVIDER)) return
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, thread.looper)
            listening = true
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    @Synchronized fun stop() {
        if (!listening) return
        try { lm.removeUpdates(listener) } catch (_: Exception) { }
        listening = false
    }

    fun release() {
        stop()
        thread.quitSafely()
    }
}
