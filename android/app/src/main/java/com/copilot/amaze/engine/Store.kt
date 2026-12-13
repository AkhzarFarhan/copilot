package com.copilot.amaze.engine

import android.content.Context
import com.copilot.amaze.core.TripRow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small app files in internal storage. Writes are atomic (temp file + rename). */
class Store(context: Context) {
    val dir: File = File(context.filesDir, "copilot").apply { mkdirs() }

    val tripBookFile get() = File(dir, "tripbook.json")
    val tripsFile get() = File(dir, "trips.csv")
    val fillsFile get() = File(dir, "fills.csv")
    val roadFile get() = File(dir, "road.csv")
    val serviceFile get() = File(dir, "service.json")

    fun read(f: File): String? = try { if (f.exists()) f.readText() else null } catch (_: Exception) { null }

    fun writeAtomic(f: File, text: String) {
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        } catch (_: Exception) {
        }
    }

    fun append(f: File, line: String) {
        try { f.appendText(line.trimEnd('\n') + "\n") } catch (_: Exception) { }
    }

    // ---- Trip history (plan 10.1): keep the last 500 rows ----

    fun appendTrip(r: TripRow) {
        append(tripsFile, listOf(
            r.startWallMs, "%.0f".format(Locale.US, r.durationS), "%.2f".format(Locale.US, r.km),
            "%.3f".format(Locale.US, r.litres), "%.0f".format(Locale.US, r.rupees), "%.0f".format(Locale.US, r.idleS),
            "%.1f".format(Locale.US, r.cutPct), "%.0f".format(Locale.US, r.clutchKj),
            r.maxCoolant?.let { "%.0f".format(Locale.US, it) } ?: "", r.p1, r.p2, r.p3
        ).joinToString(","))
        val lines = read(tripsFile)?.lines()?.filter { it.isNotBlank() } ?: return
        if (lines.size > 600) writeAtomic(tripsFile, lines.takeLast(500).joinToString("\n") + "\n")
    }

    fun trips(max: Int = 30): List<TripRow> {
        val text = read(tripsFile) ?: return emptyList()
        return text.lines().filter { it.isNotBlank() }.takeLast(max).mapNotNull { line ->
            val f = line.split(',')
            if (f.size < 12) return@mapNotNull null
            TripRow(
                startWallMs = f[0].toLongOrNull() ?: return@mapNotNull null,
                durationS = f[1].toDoubleOrNull() ?: 0.0, km = f[2].toDoubleOrNull() ?: 0.0,
                litres = f[3].toDoubleOrNull() ?: 0.0, rupees = f[4].toDoubleOrNull() ?: 0.0,
                idleS = f[5].toDoubleOrNull() ?: 0.0, cutPct = f[6].toDoubleOrNull() ?: 0.0,
                clutchKj = f[7].toDoubleOrNull() ?: 0.0, maxCoolant = f[8].toDoubleOrNull(),
                p1 = f[9].toIntOrNull() ?: 0, p2 = f[10].toIntOrNull() ?: 0, p3 = f[11].toIntOrNull() ?: 0
            )
        }.reversed()
    }

    // ---- Fill-ups (plan 10.3) ----

    data class Fill(
        val wallMs: Long, val litres: Double, val price: Double, val km: Double,
        val full: Boolean, val realKml: Double?, val newCal: Double?
    )

    fun appendFill(f: Fill) = append(fillsFile, listOf(
        f.wallMs, "%.2f".format(Locale.US, f.litres), "%.2f".format(Locale.US, f.price), "%.1f".format(Locale.US, f.km),
        if (f.full) 1 else 0, f.realKml?.let { "%.2f".format(Locale.US, it) } ?: "",
        f.newCal?.let { "%.4f".format(Locale.US, it) } ?: ""
    ).joinToString(","))

    fun fills(): List<Fill> = (read(fillsFile) ?: "").lines().filter { it.isNotBlank() }.mapNotNull { line ->
        val f = line.split(',')
        if (f.size < 7) return@mapNotNull null
        Fill(f[0].toLongOrNull() ?: return@mapNotNull null, f[1].toDoubleOrNull() ?: 0.0, f[2].toDoubleOrNull() ?: 0.0,
            f[3].toDoubleOrNull() ?: 0.0, f[4] == "1", f[5].toDoubleOrNull(), f[6].toDoubleOrNull())
    }

    companion object {
        fun date(ms: Long): String = SimpleDateFormat("d MMM", Locale.US).format(Date(ms))
        fun dateTime(ms: Long): String = SimpleDateFormat("d MMM HH:mm", Locale.US).format(Date(ms))
        fun time(ms: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))
        fun dayKey(ms: Long): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ms))
    }
}
