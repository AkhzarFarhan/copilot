package com.copilot.amaze.state

import org.json.JSONArray
import org.json.JSONObject

/** Mutable ESP32/session state. All access is serialized on this instance. */
class CarState {
    private var lastAnyLineMs: Long = 0
    private var lastTelemetryMs: Long = 0
    private var lastObdMs: Long = 0
    private var lastImuMs: Long = 0
    private var rpm: Double? = null
    private var throttle: Double? = null
    private var load: Double? = null
    private var coolant: Double? = null
    private var intake: Double? = null
    private var trims: Double? = null
    // Firmware sends STFT and LTFT on separate O lines; keep both and sum them.
    private var stft: Double? = null
    private var ltft: Double? = null
    private var baro: Double? = null
    private var obdVoltage: Double? = null
    private var maf: Double? = null
    private var fuelStatus: Int? = null
    private var gear: Int? = null
    private var recommendedGear: Int? = null
    private var shift: String? = null
    private var speedCorrected: Double? = null
    private var grade: Double? = null
    private var fx: Double? = null
    private var vdot: Double? = null
    private var fuelLph: Double? = null
    private var kmPerLitre: Double? = null
    private var fuelCut: Boolean? = null
    private var cutKm: Double? = null
    private var idleSeconds: Double? = null
    private var brakeIndex: Double? = null
    private var tripKm: Double? = null
    private var tripLitres: Double? = null
    private var tripCostRupees: Double? = null
    private var clutchKj: Double? = null
    private var ventCelsius: Double? = null
    private var outsideCelsius: Double? = null
    private var cabinCelsius: Double? = null
    private var batteryVoltage: Double? = null
    private var handbrakeRaw: Boolean? = null
    private var handbrakeFault: Boolean = false
    private var obdHz: Double? = null
    private var obdConnectedFlag: Boolean = false
    private var config: JSONObject? = null
    private var lifetime: JSONObject? = null
    private var discovery: JSONObject? = null
    private var dtcSummary: JSONObject? = null
    private var freezeFrame: JSONObject? = null
    private var misfire: JSONObject? = null
    private val trimHistory = ArrayDeque<JSONObject>()
    private val dynoHistory = ArrayDeque<JSONObject>()
    private var diag: JSONObject? = null
    private var probes: List<ProbeSnapshot> = emptyList()
    private var canLine: JSONArray? = null
    private val alerts = ArrayDeque<AlertSnapshot>()
    private val cranks = ArrayDeque<CrankSnapshot>()
    private var boots: Long? = null
    private var resetReason: String? = null
    private var tripRestored: Boolean = false
    private var elmReconn: Long = 0
    private var fanPeakCelsius: Double? = null
    private var droppedLines: Long = 0
    private var i2cErrors: Long = 0
    private var i2cRecoveries: Long = 0
    private var imuOverflows: Long = 0
    private var oversizeLines: Long = 0
    private var imuOut: Int? = null
    private var price: Double? = null

    @Synchronized fun noteAnyLine(nowMs: Long) { lastAnyLineMs = nowMs }
    @Synchronized fun noteImuLine(nowMs: Long) { lastAnyLineMs = nowMs; lastImuMs = nowMs }


    @Synchronized
    fun applyTelemetry(fields: Map<String, Double>, ints: Map<String, Int>, strings: Map<String, String>, booleans: Map<String, Boolean>, nowMs: Long) {
        lastAnyLineMs = nowMs; lastTelemetryMs = nowMs
        gear = ints["gear"]; recommendedGear = ints["rec_gear"]; shift = strings["shift"]
        speedCorrected = fields["spd"]; grade = fields["grade"]; fx = fields["fx"]; vdot = fields["vdot"]
        fuelLph = fields["lph"]; kmPerLitre = fields["kml"]; fuelCut = booleans["cut"]
        cutKm = fields["cut_km"]; idleSeconds = fields["idle_s"]; brakeIndex = fields["brake_idx"]
        tripKm = fields["trip_km"]; tripLitres = fields["trip_l"]; tripCostRupees = fields["trip_rs"]
        clutchKj = fields["clutch_kj"]; ventCelsius = fields["vent_c"]; outsideCelsius = fields["amb_c"]
        cabinCelsius = fields["cabin_c"]; batteryVoltage = fields["vbat"]
        handbrakeRaw = booleans["hb"]; handbrakeFault = booleans["hb_fault"] ?: handbrakeFault
        obdHz = fields["obd_hz"]; obdConnectedFlag = booleans["bt"] ?: false
    }

    @Synchronized
    fun clearObd() {
        rpm = null; throttle = null; load = null; coolant = null; intake = null
        trims = null; stft = null; ltft = null; baro = null; obdVoltage = null; maf = null; fuelStatus = null
    }

    @Synchronized
    fun applyConfig(obj: JSONObject) {
        config = obj
        if (obj.has("fan_peak")) fanPeakCelsius = optDouble(obj, "fan_peak")
        if (obj.has("imu_out")) imuOut = obj.optInt("imu_out", imuOut ?: 1)
        if (obj.has("price")) price = optDouble(obj, "price")
    }

    @Synchronized fun applyLifetime(obj: JSONObject) { lifetime = obj }
    @Synchronized fun applyDiscovery(obj: JSONObject) { discovery = obj }

    @Synchronized
    fun applySummary(type: String, obj: JSONObject) {
        when (type) {
            "DTC" -> dtcSummary = obj
            "FREEZE_FRAME" -> freezeFrame = obj
            "MISFIRE" -> misfire = obj
            "TRIM" -> { trimHistory.addLast(obj); while (trimHistory.size > 20) trimHistory.removeFirst() }
            "DYNO" -> { dynoHistory.addLast(obj); while (dynoHistory.size > 10) dynoHistory.removeFirst() }
        }
    }

    @Synchronized
    fun applyDiag(obj: JSONObject, raw: JSONObject) {
        diag = raw
        droppedLines = optLong(obj, "drop", droppedLines)
        i2cErrors = optLong(obj, "i2c_err", i2cErrors)
        i2cRecoveries = optLong(obj, "i2c_rec", i2cRecoveries)
        imuOverflows = optLong(obj, "imu_ovf", imuOverflows)
        elmReconn = optLong(obj, "elm_reconn", elmReconn)
        handbrakeFault = if (obj.has("hb_fault")) obj.optBoolean("hb_fault", handbrakeFault) else handbrakeFault
    }

    @Synchronized
    fun applyBoot(obj: JSONObject, again: Boolean) {
        if (!again) {
            boots = if (obj.has("boots")) obj.optLong("boots", boots ?: 0) else boots
            resetReason = obj.optString("rst_name").takeIf { it.isNotBlank() }
            tripRestored = obj.optBoolean("trip_restored", false)
        }
    }

    @Synchronized fun applyProbes(list: List<ProbeSnapshot>) { probes = list }
    @Synchronized fun applyCan(obj: JSONArray) { canLine = obj }

    @Synchronized
    fun addAlert(alert: AlertSnapshot) {
        alerts.addLast(alert)
        while (alerts.size > 50) alerts.removeFirst()
        if (alert.id == "CRANK") {
            val ex = alert.extras
            cranks.addLast(CrankSnapshot(ex?.optDouble("vmin"), ex?.optLong("ms")))
            while (cranks.size > 20) cranks.removeFirst()
        }
    }

    @Synchronized fun noteOversize() { oversizeLines++ }

    @Synchronized
    fun applyObd(fields: Map<String, Double>, nowMs: Long) {
        lastAnyLineMs = nowMs; lastObdMs = nowMs
        fields["rpm"]?.let { rpm = it }; fields["thr"]?.let { throttle = it }
        fields["lod"]?.let { load = it }; fields["ect"]?.let { coolant = it }
        fields["iat"]?.let { intake = it }; fields["maf"]?.let { maf = it }
        fields["baro"]?.let { baro = it }; fields["fsys"]?.let { fuelStatus = it.toInt() }
        fields["v"]?.let { obdVoltage = it }
        fields["stft"]?.let { stft = it }
        fields["ltft"]?.let { ltft = it }
        val s = stft; val l = ltft
        if (s != null || l != null) trims = (s ?: 0.0) + (l ?: 0.0)
    }

    @Synchronized
    fun snapshot(nowMs: Long): Snapshot {
        val esp = lastAnyLineMs != 0L && nowMs - lastAnyLineMs <= 3000
        val obdLive = obdConnectedFlag && lastTelemetryMs != 0L && nowMs - lastTelemetryMs <= 3000
        val trimAgeOk = lastObdMs != 0L && nowMs - lastObdMs <= 15000
        val coolantAgeOk = lastObdMs != 0L && nowMs - lastObdMs <= 5000
        val rpmAgeOk = lastObdMs != 0L && nowMs - lastObdMs <= 2000
        val telemetryAgeOk = lastTelemetryMs != 0L && nowMs - lastTelemetryMs <= 3000
        val d = diag
        fun diagLong(name: String, fallback: Long): Long = d?.optLong(name, fallback) ?: fallback
        val obdAge = if (obdConnectedFlag && lastObdMs != 0L) (nowMs - lastObdMs).coerceAtLeast(0) else -1L
        return Snapshot(
            nowElapsedMs = nowMs, esp32Connected = esp, obdConnected = obdLive, elmReconn = elmReconn,
            rpm = rpm.takeIf { rpmAgeOk }, throttle = throttle.takeIf { rpmAgeOk }, load = load.takeIf { rpmAgeOk },
            coolant = coolant.takeIf { coolantAgeOk }, intake = intake.takeIf { trimAgeOk },
            trims = trims.takeIf { trimAgeOk }, baro = baro.takeIf { trimAgeOk },
            obdVoltage = obdVoltage.takeIf { coolantAgeOk },
            gear = gear.takeIf { telemetryAgeOk }, recommendedGear = recommendedGear.takeIf { telemetryAgeOk },
            shift = shift.takeIf { telemetryAgeOk }, speedCorrected = speedCorrected.takeIf { telemetryAgeOk },
            grade = grade.takeIf { telemetryAgeOk }, fx = fx.takeIf { telemetryAgeOk },
            vdot = vdot.takeIf { telemetryAgeOk }, fuelLph = fuelLph.takeIf { telemetryAgeOk },
            kmPerLitre = kmPerLitre.takeIf { telemetryAgeOk }, fuelCut = fuelCut.takeIf { telemetryAgeOk },
            cutKm = cutKm.takeIf { telemetryAgeOk }, idleSeconds = idleSeconds.takeIf { telemetryAgeOk },
            brakeIndex = brakeIndex.takeIf { telemetryAgeOk }, tripKm = tripKm.takeIf { telemetryAgeOk },
            tripLitres = tripLitres.takeIf { telemetryAgeOk }, tripCostRupees = tripCostRupees.takeIf { telemetryAgeOk },
            clutchKj = clutchKj.takeIf { telemetryAgeOk }, ventCelsius = ventCelsius.takeIf { telemetryAgeOk },
            outsideCelsius = outsideCelsius.takeIf { telemetryAgeOk }, cabinCelsius = cabinCelsius.takeIf { telemetryAgeOk },
            batteryVoltage = (batteryVoltage ?: obdVoltage).takeIf { telemetryAgeOk || coolantAgeOk },
            handbrakeRaw = handbrakeRaw.takeIf { telemetryAgeOk }, handbrakeFault = handbrakeFault,
            obdHz = obdHz.takeIf { telemetryAgeOk }, fanPeakCelsius = fanPeakCelsius,
            config = config, lifetime = lifetime, discovery = discovery, dtcSummary = dtcSummary,
            freezeFrame = freezeFrame, misfire = misfire, trimHistory = trimHistory.toList(),
            dynoHistory = dynoHistory.toList(), diag = diag, probes = probes, canLine = canLine,
            alerts = alerts.toList(), cranks = cranks.toList(), boots = boots, resetReason = resetReason,
            tripRestored = tripRestored, imuFresh = lastImuMs != 0L && nowMs - lastImuMs <= 250,
            oledOk = d?.optBoolean("oled_ok", false) ?: false, inaOk = d?.optBoolean("ina_ok", false) ?: false,
            inaLeadOff = if (d?.has("ina_lead") == true) !d.optBoolean("ina_lead", true) else false,
            dsCount = d?.optInt("ds_n", probes.size) ?: probes.size, obdAgeMs = obdAge,
            droppedLines = diagLong("drop", droppedLines), i2cErrors = diagLong("i2c_err", i2cErrors),
            i2cRecoveries = diagLong("i2c_rec", i2cRecoveries), imuOverflows = diagLong("imu_ovf", imuOverflows),
            oversizeLines = oversizeLines, imuOut = imuOut, price = price
        )
    }

    private fun optDouble(obj: JSONObject, name: String): Double? =
        if (obj.has(name) && !obj.isNull(name)) obj.optDouble(name, Double.NaN).takeIf { !it.isNaN() } else null

    private fun optLong(obj: JSONObject, name: String, fallback: Long): Long =
        if (obj.has(name)) obj.optLong(name, fallback) else fallback
}
