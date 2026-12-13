package com.copilot.amaze.data

import java.io.File
import org.json.JSONObject

/** Service ledger (spec §10.2): last oil/filter/coolant/brake/battery dates + odometer. */
class Ledger(private val file: File) {
    var oilDate: String? = null
    var oilKm: Double? = null
    var airFilterDate: String? = null
    var airFilterKm: Double? = null
    var coolantDate: String? = null
    var coolantKm: Double? = null
    var brakeFluidDate: String? = null
    var batteryDate: String? = null

    fun load() {
        runCatching {
            if (!file.exists()) return
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            oilDate = obj.optString("oilDate").takeIf { it.isNotBlank() }
            oilKm = if (obj.has("oilKm")) obj.optDouble("oilKm") else null
            airFilterDate = obj.optString("airFilterDate").takeIf { it.isNotBlank() }
            airFilterKm = if (obj.has("airFilterKm")) obj.optDouble("airFilterKm") else null
            coolantDate = obj.optString("coolantDate").takeIf { it.isNotBlank() }
            coolantKm = if (obj.has("coolantKm")) obj.optDouble("coolantKm") else null
            brakeFluidDate = obj.optString("brakeFluidDate").takeIf { it.isNotBlank() }
            batteryDate = obj.optString("batteryDate").takeIf { it.isNotBlank() }
        }
    }

    fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            val obj = JSONObject()
            oilDate?.let { obj.put("oilDate", it) }
            oilKm?.let { obj.put("oilKm", it) }
            airFilterDate?.let { obj.put("airFilterDate", it) }
            airFilterKm?.let { obj.put("airFilterKm", it) }
            coolantDate?.let { obj.put("coolantDate", it) }
            coolantKm?.let { obj.put("coolantKm", it) }
            brakeFluidDate?.let { obj.put("brakeFluidDate", it) }
            batteryDate?.let { obj.put("batteryDate", it) }
            file.writeText(obj.toString(2), Charsets.UTF_8)
        }
    }
}
