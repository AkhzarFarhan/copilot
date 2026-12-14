package com.copilot.amaze.carlink

import com.copilot.amaze.core.TripRow
import com.copilot.amaze.engine.Store
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    @Test fun everyConversationFixtureIsReplayed() {
        val covered = setOf("01-pairing.ndjson", "02-pairing-lockout.ndjson", "03-pairing-denied.ndjson",
            "04-sync.ndjson", "05-status-live.ndjson", "06-errors.ndjson")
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
            "trip_before_totalKm" to CarLink.trip(Store.parseTrip("1765500000000,600,5.10,0.400,41,95,4.5,12,,0,0,1")!!),
            "fill" to CarLink.fill(Store.Fill(1765650000000, 30.12, 103.45, 512.3, true, 17.01, 1.0213, 40722.9)),
            "service" to CarLink.service("oil", 1765660000000, 40730.0),
            "dtc_stored" to stored,
            "dtc_cleared" to cleared,
            "alert" to CarLink.alert(1765680000000, "OVERHEAT", 1, "Engine is overheating, pull over"),
            "lifetime" to CarLink.lifetime("20251214", 1765690000000, JSONObject(
                """{"total_km":40750.123,"eng_h":1210.456,"idle_h":301.2,"cold_starts":2100,"short_trips":640}"""))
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
        val backend = object : CarLinkBackend {
            override val huId = setup.getString("hu")
            override val huName = setup.getString("name")
            override val version = setup.getString("ver")
            override fun wall() = setup.getLong("wall")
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
