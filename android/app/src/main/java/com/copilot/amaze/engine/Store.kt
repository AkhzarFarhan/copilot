package com.copilot.amaze.engine

import android.content.Context
import com.copilot.amaze.core.Place
import com.copilot.amaze.core.SafeFile
import com.copilot.amaze.core.TimeSource
import com.copilot.amaze.core.TripRow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Small app files in internal storage, saved with [SafeFile] on one background thread ([disk])
 * in the order asked for, so nobody waits for the disk. Trips and fill-ups are also kept in
 * memory: readers on any thread see the newest rows at once.
 */
class Store(
    val dir: File,
    private val disk: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "store").apply { isDaemon = true } }
) {
    constructor(context: Context) : this(File(context.filesDir, "copilot"))

    init { dir.mkdirs() }

    val tripBookFile = File(dir, "tripbook.json")
    val tripsFile = File(dir, "trips.csv")
    val fillsFile = File(dir, "fills.csv")
    val roadFile = File(dir, "road.csv")
    val serviceFile = File(dir, "service.json")
    val checkFile = File(dir, "selfcheck.json")

    fun read(f: File): String? = SafeFile.readText(f, check(f))

    /** Saves [text] soon; a newer text for the same file replaces one that is still waiting. */
    fun save(f: File, text: String) = enqueue(f) { SafeFile.writeText(f, text, check(f)) }

    private fun check(f: File) = if (f.name.endsWith(".json")) SafeFile.JSON else SafeFile.TEXT

    /** What still has to reach the disk. */
    private val waiting = LinkedHashMap<Any, () -> Unit>()

    /**
     * Writes happen strictly in the order asked for. That is what makes a power cut harmless:
     * a finished trip reaches trips.csv before the trip book forgets it.
     */
    private fun enqueue(key: Any, write: () -> Unit) {
        synchronized(waiting) {
            waiting.remove(key)
            waiting[key] = write
        }
        disk.execute {
            val next = synchronized(waiting) {
                val i = waiting.values.iterator()
                if (i.hasNext()) i.next().also { i.remove() } else null
            }
            next?.invoke()
        }
    }

    // ---- Trip history (plan 10.1): keep the last 500 rows ----

    private val rows = Any()
    private var tripsText: String? = null
    private var tripsUnsaved = false

    private fun tripsText(): String = tripsText ?: loadTrips().also { tripsText = it }

    private fun loadTrips(): String {
        val text = read(tripsFile)
        // Never empty on purpose: before saves were forced to the disk, a power cut could do that.
        if (text == null && tripsFile.exists() && tripsFile.length() == 0L) SafeFile.onDamage(tripsFile.name, false)
        return text ?: ""
    }

    /** Adds or updates a trip. The file is rewritten now ([toDisk]) or with the next such call. */
    fun putTrip(r: TripRow, toDisk: Boolean) = synchronized(rows) {
        val new = upsertTripText(tripsText(), r)
        if (new != tripsText) {
            tripsText = new
            tripsUnsaved = true
        }
        if (toDisk && tripsUnsaved) {
            tripsUnsaved = false
            save(tripsFile, new)
        }
    }

    /** Newest first. */
    fun trips(max: Int = 30): List<TripRow> = parseTrips(synchronized(rows) { tripsText() }, max)

    /** For "Download all drives": everything but the places, which stay on the head unit. */
    fun tripsExport(): String = TRIPS_HEADER + synchronized(rows) { tripsText() }.lines().filter { it.isNotBlank() }
        .joinToString("") { it.split(',').take(PLACES_FROM).joinToString(",") + "\n" }

    // ---- Fill-ups (plan 10.3) ----

    data class Fill(
        val wallMs: Long, val litres: Double, val price: Double, val km: Double,
        val full: Boolean, val realKml: Double?, val newCal: Double?,
        /** ESP32 lifetime km counter at the fill (Car Link); null in rows saved before it existed. */
        val totalKm: Double? = null
    )

    private var fillLines: List<String>? = null

    private fun fillLines(): List<String> = fillLines ?: SafeFile.lines(fillsFile).also { fillLines = it }

    fun appendFill(f: Fill) = synchronized(rows) {
        val line = fillLine(f)
        fillLines = fillLines() + line
        enqueue(Any()) { SafeFile.append(fillsFile, line) }
    }

    /** Oldest first. */
    fun fills(): List<Fill> = synchronized(rows) { fillLines() }.mapNotNull { parseFill(it) }

    fun fillsExport(): String = FILLS_HEADER + synchronized(rows) { fillLines() }.joinToString("") { it + "\n" }

    companion object {
        private const val TRIPS_HEADER = "start_ms,duration_s,km,litres,rupees,idle_s,fuel_cut_pct,clutch_kj,max_coolant_c,p1,p2,p3,total_km," +
            "harsh_accel,harsh_brake,lugging,idle_litres,smooth,peak_brake_g,peak_corner_g,trip_id,clock\n"
        /** The first of the four columns with a drive's places, the last ones of a line. */
        private const val PLACES_FROM = 22
        private const val FILLS_HEADER = "time_ms,litres,price_per_l,km_since_fill,full,real_kml,new_fuel_cal,total_km\n"

        internal fun upsertTripText(existingText: String?, r: TripRow, maxRows: Int = 500): String {
            val existing = existingText?.lines()?.filter { it.isNotBlank() }.orEmpty()
            val newLine = tripLine(r)
            var replaced = false
            val updated = existing.map { line ->
                if (parseTrip(line)?.key == r.key) {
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

        /**
         * One trips.csv line. Column 13 (totalKm) was added for Car Link; columns 14–20 (habits, smoothness,
         * peak g) for the trip report; 21–22 (the trip's name, its clock) for units whose clock jumps;
         * 23–26 (where it began and ended) for routes. No export has those last four.
         * Older rows have fewer.
         */
        fun tripLine(r: TripRow): String = listOf(
            r.startWallMs, f("%.0f", r.durationS), f("%.2f", r.km), f("%.3f", r.litres), f("%.0f", r.rupees),
            f("%.0f", r.idleS), f("%.1f", r.cutPct), f("%.0f", r.clutchKj), r.maxCoolant?.let { f("%.0f", it) } ?: "",
            r.p1, r.p2, r.p3, r.totalKm?.let { f("%.1f", it) } ?: "",
            r.harshAccel, r.harshBrake, r.lugging, f("%.3f", r.idleLitres), r.smooth ?: "",
            r.peakBrakeG?.let { f("%.2f", it) } ?: "", r.peakCornerG?.let { f("%.2f", it) } ?: "",
            r.tid ?: "", r.clock?.key ?: "",
            r.from?.let { f("%.5f", it.lat) } ?: "", r.from?.let { f("%.5f", it.lon) } ?: "",
            r.to?.let { f("%.5f", it.lat) } ?: "", r.to?.let { f("%.5f", it.lon) } ?: ""
        ).joinToString(",")

        private fun place(c: List<String>, i: Int): Place? {
            return Place(c.getOrNull(i)?.toDoubleOrNull() ?: return null, c.getOrNull(i + 1)?.toDoubleOrNull() ?: return null)
        }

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
                habitsKnown = c.size > 16,
                tid = c.getOrNull(20)?.takeIf { it.isNotEmpty() },
                clock = TimeSource.of(c.getOrNull(21)),
                from = place(c, PLACES_FROM), to = place(c, PLACES_FROM + 2)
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
