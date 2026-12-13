package com.copilot.amaze.gps

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.HandlerThread
import android.os.Looper
import java.util.ArrayDeque
import org.json.JSONObject

data class GpsPoint(
    val esp32Ms: Long,
    val lat: Double,
    val lon: Double,
    val speedKmh: Double?,
    val bearingDeg: Float?,
    val accuracyM: Float?
)

class GpsSource(
    private val context: Context,
    private val clock: GpsClock,
    private val onPoint: (GpsPoint, String) -> Unit = { _, _ -> }
) {
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val thread = HandlerThread("gps").apply { start() }
    private val ring = ArrayDeque<GpsPoint>()
    private var listener: LocationListener? = null

    fun ringSnapshot(): List<GpsPoint> = synchronized(ring) { ring.toList() }

    fun start() {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        stop()
        val newListener = object : LocationListener {
            override fun onLocationChanged(location: Location) { handle(location) }
            override fun onLocationChanged(locations: MutableList<Location>) { locations.forEach { handle(it) } }
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        listener = newListener
        runCatching {
            manager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1000L, 0f,
                newListener, thread.looper
            )
        }
    }

    fun stop() {
        listener?.let { runCatching { manager.removeUpdates(it) } }
        listener = null
    }

    fun release() {
        stop()
        thread.quitSafely()
    }

    private fun handle(location: Location) {
        val androidMs = location.elapsedRealtimeNanos / 1_000_000L
        val espMs = clock.toEsp32Time(androidMs) ?: return
        val speedKmh = if (location.hasSpeed()) location.speed * 3.6 else null
        val point = GpsPoint(
            esp32Ms = espMs,
            lat = location.latitude,
            lon = location.longitude,
            speedKmh = speedKmh,
            bearingDeg = if (location.hasBearing()) location.bearing else null,
            accuracyM = if (location.hasAccuracy()) location.accuracy else null
        )
        synchronized(ring) {
            ring.addLast(point)
            while (ring.size > 120) ring.removeFirst()
        }
        val line = JSONObject()
            .put("k", "G")
            .put("t", espMs)
            .put("lat", point.lat)
            .put("lon", point.lon)
            .apply {
                point.speedKmh?.let { put("gspd", it) }
                point.bearingDeg?.let { put("brg", it.toDouble()) }
                point.accuracyM?.let { put("acc", it.toDouble()) }
            }
            .toString()
        onPoint(point, line)
    }

    /**
     * Sample-drive replay: a recorded {"k":"G"} row goes into the same ring and
     * callback as a live fix. Its "t" is already on the ESP32 clock.
     */
    fun inject(line: String) {
        val obj = runCatching { JSONObject(line) }.getOrNull() ?: return
        if (!obj.has("lat") || !obj.has("lon")) return
        val point = GpsPoint(
            esp32Ms = obj.optLong("t", 0L),
            lat = obj.optDouble("lat"),
            lon = obj.optDouble("lon"),
            speedKmh = if (obj.has("gspd")) obj.optDouble("gspd") else null,
            bearingDeg = if (obj.has("brg")) obj.optDouble("brg").toFloat() else null,
            accuracyM = if (obj.has("acc")) obj.optDouble("acc").toFloat() else null
        )
        synchronized(ring) {
            ring.addLast(point)
            while (ring.size > 120) ring.removeFirst()
        }
        onPoint(point, line)
    }

    fun latest(): GpsPoint? = synchronized(ring) { ring.peekLast() }

    fun interpolatedAt(esp32Ms: Long): GpsPoint? {
        val points = synchronized(ring) { ring.toList() }
        if (points.isEmpty()) return null
        val before = points.lastOrNull { it.esp32Ms <= esp32Ms } ?: return null
        val after = points.firstOrNull { it.esp32Ms >= esp32Ms } ?: return before
        if (after.esp32Ms == before.esp32Ms) return before
        val fraction = (esp32Ms - before.esp32Ms).toDouble() / (after.esp32Ms - before.esp32Ms).toDouble()
        return before.copy(
            lat = before.lat + (after.lat - before.lat) * fraction,
            lon = before.lon + (after.lon - before.lon) * fraction,
            bearingDeg = before.bearingDeg
        )
    }
}
