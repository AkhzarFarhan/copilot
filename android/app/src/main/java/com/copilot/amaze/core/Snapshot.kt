package com.copilot.amaze.core

import org.json.JSONArray
import org.json.JSONObject

enum class LinkState { NO_DEVICE, PERMISSION_NEEDED, PERMISSION_PENDING, OPEN, ERROR }

data class GpsInfo(
    val speedKmh: Double?,
    val bearing: Double?,
    val accuracyM: Double?,
    val ageMs: Long
)

data class Counters(
    val linesPerSec: Map<String, Int> = emptyMap(),
    val imuPerSec: Int = 0,
    val parseErrors: Long = 0,
    val tooLong: Long = 0,
    val logDrops: Long = 0,
    val heartbeats: Long = 0,
    val lastRoundTripMs: Long? = null,
    val logBytes: Long = 0
)

/** App-side values the engine adds on top of [CarState]. */
data class AppSide(
    val demo: Boolean = false,
    val link: LinkState = LinkState.NO_DEVICE,
    val linkText: String = "",
    val recording: Boolean = false,
    val focus: FocusMode = FocusMode.EFFICIENCY,
    val roadAhead: RoadAhead? = null,
    val steepestClimb: Double? = null,
    val trip: TripView = TripView.EMPTY,
    val report: TripReport? = null,
    /** The drive that ended (engine off, nothing live) but isn't closed yet; null while driving. */
    val lastDrive: TripRow? = null,
    val banner: Banner? = null,
    val gps: GpsInfo? = null,
    val speedCal: SpeedCal.Reading? = null,
    val counters: Counters = Counters(),
    val tripHistory: List<TripRow> = emptyList(),
    val roadCounts: Map<String, Int> = emptyMap(),
    val audioReady: Boolean = false,
    /** Text-to-speech, for the sentences with changing words. */
    val ttsReady: Boolean? = null,
    /** The fixed warnings can be spoken, by sound file or text-to-speech. */
    val voiceReady: Boolean? = null,
    /** "Mute 5 min": milliseconds left, 0 when not muted. */
    val muteLeftMs: Long = 0,
    /** The voice in use, or why there is none. */
    val ttsText: String = "",
    val calMount: Boolean = false,
    val calMountKm: Double? = null,
    val calGear: Boolean = false,
    val currentTrip: TripRow? = null,
    val phonePaired: Int = 0,
    val phoneConnected: Int = 0,
    val phoneLive: Boolean = false
)

/** Immutable view of everything, built a few times per second for the UI. */
data class Snapshot(
    val now: Long,
    val demo: Boolean,
    val link: LinkState,
    val linkText: String,
    val espConnected: Boolean,
    val espEverSeen: Boolean,
    val obdConnected: Boolean,
    val obdHz: Double?,
    val elm: String?,
    val imuState: Int,
    val recording: Boolean,
    /** Latest T line, or null when older than 3 s. */
    val t: Telemetry?,
    val rpm: Double?,
    val thr: Double?,
    val lod: Double?,
    val map: Double?,
    val maf: Double?,
    val ect: Double?,
    val iat: Double?,
    val stft: Double?,
    val ltft: Double?,
    val trimTotal: Double?,
    val baro: Double?,
    val obdVolt: Double?,
    val obdSpeedRaw: Double?,
    val batteryV: Double?,
    val config: JSONObject?,
    val configRxMs: Long,
    val lifetime: JSONObject?,
    val discovery: JSONObject?,
    val boot: BootInfo?,
    val diag: JSONObject?,
    val diagRxMs: Long,
    val dtc: DtcReport?,
    val freeze: JSONObject?,
    val misfire: List<MisfireCyl>,
    val trims: List<TrimSample>,
    val dyno: JSONObject?,
    val probes: List<Probe>,
    val probesRxMs: Long,
    val can: JSONArray?,
    val cranks: List<Crank>,
    val alerts: List<AlertEvent>,
    val oversize: Oversize?,
    val oversizeCount: Long,
    val price: Double,
    val app: AppSide
) {
    val speed: Double? get() = t?.spd

    /** Driving lock: corrected speed above 5 km/h. */
    val isDriving: Boolean get() = (t?.spd ?: 0.0) > 5.0

    /** Trip average once at least 0.05 L has been used. */
    val tripAvgKml: Double?
        get() {
            val km = t?.tripKm ?: return null
            val l = t.tripL ?: return null
            return if (l >= 0.05) km / l else null
        }

    fun cfgNum(key: String): Double? = config?.num(key)

    fun cfgThr(key: String): Double? = config?.optJSONObject("thr")?.num(key)
}
