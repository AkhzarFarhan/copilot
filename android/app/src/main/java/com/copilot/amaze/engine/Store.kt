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

    fun upsertTrip(r: TripRow) {
        writeAtomic(tripsFile, upsertTripText(read(tripsFile), r))
    }

    fun appendTrip(r: TripRow) = upsertTrip(r)

    /** Newest first. */
    fun trips(max: Int = 30): List<TripRow> = parseTrips(read(tripsFile), max)

    // ---- Fill-ups (plan 10.3) ----

    data class Fill(
        val wallMs: Long, val litres: Double, val price: Double, val km: Double,
        val full: Boolean, val realKml: Double?, val newCal: Double?,
        /** ESP32 lifetime km counter at the fill (Car Link); null in rows saved before it existed. */
        val totalKm: Double? = null
    )

    fun appendFill(f: Fill) = append(fillsFile, fillLine(f))

    fun fills(): List<Fill> = parseFills(read(fillsFile))

    companion object {
        internal fun upsertTripText(existingText: String?, r: TripRow, maxRows: Int = 500): String {
            val existing = existingText?.lines()?.filter { it.isNotBlank() }.orEmpty()
            val newLine = tripLine(r)
            var replaced = false
            val updated = existing.map { line ->
                if (parseTrip(line)?.startWallMs == r.startWallMs) {
                    replaced = true
                    newLine
                } else {
                    line
                }
            }
            val finalLines = if (replaced) updated else updated + newLine
            return finalLines.takeLast(maxRows).joinToString("\n") + "\n"
        }

        private fun f(fmt: String, v: Double) = fmt.format(Locale.US, v)

        /** One trips.csv line. Column 13 (totalKm) was added for Car Link; columns 14–20 (habits, smoothness, peak g) for the trip report. Older rows have fewer. */
        fun tripLine(r: TripRow): String = listOf(
            r.startWallMs, f("%.0f", r.durationS), f("%.2f", r.km), f("%.3f", r.litres), f("%.0f", r.rupees),
            f("%.0f", r.idleS), f("%.1f", r.cutPct), f("%.0f", r.clutchKj), r.maxCoolant?.let { f("%.0f", it) } ?: "",
            r.p1, r.p2, r.p3, r.totalKm?.let { f("%.1f", it) } ?: "",
            r.harshAccel, r.harshBrake, r.lugging, f("%.3f", r.idleLitres), r.smooth ?: "",
            r.peakBrakeG?.let { f("%.2f", it) } ?: "", r.peakCornerG?.let { f("%.2f", it) } ?: ""
        ).joinToString(",")

        fun parseTrip(line: String): TripRow? {
            val c = line.split(',')
            if (c.size < 12) return null
            return TripRow(
                startWallMs = c[0].toLongOrNull() ?: return null,
                durationS = c[1].toDoubleOrNull() ?: 0.0, km = c[2].toDoubleOrNull() ?: 0.0,
                litres = c[3].toDoubleOrNull() ?: 0.0, rupees = c[4].toDoubleOrNull() ?: 0.0,
                idleS = c[5].toDoubleOrNull() ?: 0.0, cutPct = c[6].toDoubleOrNull() ?: 0.0,
                clutchKj = c[7].toDoubleOrNull() ?: 0.0, maxCoolant = c[8].toDoubleOrNull(),
                p1 = c[9].toIntOrNull() ?: 0, p2 = c[10].toIntOrNull() ?: 0, p3 = c[11].toIntOrNull() ?: 0,
                totalKm = c.getOrNull(12)?.toDoubleOrNull(),
                harshAccel = c.getOrNull(13)?.toIntOrNull() ?: 0,
                harshBrake = c.getOrNull(14)?.toIntOrNull() ?: 0,
                lugging = c.getOrNull(15)?.toIntOrNull() ?: 0,
                idleLitres = c.getOrNull(16)?.toDoubleOrNull() ?: 0.0,
                smooth = c.getOrNull(17)?.toIntOrNull(),
                peakBrakeG = c.getOrNull(18)?.toDoubleOrNull(),
                peakCornerG = c.getOrNull(19)?.toDoubleOrNull(),
                habitsKnown = c.size > 16
            )
        }

        /** The last [max] rows of a trips.csv text, newest first. */
        fun parseTrips(text: String?, max: Int = Int.MAX_VALUE): List<TripRow> =
            (text ?: "").lines().filter { it.isNotBlank() }.takeLast(max).mapNotNull { parseTrip(it) }.reversed()

        /** One fills.csv line. Column 8 (totalKm) was added for Car Link; older rows have 7. */
        fun fillLine(x: Fill): String = listOf(
            x.wallMs, f("%.2f", x.litres), f("%.2f", x.price), f("%.1f", x.km),
            if (x.full) 1 else 0, x.realKml?.let { f("%.2f", it) } ?: "",
            x.newCal?.let { f("%.4f", it) } ?: "", x.totalKm?.let { f("%.1f", it) } ?: ""
        ).joinToString(",")

        fun parseFill(line: String): Fill? {
            val c = line.split(',')
            if (c.size < 7) return null
            return Fill(c[0].toLongOrNull() ?: return null, c[1].toDoubleOrNull() ?: 0.0, c[2].toDoubleOrNull() ?: 0.0,
                c[3].toDoubleOrNull() ?: 0.0, c[4] == "1", c[5].toDoubleOrNull(), c[6].toDoubleOrNull(),
                c.getOrNull(7)?.toDoubleOrNull())
        }

        /** Oldest first, as in the file. */
        fun parseFills(text: String?): List<Fill> =
            (text ?: "").lines().filter { it.isNotBlank() }.mapNotNull { parseFill(it) }

        fun date(ms: Long): String = SimpleDateFormat("d MMM", Locale.US).format(Date(ms))
        fun dateTime(ms: Long): String = SimpleDateFormat("d MMM HH:mm", Locale.US).format(Date(ms))
        fun time(ms: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))
        fun dayKey(ms: Long): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ms))
    }
}
