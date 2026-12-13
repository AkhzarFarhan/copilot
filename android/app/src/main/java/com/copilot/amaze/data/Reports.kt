package com.copilot.amaze.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.copilot.amaze.state.Snapshot
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray

/** Mechanic report (spec §10.4): plain-text summary shared via ACTION_SEND. */
object Reports {
    fun build(context: Context, snapshot: Snapshot): String {
        val sb = StringBuilder()
        sb.appendLine("Amaze Co-Pilot mechanic report")
        sb.appendLine("Generated: " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date()))
        sb.appendLine("Firmware boots: ${snapshot.boots ?: "--"}")
        sb.appendLine()
        sb.appendLine("Engine codes")
        val dtc = snapshot.dtcSummary
        if (dtc == null) {
            sb.appendLine("  (no DTC line yet)")
        } else {
            sb.appendLine("  Stored: ${joinCodes(dtc.optJSONArray("stored"))}")
            sb.appendLine("  Pending: ${joinCodes(dtc.optJSONArray("pending"))}")
            listOfNotNull(
                dtc.optJSONArray("stored"), dtc.optJSONArray("pending")
            ).flattenCodes().forEach { code ->
                sb.appendLine("  $code — ${DtcTable.phrase(context, code)}")
            }
        }
        sb.appendLine()
        sb.appendLine("Freeze frame")
        val ff = snapshot.freezeFrame
        if (ff == null) sb.appendLine("  (none)") else {
            sb.appendLine("  dtc: ${ff.optString("dtc")}")
            for (key in listOf("lod", "ect", "stft", "ltft", "map", "rpm", "spd", "thr")) {
                if (ff.has(key)) sb.appendLine("  $key: ${ff.opt(key)}")
            }
        }
        sb.appendLine()
        sb.appendLine("Misfires")
        val misfire = snapshot.misfire
        if (misfire == null) sb.appendLine("  (not supported / no data)") else {
            val cyl = misfire.optJSONArray("cyl")
            if (cyl == null) sb.appendLine("  (no data)") else {
                for (i in 0 until cyl.length()) {
                    val c = cyl.optJSONObject(i) ?: continue
                    sb.appendLine("  Cyl ${c.optInt("n")}: cur=${c.opt("cur")} ewma=${c.opt("ewma")}")
                }
            }
        }
        sb.appendLine()
        sb.appendLine("Fuel trims (history)")
        if (snapshot.trimHistory.isEmpty()) sb.appendLine("  (none)") else {
            snapshot.trimHistory.takeLast(10).forEach { trim ->
                sb.appendLine("  idle=${trim.opt("idle")} (${trim.optInt("idle_n")}) cruise=${trim.opt("cruise")} (${trim.optInt("cruise_n")})")
            }
        }
        sb.appendLine()
        sb.appendLine("Crank voltages")
        if (snapshot.cranks.isEmpty()) sb.appendLine("  (no INA226 crank captured)") else {
            snapshot.cranks.takeLast(10).forEach { crank ->
                sb.appendLine("  vmin=${crank.vmin} ms=${crank.durationMs}")
            }
        }
        sb.appendLine()
        sb.appendLine("Lifetime counters")
        val life = snapshot.lifetime
        if (life == null) sb.appendLine("  (no LIFETIME line yet)") else {
            for (key in listOf("eng_h", "idle_h", "cold_starts", "short_trips", "total_km", "clutch_kj_life")) {
                if (life.has(key)) sb.appendLine("  $key: ${life.opt(key)}")
            }
        }
        sb.appendLine()
        sb.appendLine("Recent critical alerts")
        val recent = snapshot.alerts.filter { it.priority == 1 }.takeLast(10)
        if (recent.isEmpty()) sb.appendLine("  (none)") else {
            recent.forEach { sb.appendLine("  ${it.id} — ${it.message}") }
        }
        return sb.toString()
    }

    fun writeAndShare(context: Context, snapshot: Snapshot) {
        runCatching {
            val dir = File(context.getExternalFilesDir(null), "logs").apply { mkdirs() }
            val name = "report_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) + ".txt"
            val file = File(dir, name)
            file.writeText(build(context, snapshot), Charsets.UTF_8)
            val uri: Uri = FileProvider.getUriForFile(
                context, context.packageName + ".fileprovider", file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Amaze Co-Pilot mechanic report")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share report"))
        }
    }

    private fun joinCodes(arr: JSONArray?): String {
        if (arr == null || arr.length() == 0) return "(none)"
        val codes = mutableListOf<String>()
        for (i in 0 until arr.length()) codes += arr.optString(i)
        return codes.joinToString(", ")
    }

    private fun List<JSONArray>.flattenCodes(): List<String> {
        val out = mutableListOf<String>()
        forEach { arr ->
            for (i in 0 until arr.length()) {
                val code = arr.optString(i)
                if (code.isNotBlank() && code !in out) out += code
            }
        }
        return out
    }
}
