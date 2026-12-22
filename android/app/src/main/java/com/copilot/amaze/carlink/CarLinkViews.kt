package com.copilot.amaze.carlink

import com.copilot.amaze.core.ServiceSchedule
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.num
import org.json.JSONArray
import org.json.JSONObject

/** The `snap` and `status` bodies, built from the engine's snapshots. Pure. */
object CarLinkViews {
    private fun r(v: Double?, places: Int) = CarLink.r(v, places)

    /** The live numbers (what the dashboard shows), for `snap`. */
    fun live(s: Snapshot, seqHead: Long? = null, tripStartWall: Long? = null): JSONObject {
        val t = s.t
        // Engine off or scanner lost: the trip so far is still there, so keep showing it.
        val curTrip = s.app.currentTrip
        return JSONObject()
            .put("gear", t?.gear ?: JSONObject.NULL)
            .put("spd", r(t?.spd, 1)).put("rpm", r(s.rpm, 0)).put("ect", r(s.ect, 0))
            .put("kml", r(t?.kml, 1)).put("lph", r(t?.lph, 2)).put("grade", r(t?.grade, 1))
            .put("batt", r(s.batteryV, 2)).put("cut", t?.cut ?: JSONObject.NULL)
            .put("brake", r(t?.brakeIdx, 2)).put("focus", s.app.focus.name)
            .put("tripKm", r(t?.tripKm ?: curTrip?.km, 2)).put("tripL", r(t?.tripL ?: curTrip?.litres, 3))
            .put("esp", s.espConnected).put("obd", s.obdConnected).put("demo", s.demo)
            .put("thr", r(s.thr, 0))
            .put("avgKml", r(s.tripAvgKml ?: curTrip?.kml, 1))
            .put("tripRs", r(t?.tripRs ?: curTrip?.rupees, 0))
            .put("tripS", r(s.app.trip.tripSeconds, 0))
            .put("idleS", r(t?.idleS ?: curTrip?.idleS, 0))
            .put("clutchKj", r(t?.clutchKj ?: curTrip?.clutchKj, 0))
            .put("maxEct", r(s.app.trip.maxCoolant ?: s.ect, 0))
            .put("cutKm", r(t?.cutKm, 2))
            .put("ventC", r(t?.ventC, 1))
            .put("cabinC", r(t?.cabinC, 1))
            .put("ambC", r(t?.ambC ?: s.iat, 1))
            .put("ambIsIat", t?.ambC == null && s.iat != null)
            .put("tripStartWall", tripStartWall ?: curTrip?.startWallMs ?: JSONObject.NULL)
            .put("seqHead", seqHead ?: JSONObject.NULL)
            .put("trip", curTrip?.let { CarLink.trip(it, s.demo).data } ?: JSONObject.NULL)
    }

    /** The `status` reply: always from the real car, never the demo. */
    fun status(
        s: Snapshot, service: Map<String, Pair<Long, Double?>>, wall: Long,
        problems: List<com.copilot.amaze.core.ConsoleEntry> = emptyList(), usb: String? = null
    ): JSONObject {
        val l = s.lifetime
        val total = l?.num("total_km")
        val severe = ServiceSchedule.severe(l?.num("eng_h"), l?.num("idle_h"), l?.num("cold_starts"), l?.num("short_trips"))
        val svc = JSONArray()
        for (item in ServiceSchedule.ITEMS) {
            val rec = service[item.key]
            val st = ServiceSchedule.status(item, rec?.first, rec?.second, wall, total, severe)
            svc.put(JSONObject().put("key", item.key).put("title", item.title)
                .put("lastWall", rec?.first ?: JSONObject.NULL).put("lastKm", r(rec?.second, 1))
                .put("level", st.level.name.lowercase()).put("text", st.text))
        }
        val lifetime = if (l == null) JSONObject.NULL else JSONObject().apply {
            for (k in listOf("total_km", "eng_h", "idle_h", "cold_starts", "short_trips")) put(k, r(l.num(k), 2))
        }
        val dtc = s.dtc
        return JSONObject()
            .put("wall", wall)
            .put("esp", s.espConnected).put("obd", s.obdConnected)
            .put("usb", usb ?: s.link.name.lowercase())
            .put("problems", JSONArray().apply {
                problems.forEach { p ->
                    put(JSONObject().put("lvl", p.lvl.toString()).put("src", p.src).put("code", p.code).put("msg", p.msg)
                        .put("detail", p.detail ?: JSONObject.NULL).put("wall", p.lastWallMs).put("count", p.count))
                }
            })
            .put("battery", r(s.batteryV, 2))
            .put("lifetime", lifetime)
            .put("severe", severe)
            .put("service", svc)
            .put("dtc", if (dtc == null) JSONObject.NULL else JSONObject()
                .put("stored", JSONArray(dtc.stored)).put("pending", JSONArray(dtc.pending)).put("ok", dtc.ok))
    }
}
