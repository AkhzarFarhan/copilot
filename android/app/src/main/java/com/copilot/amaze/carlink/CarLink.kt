package com.copilot.amaze.carlink

import com.copilot.amaze.core.ServiceSchedule
import com.copilot.amaze.core.TripGrade
import com.copilot.amaze.core.TripRow
import com.copilot.amaze.engine.Store
import org.json.JSONObject

/**
 * Car Link: the app-to-app link between this head unit and the Ubiverse phone app.
 * The contract is CARLINK.md at the repository root; this file holds its constants
 * and the shape of every journal record. Pure (no Android).
 */
object CarLink {
    const val VERSION = 1
    const val PORT = 47210
    const val SERVICE_TYPE = "_ubicar._tcp"
    const val MAX_LINE_BYTES = 64 * 1024
    const val MAX_PULL = 200
    /** A `batch` reply stops here (and says `more`), so it stays well under [MAX_LINE_BYTES] whatever the records hold. */
    const val MAX_BATCH_BYTES = 48 * 1024
    /** Goes up when trip records gain fields: trips the phone already has are then journaled once more. */
    const val TRIP_FIELDS = 2L
    const val SILENT_DROP_MS = 45_000
    const val JOURNAL_CAP = 2000
    /** What this head unit offers beyond version 1's base (`welcome.caps`). */
    val CAPS = listOf("diag")
    /** Characters of report text per `diag` reply: worst case ~36 KB of UTF-8, under the 64 KB line limit. */
    const val DIAG_CHUNK = 12_000
    /** Reports kept on the head unit for the phone to fetch. */
    const val DIAG_KEEP = 10

    /** One record before it gets a sequence number. */
    data class Entry(val kind: String, val rid: String, val wall: Long, val data: JSONObject)

    /** Numbers rounded so the JSON stays small and stable across runs. */
    internal fun r(v: Double?, places: Int): Any {
        if (v == null || v.isNaN() || v.isInfinite()) return JSONObject.NULL
        val p = Math.pow(10.0, places.toDouble())
        val x = Math.round(v * p) / p
        return if (places == 0) x.toLong() else x
    }

    /**
     * The whole trip summary, as the Trip screen shows it. The same shape is journaled and pushed
     * live (`snap.trip`). Counts and score are null for trips saved before they were counted.
     */
    fun trip(row: TripRow, demo: Boolean = false): Entry {
        fun habit(v: Any): Any = if (row.habitsKnown) v else JSONObject.NULL
        val score = TripGrade.score(row)
        val end = row.endWallMs
        val d = JSONObject()
            .put("startWall", row.startWallMs).put("endWall", end)
            .put("durationS", r(row.durationS, 0)).put("km", r(row.km, 2))
            .put("litres", r(row.litres, 3)).put("rupees", r(row.rupees, 0))
            .put("idleS", r(row.idleS, 0)).put("cutPct", r(row.cutPct, 1))
            .put("clutchKj", r(row.clutchKj, 0)).put("maxCoolant", r(row.maxCoolant, 0))
            .put("p1", row.p1).put("p2", row.p2).put("p3", row.p3)
            .put("totalKmEnd", r(row.totalKm, 1))
            .put("idleLitres", habit(r(row.idleLitres, 3)))
            .put("lugging", habit(row.lugging)).put("harshAccel", habit(row.harshAccel)).put("harshBrake", habit(row.harshBrake))
            .put("smooth", row.smooth ?: JSONObject.NULL)
            .put("peakBrakeG", r(row.peakBrakeG, 2)).put("peakCornerG", r(row.peakCornerG, 2))
            .put("score", habit(score)).put("grade", habit(TripGrade.letter(score)))
        row.tid?.let { d.put("tid", it) }
        row.clock?.let { d.put("clock", it.key) }
        if (demo) d.put("demo", true)
        return Entry("trip", "trip:${row.key}", end, d)
    }

    fun fill(f: Store.Fill): Entry = Entry(
        "fill", "fill:${f.wallMs}", f.wallMs, JSONObject()
            .put("litres", r(f.litres, 2)).put("price", r(f.price, 2)).put("kmSinceFill", r(f.km, 1))
            .put("full", f.full).put("realKml", r(f.realKml, 2)).put("newCal", r(f.newCal, 4))
            .put("totalKm", r(f.totalKm, 1))
    )

    fun service(key: String, wall: Long, km: Double?): Entry = Entry(
        "service", "svc:$key:$wall", wall, JSONObject()
            .put("key", key).put("title", ServiceSchedule.ITEMS.firstOrNull { it.key == key }?.title ?: key)
            .put("km", r(km, 1))
    )

    /** [state] is pending, stored or cleared. The rid stays the same for one code's whole life. */
    fun dtc(code: String, text: String, state: String, firstSeenWall: Long, wall: Long): Entry = Entry(
        "dtc", "dtc:$code:$firstSeenWall", wall, JSONObject()
            .put("code", code).put("text", text).put("state", state).put("firstSeen", firstSeenWall)
    )

    /**
     * The driver sent the console to the phone. The text itself is fetched with the
     * `diag` request (rid = this record's rid), so the journal stays small.
     */
    fun diag(wall: Long, title: String, lines: Int, errors: Int, warnings: Int, chars: Int): Entry = Entry(
        "diag", "diag:$wall", wall, JSONObject()
            .put("title", title).put("lines", lines).put("errors", errors).put("warnings", warnings).put("chars", chars)
    )

    fun alert(wall: Long, id: String, prio: Int, msg: String?): Entry = Entry(
        "alert", "alert:$wall:$id", wall, JSONObject()
            .put("id", id).put("prio", prio).put("msg", msg ?: JSONObject.NULL)
    )

    /** The ESP32's LIFETIME counters; one record per day, the latest wins. */
    fun lifetime(dayKey: String, wall: Long, l: JSONObject): Entry {
        val d = JSONObject()
        for (k in listOf("total_km", "eng_h", "idle_h", "cold_starts", "short_trips")) {
            val v = l.opt(k)
            d.put(k, if (v is Number) r(v.toDouble(), 2) else JSONObject.NULL)
        }
        return Entry("lifetime", "life:$dayKey", wall, d)
    }

    /**
     * Records for everything already saved before a phone paired: trips and fills
     * from their CSV files and the last service of each kind. Stable ids, so the
     * phone can take the same record twice without a duplicate.
     */
    fun backfill(trips: List<TripRow>, fills: List<Store.Fill>, service: Map<String, Pair<Long, Double?>>): List<Entry> {
        val out = ArrayList<Entry>()
        trips.sortedBy { it.startWallMs }.forEach { out += trip(it) }
        fills.sortedBy { it.wallMs }.forEach { out += fill(it) }
        service.entries.sortedBy { it.value.first }.forEach { (k, v) -> out += service(k, v.first, v.second) }
        return out.sortedBy { it.wall }
    }
}
