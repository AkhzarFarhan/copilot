package com.copilot.amaze.state

import org.json.JSONArray
import org.json.JSONObject

data class ProbeSnapshot(
    val idx: Int,
    val rom: String,
    val celsius: Double?,
    val role: String?
)

data class AlertSnapshot(
    val id: String,
    val priority: Int,
    val message: String,
    val chime: String?,
    val audio: Boolean,
    val receivedElapsedMs: Long,
    val extras: JSONObject?
)

data class CrankSnapshot(val vmin: Double?, val durationMs: Long?)

data class Snapshot(
    val nowElapsedMs: Long,
    val esp32Connected: Boolean,
    val obdConnected: Boolean,
    val elmReconn: Long = 0,
    val rpm: Double? = null,
    val throttle: Double? = null,
    val load: Double? = null,
    val coolant: Double? = null,
    val intake: Double? = null,
    val trims: Double? = null,
    val baro: Double? = null,
    val obdVoltage: Double? = null,
    val gear: Int? = null,
    val recommendedGear: Int? = null,
    val shift: String? = null,
    val speedCorrected: Double? = null,
    val grade: Double? = null,
    val fx: Double? = null,
    val vdot: Double? = null,
    val fuelLph: Double? = null,
    val kmPerLitre: Double? = null,
    val fuelCut: Boolean? = null,
    val cutKm: Double? = null,
    val idleSeconds: Double? = null,
    val brakeIndex: Double? = null,
    val tripKm: Double? = null,
    val tripLitres: Double? = null,
    val tripCostRupees: Double? = null,
    val clutchKj: Double? = null,
    val ventCelsius: Double? = null,
    val outsideCelsius: Double? = null,
    val cabinCelsius: Double? = null,
    val batteryVoltage: Double? = null,
    val handbrakeRaw: Boolean? = null,
    val handbrakeFault: Boolean? = false,
    val obdHz: Double? = null,
    val fanPeakCelsius: Double? = null,
    val config: JSONObject? = null,
    val lifetime: JSONObject? = null,
    val discovery: JSONObject? = null,
    val dtcSummary: JSONObject? = null,
    val freezeFrame: JSONObject? = null,
    val misfire: JSONObject? = null,
    val trimHistory: List<JSONObject> = emptyList(),
    val dynoHistory: List<JSONObject> = emptyList(),
    val diag: JSONObject? = null,
    val probes: List<ProbeSnapshot> = emptyList(),
    val canLine: JSONArray? = null,
    val alerts: List<AlertSnapshot> = emptyList(),
    val cranks: List<CrankSnapshot> = emptyList(),
    val boots: Long? = null,
    val resetReason: String? = null,
    val tripRestored: Boolean = false,
    val imuFresh: Boolean = false,
    val oledOk: Boolean = false,
    val inaOk: Boolean = false,
    val inaLeadOff: Boolean = false,
    val dsCount: Int = 0,
    val obdAgeMs: Long = -1,
    val droppedLines: Long = 0,
    val i2cErrors: Long = 0,
    val i2cRecoveries: Long = 0,
    val imuOverflows: Long = 0,
    val oversizeLines: Long = 0,
    val imuOut: Int? = null,
    val price: Double? = null
)
