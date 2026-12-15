package com.copilot.amaze.core

import org.json.JSONArray
import org.json.JSONObject

/** OBD values from `O` lines, each with its own maximum age (PROTOCOL 2.2, plan 5.2). */
enum class Obd(val key: String, val maxAgeMs: Long) {
    RPM("rpm", 2_000), SPD("spd", 2_000), THR("thr", 2_000), LOD("lod", 2_000),
    MAP("map", 2_000), MAF("maf", 2_000), ECT("ect", 5_000), IAT("iat", 15_000),
    STFT("stft", 15_000), LTFT("ltft", 15_000), BARO("baro", 90_000), FSYS("fsys", 15_000),
    VOLT("v", 5_000)
}

/**
 * Everything the ESP32 has told us, as received. One instance per data source
 * (the real car, or the demo drive). Thread-safe: every method is synchronized.
 */
class CarState {
    private val obdVal = DoubleArray(Obd.values().size)
    private val obdRx = LongArray(Obd.values().size) { NEVER }

    private var tele: Telemetry? = null
    private var teleRx = NEVER
    private var lastLineMs = NEVER
    private var everSeen = false
    private var elm: String? = null

    private var config: JSONObject? = null
    private var configRx = 0L
    private var lifetime: JSONObject? = null
    private var discovery: JSONObject? = null
    private var boot: BootInfo? = null
    private var diag: JSONObject? = null
    private var diagRx = 0L
    private var dtc: DtcReport? = null
    private var freeze: JSONObject? = null
    private var misfire: List<MisfireCyl> = emptyList()
    private var trims: List<TrimSample> = emptyList()
    private var dyno: JSONObject? = null
    private var probes: List<Probe> = emptyList()
    private var probesRx = 0L
    private var can: JSONArray? = null
    private var cranks: List<Crank> = emptyList()
    private var alerts: List<AlertEvent> = emptyList()
    private var oversize: Oversize? = null
    private var oversizeCount = 0L

    @Synchronized fun noteLine(now: Long) {
        lastLineMs = now
        everSeen = true
    }

    @Synchronized fun applyObd(o: JSONObject, now: Long) {
        for (f in Obd.values()) {
            val v = o.num(f.key) ?: continue
            obdVal[f.ordinal] = v
            obdRx[f.ordinal] = now
        }
    }

    @Synchronized fun applyTelemetry(t: Telemetry, now: Long) {
        tele = t
        teleRx = now
        if (t.bt == false) clearObdLocked()
    }

    @Synchronized fun setElm(status: String) {
        elm = status
        if (status == "lost" || status == "connect_failed") clearObdLocked()
    }

    @Synchronized fun clearObd() = clearObdLocked()

    private fun clearObdLocked() {
        obdRx.fill(NEVER)
    }

    @Synchronized fun setConfig(o: JSONObject, now: Long) { config = o; configRx = now }
    @Synchronized fun setLifetime(o: JSONObject) { lifetime = o }
    @Synchronized fun setDiscovery(o: JSONObject) { discovery = o }
    @Synchronized fun setBoot(b: BootInfo) { boot = b }
    @Synchronized fun setDiag(o: JSONObject, now: Long) { diag = o; diagRx = now }
    @Synchronized fun setDtc(d: DtcReport) { dtc = d }
    @Synchronized fun setFreeze(o: JSONObject) { freeze = o }
    @Synchronized fun setMisfire(list: List<MisfireCyl>) { misfire = list }
    @Synchronized fun addTrim(s: TrimSample) { trims = (trims + s).takeLast(20) }
    @Synchronized fun setDyno(o: JSONObject) { dyno = o }
    @Synchronized fun setProbes(list: List<Probe>, now: Long) { probes = list; probesRx = now }
    @Synchronized fun setCan(a: JSONArray) { can = a }
    @Synchronized fun addCrank(c: Crank) { cranks = (cranks + c).takeLast(20) }
    @Synchronized fun addAlert(e: AlertEvent) { alerts = (alerts + e).takeLast(50) }
    @Synchronized fun noteOversize(o: Oversize) { oversize = o; oversizeCount++ }

    @Synchronized fun price(): Double = config?.num("price")?.takeIf { it > 0 } ?: DEFAULT_PRICE
    @Synchronized fun imuOut(): Int? = config?.int("imu_out")
    @Synchronized fun bootInfo(): BootInfo? = boot
    @Synchronized fun lifetimeJson(): JSONObject? = lifetime

    /** Fresh value of one OBD field, or null when older than its maximum age. */
    @Synchronized fun obd(f: Obd, now: Long): Double? {
        val rx = obdRx[f.ordinal]
        return if (now - rx <= f.maxAgeMs) obdVal[f.ordinal] else null
    }

    /** Latest T line if it is at most 3 s old. */
    @Synchronized fun telemetry(now: Long): Telemetry? =
        tele?.takeIf { now - teleRx <= T_MAX_AGE_MS }

    @Synchronized fun espConnected(now: Long) = now - lastLineMs <= LINK_MAX_AGE_MS

    @Synchronized fun lastLineMs(): Long? = if (everSeen) lastLineMs else null

    /** Builds the immutable view the UI reads. [app] carries the app-side values. */
    @Synchronized fun snapshot(now: Long, app: AppSide): Snapshot {
        val t = telemetry(now)
        val esp = espConnected(now)
        val obdLive = esp && t != null && t.bt == true
        fun o(f: Obd) = if (esp) obd(f, now) else null
        val imuState = when {
            t == null -> IMU_UNKNOWN
            t.fx != null -> IMU_OK
            else -> IMU_LOST
        }
        val stft = o(Obd.STFT)
        val ltft = o(Obd.LTFT)
        return Snapshot(
            now = now,
            demo = app.demo,
            link = app.link,
            linkText = app.linkText,
            espConnected = esp,
            espEverSeen = everSeen,
            obdConnected = obdLive,
            obdHz = t?.obdHz,
            elm = elm,
            imuState = imuState,
            recording = app.recording,
            t = t,
            rpm = o(Obd.RPM), thr = o(Obd.THR), lod = o(Obd.LOD), map = o(Obd.MAP), maf = o(Obd.MAF),
            ect = o(Obd.ECT), iat = o(Obd.IAT), stft = stft, ltft = ltft,
            trimTotal = if (stft != null && ltft != null) stft + ltft else null,
            baro = o(Obd.BARO), obdVolt = o(Obd.VOLT), obdSpeedRaw = o(Obd.SPD),
            batteryV = t?.vbat ?: o(Obd.VOLT),
            config = config, configRxMs = configRx, lifetime = lifetime, discovery = discovery,
            boot = boot, diag = diag, diagRxMs = diagRx, dtc = dtc, freeze = freeze,
            misfire = misfire, trims = trims, dyno = dyno, probes = probes, probesRxMs = probesRx,
            can = can, cranks = cranks, alerts = alerts, oversize = oversize, oversizeCount = oversizeCount,
            price = config?.num("price")?.takeIf { it > 0 } ?: DEFAULT_PRICE,
            app = app
        )
    }

    companion object {
        const val NEVER = Long.MIN_VALUE / 4
        const val DEFAULT_PRICE = 105.0
        const val T_MAX_AGE_MS = 3_000L
        /** ESP32 sends a DIAG line every 5 s when OBD is offline; allow one missed. */
        const val LINK_MAX_AGE_MS = 8_000L
        const val IMU_UNKNOWN = 0
        const val IMU_OK = 1
        const val IMU_LOST = 2
    }
}
