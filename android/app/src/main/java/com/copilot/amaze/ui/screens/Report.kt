package com.copilot.amaze.ui.screens

import com.copilot.amaze.BuildConfig
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.num
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.engine.Store

/** Plain-text mechanic report (plan 10.4). */
object Report {
    fun build(s: Snapshot, engine: Engine): String = buildString {
        val now = System.currentTimeMillis()
        appendLine("AMAZE CO-PILOT — VEHICLE REPORT")
        appendLine("Honda Amaze 1.2 i-VTEC (L12B3), petrol, manual")
        appendLine("Date: ${Store.dateTime(now)}")
        val build = s.boot?.build?.let { " ($it)" } ?: ""
        appendLine("App ${BuildConfig.VERSION_NAME} · ESP32 ${s.boot?.fw ?: "unknown"}$build · boots ${s.boot?.boots ?: "?"}")
        appendLine()

        appendLine("ENGINE CODES")
        val d = s.dtc
        if (d == null) appendLine("  Not read in this session.")
        else {
            if (d.stored.isEmpty() && d.pending.isEmpty()) appendLine("  None stored or pending.")
            d.stored.forEach { appendLine("  $it  stored   ${engine.dtc.phrase(it)}") }
            d.pending.filter { it !in d.stored }.forEach { appendLine("  $it  pending  ${engine.dtc.phrase(it)}") }
            if (!d.ok) appendLine("  (the last read did not complete)")
        }
        s.freeze?.let { f ->
            appendLine()
            appendLine("FREEZE FRAME ${f.optString("dtc")}")
            for ((k, label) in listOf("rpm" to "RPM", "spd" to "Speed km/h", "ect" to "Coolant °C", "lod" to "Load %",
                "thr" to "Throttle %", "map" to "MAP kPa", "stft" to "Short trim %", "ltft" to "Long trim %")) {
                f.num(k)?.let { appendLine("  ${label.padEnd(14)} ${Fmt.one(it)}") }
            }
        }
        if (s.misfire.isNotEmpty()) {
            appendLine()
            appendLine("MISFIRE COUNTS (this drive / 10-drive average)")
            s.misfire.forEach { appendLine("  Cylinder ${it.n}: ${Fmt.int(it.cur)} / ${Fmt.int(it.ewma)}") }
        }
        if (s.trims.isNotEmpty()) {
            appendLine()
            appendLine("FUEL TRIMS (short + long, warm engine)")
            s.trims.takeLast(5).forEach { appendLine("  ${Store.dateTime(it.wallMs)}  idle ${Fmt.signedOne(it.idle)} %  cruise ${Fmt.signedOne(it.cruise)} %") }
        }
        appendLine()
        appendLine("BATTERY")
        appendLine("  Now: ${Fmt.one(s.batteryV)} V${if ((s.rpm ?: 0.0) > 400) " (engine running)" else ""}")
        s.cranks.takeLast(5).forEach { appendLine("  Start ${Store.dateTime(it.wallMs)}: minimum ${Fmt.one(it.vmin)} V, ${it.ms ?: "?"} ms") }
        s.lifetime?.let { l ->
            appendLine()
            appendLine("LIFETIME (since the ESP32 was fitted)")
            appendLine("  Engine hours ${Fmt.one(l.num("eng_h"))}, idle hours ${Fmt.one(l.num("idle_h"))}")
            appendLine("  Distance ${Fmt.int(l.num("total_km"))} km, cold starts ${Fmt.int(l.num("cold_starts"))}, short trips ${Fmt.int(l.num("short_trips"))}")
        }
        val recent = s.alerts.filter { it.audio && it.prio <= 2 }.takeLast(20)
        if (recent.isNotEmpty()) {
            appendLine()
            appendLine("RECENT ALERTS")
            recent.forEach { appendLine("  ${Store.dateTime(it.wallMs)}  P${it.prio}  ${it.msg ?: it.id}") }
        }
    }
}
