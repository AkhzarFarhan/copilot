package com.copilot.amaze.carlink

import com.copilot.amaze.core.TimeSource
import com.copilot.amaze.core.TripRow
import com.copilot.amaze.engine.Store
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.math.BigDecimal

/**
 * Replays the golden conversations in carlink-fixtures/ (shared with Ubiverse)
 * against the real session, journal, registry and pairing gate.
 */
class CarLinkFixturesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun pairing() = run("01-pairing.ndjson")
    @Test fun pairingLockout() = run("02-pairing-lockout.ndjson")
    @Test fun pairingDenied() = run("03-pairing-denied.ndjson")
    @Test fun sync() = run("04-sync.ndjson")
    @Test fun statusAndLive() = run("05-status-live.ndjson")
    @Test fun errors() = run("06-errors.ndjson")
    @Test fun diagReports() = run("07-diag.ndjson")
    @Test fun phoneTime() = run("08-time.ndjson")

    /** Long reports come in [CarLink.DIAG_CHUNK] pieces that join back to the same text, surrogate pairs whole. */
    @Test fun diagChunksJoinBack() {
        val dir = tmp.newFolder()
        val journal = SyncJournal(dir)
        val phones = PhoneRegistry(dir) { "tok" }
        phones.add("Pixel", 1L)
        val text = "x".repeat(CarLink.DIAG_CHUNK - 1) + "\uD83D\uDE97" + "line\n".repeat(4_000)
        val backend = object : CarLinkBackend {
            override val huId = "hu"
            override val huName = "HU"
            override val version = "1"
            override fun wall() = 1L
            override fun status() = JSONObject()
            override fun live(): JSONObject? = null
            override fun confirmPairing(phoneName: String) = false
            override fun onPaired(phone: PhoneRegistry.Phone) {}
            override fun diag(rid: String): Pair<String, String>? = if (rid == "diag:5") rid to text else null
        }
        val out = ArrayDeque<JSONObject>()
        val session = CarLinkSession(backend, journal, phones, PairingGate({ 0L }) { "000000" }) { out.addLast(it) }
        session.onLine(JSONObject().put("t", "hello").put("id", 1).put("v", 1).put("app", "ubiverse").put("ver", "1")
            .put("phone", "Pixel").put("token", "tok").toString())
        assertEquals("welcome", out.removeFirst().getString("t"))
        val got = StringBuilder()
        var off: Any? = 0
        var n = 0
        while (off != JSONObject.NULL) {
            session.onLine(JSONObject().put("t", "diag").put("id", 10 + n).put("rid", "diag:5").put("off", off).toString())
            val r = out.removeFirst()
            assertEquals("diag", r.getString("t"))
            assertEquals(text.length, r.getInt("total"))
            assertEquals(got.length, r.getInt("off"))
            val piece = r.getString("text")
            assertTrue(piece.length <= CarLink.DIAG_CHUNK)
            assertFalse(piece.isNotEmpty() && piece.last().isHighSurrogate())
            got.append(piece)
            off = r.get("next")
            n++
        }
        assertEquals(text, got.toString())
        assertEquals(CarLink.DIAG_CHUNK - 1, got.indexOf("\uD83D"))
        assertTrue(n >= 3)
    }

    @Test fun everyConversationFixtureIsReplayed() {
        val covered = setOf("01-pairing.ndjson", "02-pairing-lockout.ndjson", "03-pairing-denied.ndjson",
            "04-sync.ndjson", "05-status-live.ndjson", "06-errors.ndjson", "07-diag.ndjson", "08-time.ndjson")
        val files = fixtures().listFiles { f -> f.name.matches(Regex("\\d\\d-.*\\.ndjson")) }!!.map { it.name }.toSet()
        assertEquals(files, covered)
    }

    @Test fun recordsMatchFixture() {
        val expected = lines("records.ndjson").associate { it.getString("name") to it.getJSONObject("entry") }
        val dtc = DtcTracker(tmp.newFolder()) { "Cylinder 1 misfire" }
        val stored = dtc.update(listOf("P0301"), emptyList(), 1765670000000).single()
        val cleared = dtc.update(emptyList(), emptyList(), 1765675000000).single()
        val built = mapOf(
            "trip" to CarLink.trip(TripRow(1765600000000, 1520.4, 18.234, 1.2346, 128.6, 210.0, 12.34, 35.6, 94.4, 0, 2, 5, 40210.56)),
            "trip_full" to CarLink.trip(TripRow(1765610000000, 1680.0, 12.4, 0.78, 81.5, 240.0, 18.0, 42.0, 96.0, 0, 1, 3, 40223.0,
                harshAccel = 2, harshBrake = 1, lugging = 3, idleLitres = 0.064, smooth = 87, peakBrakeG = 0.41, peakCornerG = 0.33)),
            "trip_named" to CarLink.trip(TripRow(1798364700000, 840.0, 6.4, 0.41, 43.2, 95.0, 14.2, 22.0, 91.0, 0, 0, 1, 40861.4,
                harshAccel = 1, idleLitres = 0.024, smooth = 88, peakBrakeG = 0.31, peakCornerG = 0.28,
                tid = "3f9c0b7a51de", clock = TimeSource.GPS)),
            "trip_before_totalKm" to CarLink.trip(Store.parseTrip("1765500000000,600,5.10,0.400,41,95,4.5,12,,0,0,1")!!),
            "fill" to CarLink.fill(Store.Fill(1765650000000, 30.12, 103.45, 512.3, true, 17.01, 1.0213, 40722.9)),
            "service" to CarLink.service("oil", 1765660000000, 40730.0),
            "dtc_stored" to stored,
            "dtc_cleared" to cleared,
            "alert" to CarLink.alert(1765680000000, "OVERHEAT", 1, "Engine is overheating, pull over"),
            "lifetime" to CarLink.lifetime("20251214", 1765690000000, JSONObject(
                """{"total_km":40750.123,"eng_h":1210.456,"idle_h":301.2,"cold_starts":2100,"short_trips":640}""")),
            "diag" to CarLink.diag(1765699800000, "Head-unit console", 12, 2, 3, 2048)
        )
        assertEquals(expected.keys, built.keys)
        for ((name, e) in built) assertEquals(name, canon(expected.getValue(name)), canon(json(e)))
    }

    // ---------------------------------------------------------------- runner

    private fun run(name: String) {
        val all = lines(name)
        val setup = all.first().getJSONObject("setup")
        var clock = 0L
        val dir = tmp.newFolder()
        val journal = SyncJournal(dir)
        setup.optJSONArray("journal")?.let { a -> for (i in 0 until a.length()) journal.put(entry(a.getJSONObject(i))) }
        var nextToken = ""
        val phones = PhoneRegistry(dir) { nextToken }
        setup.optJSONArray("phones")?.let { a ->
            for (i in 0 until a.length()) {
                val p = a.getJSONObject(i)
                nextToken = p.getString("token")
                phones.add(p.getString("name"), setup.getLong("wall"))
            }
        }
        val pairing = setup.optJSONObject("pairing")
        val gate = PairingGate({ clock }) { pairing!!.getString("code") }
        if (pairing != null) {
            gate.open()
            nextToken = pairing.getString("newToken")
        }
        val backfill = setup.optJSONArray("backfill") ?: JSONArray()
        var wall = setup.getLong("wall")
        val backend = object : CarLinkBackend {
            override val huId = setup.getString("hu")
            override val huName = setup.getString("name")
            override val version = setup.getString("ver")
            override fun wall() = wall
            override fun onPhoneTime(w: Long, zone: String?) {
                assertEquals("Asia/Kolkata", zone)
                wall = w
            }
            override fun status() = setup.getJSONObject("status")
            override fun live(): JSONObject? = setup.optJSONObject("snap")
            override fun confirmPairing(phoneName: String): Boolean {
                val allow = pairing!!.getBoolean("allow")
                if (allow) gate.close()
                return allow
            }
            override fun onPaired(phone: PhoneRegistry.Phone) {
                journal.putMissing((0 until backfill.length()).map { entry(backfill.getJSONObject(it)) })
            }
            override fun diag(rid: String): Pair<String, String>? {
                val d = setup.optJSONObject("diag") ?: return null
                if (rid == "live") return if (d.has("live")) "live:${setup.getLong("wall")}" to d.getString("live") else null
                return if (d.has(rid)) rid to d.getString(rid) else null
            }
        }
        val out = ArrayDeque<JSONObject>()
        val session = CarLinkSession(backend, journal, phones, gate) { out.addLast(it) }

        all.drop(1).forEachIndexed { i, l ->
            val at = "$name line ${i + 2}"
            fun nothingPending() = assertTrue("$at: unexpected ${out.firstOrNull()}", out.isEmpty())
            when {
                l.has("p") -> { nothingPending(); session.onLine(l.getJSONObject("p").toString()) }
                l.has("raw") -> { nothingPending(); session.onLine(l.getString("raw")) }
                l.has("tick") -> { nothingPending(); clock = l.getLong("tick"); session.tick(clock) }
                l.has("journal") -> journal.put(entry(l.getJSONObject("journal")))
                l.has("h") -> {
                    val got = out.removeFirstOrNull() ?: return fail("$at: nothing sent, expected ${l.getJSONObject("h")}")
                    assertEquals(at, canon(l.getJSONObject("h")), canon(got))
                }
                l.has("expect") -> {
                    nothingPending()
                    val x = l.getJSONObject("expect")
                    if (x.has("journalSize")) assertEquals("$at journalSize", x.getInt("journalSize"), journal.size())
                    if (x.has("phones")) assertEquals("$at phones", x.getInt("phones"), phones.all().size)
                    if (x.has("closed")) assertEquals("$at closed", x.getBoolean("closed"), session.closed)
                }
                else -> fail("$at: unknown fixture line $l")
            }
        }
        assertTrue("$name: unexpected ${out.firstOrNull()}", out.isEmpty())
    }

    companion object {
        fun fixtures(): File {
            val dir = generateSequence(File("").absoluteFile) { it.parentFile }
                .map { File(it, "carlink-fixtures") }.firstOrNull { it.isDirectory }
            assertNotNull("carlink-fixtures not found above ${File("").absolutePath}", dir)
            return dir!!
        }

        fun lines(name: String): List<JSONObject> =
            File(fixtures(), name).readLines(Charsets.UTF_8).filter { it.isNotBlank() }.map { JSONObject(it) }

        fun entry(o: JSONObject) = CarLink.Entry(o.getString("kind"), o.getString("rid"), o.getLong("wall"), o.getJSONObject("data"))

        fun json(e: CarLink.Entry): JSONObject =
            JSONObject().put("kind", e.kind).put("rid", e.rid).put("wall", e.wall).put("data", e.data)

        /** Key order and number spelling (1 vs 1.0) don't matter; everything else does. */
        fun canon(v: Any?): String = when {
            v == null || v === JSONObject.NULL -> "null"
            v is JSONObject -> v.keys().asSequence().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canon(v.get(it)) }
            v is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canon(v.get(it)) }
            v is Number -> BigDecimal(v.toString()).stripTrailingZeros().toPlainString()
            v is String -> JSONObject.quote(v)
            else -> v.toString()
        }
    }
}
