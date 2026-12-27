package com.copilot.amaze.carlink

import com.copilot.amaze.core.TripRow
import com.copilot.amaze.engine.Store
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SyncJournalTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun e(kind: String, rid: String, wall: Long = 1L, v: Int = 0) = CarLink.Entry(kind, rid, wall, JSONObject().put("v", v))

    @Test fun numbersGrowAndPullPages() {
        val j = SyncJournal(tmp.root)
        (1..5).forEach { j.put(e("trip", "trip:$it")) }
        assertEquals(5L, j.head())
        assertEquals(listOf(1L, 2L), j.after(0, 2).map { it.seq })
        assertEquals(listOf(3L, 4L, 5L), j.after(2, 200).map { it.seq })
        assertTrue(j.after(5, 200).isEmpty())
    }

    @Test fun survivesRestartAndTrimsAfterAck() {
        val dir = tmp.newFolder()
        SyncJournal(dir).apply { (1..4).forEach { put(e("fill", "fill:$it")) }; trimUpTo(2) }
        val j = SyncJournal(dir)
        assertEquals(listOf(3L, 4L), j.all().map { it.seq })
        assertEquals(4L, j.head())
        assertEquals(5L, j.put(e("fill", "fill:5")).seq)
        j.trimUpTo(5)
        assertEquals(0, SyncJournal(dir).size())
        // Numbers never repeat, even with everything trimmed.
        assertEquals(6L, SyncJournal(dir).put(e("fill", "fill:6")).seq)
    }

    @Test fun sameRidReplacesTheWaitingRecord() {
        val dir = tmp.newFolder()
        val j = SyncJournal(dir)
        j.put(e("dtc", "dtc:P0301:1", v = 1))
        j.put(e("trip", "trip:9"))
        j.put(e("dtc", "dtc:P0301:1", v = 2))
        assertEquals(listOf("trip:9", "dtc:P0301:1"), j.all().map { it.rid })
        val again = SyncJournal(dir).all()
        assertEquals(listOf(2L, 3L), again.map { it.seq })
        assertEquals(2, again.last().data.getInt("v"))
    }

    @Test fun missingMetaNeverReusesNumbers() {
        val dir = tmp.newFolder()
        SyncJournal(dir).apply { (1..3).forEach { put(e("trip", "trip:$it")) } }
        File(dir, "journal_meta.json").delete()
        assertEquals(4L, SyncJournal(dir).put(e("trip", "trip:4")).seq)
    }

    @Test fun aTornLastLineDoesNotSpoilTheNextRecord() {
        val dir = tmp.newFolder()
        SyncJournal(dir).apply { (1..3).forEach { put(e("trip", "trip:$it")) } }
        File(dir, "journal.ndjson").appendText("{\"seq\":4,\"kind\":\"tri")       // the power went here
        assertEquals(4L, SyncJournal(dir).put(e("trip", "trip:4")).seq)
        assertEquals(listOf("trip:1", "trip:2", "trip:3", "trip:4"), SyncJournal(dir).all().map { it.rid })
    }

    @Test fun trimmedRecordsStayAwayWhileTheirLinesAreStillInTheFile() {
        val dir = tmp.newFolder()
        SyncJournal(dir).apply { (1..30).forEach { put(e("trip", "trip:$it")) }; trimUpTo(29) }
        assertEquals(30, File(dir, "journal.ndjson").readLines().size)
        assertEquals(listOf("trip:30"), SyncJournal(dir).all().map { it.rid })
        // Enough of them and the file is written afresh.
        val j = SyncJournal(dir)
        (31..100).forEach { j.put(e("trip", "trip:$it")); j.trimUpTo(it - 1L) }
        assertTrue(File(dir, "journal.ndjson").readLines().size < 60)
        assertEquals(101L, SyncJournal(dir).put(e("trip", "trip:101")).seq)
    }

    @Test fun aFullJournalStaysTheSameAfterARestart() {
        val dir = tmp.newFolder()
        SyncJournal(dir, cap = 4).apply { (1..20).forEach { put(e(if (it % 3 == 0) "alert" else "trip", "r:$it")) } }
        val again = SyncJournal(dir, cap = 4)
        assertEquals(4, again.size())
        assertEquals(listOf("r:16", "r:17", "r:19", "r:20"), again.all().map { it.rid })
        assertEquals(21L, again.put(e("trip", "r:21")).seq)
    }

    @Test fun capDropsAlertsFirstThenOldest() {
        val j = SyncJournal(tmp.root, cap = 4)
        j.put(e("trip", "trip:1"))
        j.put(e("alert", "alert:1:A"))
        j.put(e("trip", "trip:2"))
        j.put(e("alert", "alert:2:A"))
        j.put(e("trip", "trip:3"))
        assertEquals(listOf("trip:1", "trip:2", "alert:2:A", "trip:3"), j.all().map { it.rid })
        j.put(e("trip", "trip:4"))
        j.put(e("trip", "trip:5"))
        assertEquals(listOf("trip:2", "trip:3", "trip:4", "trip:5"), j.all().map { it.rid })
    }

    @Test fun backfillAddsOnlyMissingRids() {
        val j = SyncJournal(tmp.root)
        j.put(e("trip", "trip:2"))
        val n = j.putMissing(listOf(e("trip", "trip:1"), e("trip", "trip:2"), e("fill", "fill:3")))
        assertEquals(2, n)
        assertEquals(listOf("trip:2", "trip:1", "fill:3"), j.all().map { it.rid })
        assertEquals(0, j.putMissing(listOf(e("trip", "trip:1"))))
    }

    @Test fun clearKeepsNumbering() {
        val dir = tmp.newFolder()
        val j = SyncJournal(dir)
        (1..3).forEach { j.put(e("trip", "trip:$it")) }
        j.clear()
        assertEquals(0, SyncJournal(dir).size())
        assertEquals(4L, SyncJournal(dir).put(e("trip", "trip:x")).seq)
    }
}

class BackfillTest {
    @get:Rule val tmp = TemporaryFolder()

    private val trips = Store.parseTrips("""
        1765000000000,600,5.00,0.400,40,60,3.0,10,90,0,0,0,40000.0
        1765100000000,900,8.00,0.600,62,80,5.0,14,92,0,1,0
    """.trimIndent())
    private val fills = Store.parseFills("1765050000000,30.00,103.00,400.0,1,16.50,1.0100\n")
    private val service = mapOf("oil" to (1765060000000L to 40100.0), "air" to (1764000000000L to null))

    @Test fun stableIdsInTimeOrder() {
        val a = CarLink.backfill(trips, fills, service)
        val b = CarLink.backfill(trips.reversed(), fills, HashMap(service))
        assertEquals(a.map { it.rid }, b.map { it.rid })
        assertEquals(listOf("svc:air:1764000000000", "trip:1765000000000", "fill:1765050000000",
            "svc:oil:1765060000000", "trip:1765100000000"), a.map { it.rid })
        assertEquals(40000.0, a[1].data.getDouble("totalKmEnd"), 0.0)
        assertTrue(a[4].data.isNull("totalKmEnd"))
    }

    @Test fun pairingTwiceDoesNotDuplicate() {
        val j = SyncJournal(tmp.root)
        j.putMissing(CarLink.backfill(trips, fills, service))
        j.putMissing(CarLink.backfill(trips, fills, service))
        assertEquals(5, j.size())
    }
}

class PhoneRegistryTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun pairsKeepsOnlyAHashAndForgets() {
        val dir = tmp.newFolder()
        val r = PhoneRegistry(dir)
        val (p, token) = r.add("Pixel 8", 1000)
        assertEquals(43, token.length)
        assertFalse(File(dir, "phones.json").readText().contains(token))
        val again = PhoneRegistry(dir)
        assertEquals(p.id, again.byToken(token)?.id)
        assertNull(again.byToken("nope"))
        assertNull(again.byToken(null))
        assertTrue(again.forget(p.id))
        assertNull(PhoneRegistry(dir).byToken(token))
        // Not even a damaged file brings a forgotten phone back.
        File(dir, "phones.json").writeText("")
        assertNull(PhoneRegistry(dir).byToken(token))
    }

    @Test fun aDamagedFileKeepsThePhonePaired() {
        val dir = tmp.newFolder()
        val (p, token) = PhoneRegistry(dir).apply { add("Pixel 8", 1000) }.let { it.add("Tablet", 1001) }
        PhoneRegistry(dir).noteSync(p.id, 2000, 5)
        File(dir, "phones.json").writeText("")
        assertEquals("Tablet", PhoneRegistry(dir).byToken(token)?.name)
    }

    @Test fun minAckIsTheSlowestPhone() {
        val r = PhoneRegistry(tmp.root)
        assertNull(r.minAck())
        val (a, _) = r.add("A", 1)
        val (b, _) = r.add("B", 1)
        r.noteSync(a.id, 5, 10)
        assertEquals(0L, r.minAck())
        r.noteSync(b.id, 6, 7)
        assertEquals(7L, r.minAck())
        r.noteSync(b.id, 7, 3)                    // an ack never goes backwards
        assertEquals(7L, r.minAck())
        assertEquals(7L, r.all().first { it.id == b.id }.lastSyncAt)
    }
}

class PairingGateTest {
    @Test fun windowClosesAfterTwoMinutes() {
        var now = 0L
        val g = PairingGate({ now }) { "111222" }
        assertEquals(PairingGate.Check.CLOSED, g.check("111222"))
        g.open()
        assertTrue(g.isOpen)
        assertEquals(120, g.secondsLeft)
        assertEquals(PairingGate.Check.OK, g.check("111 222"))
        now = 120_000
        assertEquals(PairingGate.Check.CLOSED, g.check("111222"))
    }

    @Test fun threeWrongCodesLockForAMinute() {
        var now = 0L
        val g = PairingGate({ now }) { "111222" }
        g.open()
        assertEquals(PairingGate.Check.WRONG, g.check("1"))
        assertEquals(PairingGate.Check.WRONG, g.check("2"))
        assertEquals(PairingGate.Check.LOCKED, g.check("3"))
        assertEquals(PairingGate.Check.LOCKED, g.check("111222"))
        now = 59_000
        assertEquals(1, g.lockLeftS())
        now = 60_000
        assertEquals(PairingGate.Check.OK, g.check("111222"))
    }

    @Test fun driverDecidesFromAnotherThread() {
        val g = PairingGate({ 0L }) { "111222" }
        g.open()
        val t = Thread {
            while (g.pending == null) Thread.sleep(5)
            g.decide(g.pending!!, true)
        }
        t.start()
        assertTrue(g.await("Pixel", 5_000))
        t.join()
        assertFalse(g.isOpen)                     // a pairing closes the window
        assertNull(g.pending)
    }

    @Test fun noAnswerIsDeny() {
        val g = PairingGate({ 0L }) { "111222" }
        g.open()
        assertFalse(g.await("Pixel", 50))
        assertTrue(g.isOpen)
    }
}

class StoreCsvTest {
    @Test fun oldRowsWithoutTotalKmStillParse() {
        val t = Store.parseTrip("1765500000000,600,5.10,0.400,41,95,4.5,12,,0,0,1")!!
        assertNull(t.totalKm)
        assertNull(t.maxCoolant)
        assertFalse(t.habitsKnown)
        assertTrue(CarLink.trip(t).data.isNull("harshBrake"))
        assertEquals(5.1, t.km, 0.0)
        val f = Store.parseFill("1765050000000,30.00,103.00,400.0,1,,")!!
        assertNull(f.totalKm)
        assertNull(f.realKml)
        assertTrue(f.full)
    }

    @Test fun newRowsRoundTrip() {
        val t = TripRow(1765600000000, 1520.0, 18.23, 1.235, 129.0, 210.0, 12.3, 36.0, 94.0, 0, 2, 5, 40210.6)
        assertEquals(t, Store.parseTrip(Store.tripLine(t)))
        val f = Store.Fill(1765650000000, 30.12, 103.45, 512.3, true, 17.01, 1.0213, 40722.9)
        assertEquals(f, Store.parseFill(Store.fillLine(f)))
        assertTrue(Store.tripLine(t.copy(totalKm = null)).contains(",5,,0,0,0,"))
    }

    @Test fun tripReportFieldsRoundTrip() {
        val t = TripRow(1765600000000, 1520.0, 18.23, 1.235, 129.0, 210.0, 12.3, 36.0, 94.0, 0, 2, 5, 40210.6,
            harshAccel = 2, harshBrake = 1, lugging = 3, idleLitres = 0.125, smooth = 87, peakBrakeG = 0.41, peakCornerG = 0.33)
        assertEquals(t, Store.parseTrip(Store.tripLine(t)))
        val noSensor = t.copy(smooth = null, peakBrakeG = null, peakCornerG = null)
        assertEquals(noSensor, Store.parseTrip(Store.tripLine(noSensor)))
    }

    @Test fun tripsAreNewestFirst() {
        val list = Store.parseTrips("1,60,1.00,0.100,10,0,0.0,0,,0,0,0\n2,60,2.00,0.100,10,0,0.0,0,,0,0,0\n3,60,3.00,0.100,10,0,0.0,0,,0,0,0\n", 2)
        assertEquals(listOf(3L, 2L), list.map { it.startWallMs })
    }
}

class DtcTrackerTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun newMovedAndClearedCodes() {
        val dir = tmp.newFolder()
        val d = DtcTracker(dir) { "text $it" }
        val first = d.update(emptyList(), listOf("p0420"), 100)
        assertEquals(listOf("dtc:P0420:100" to "pending"), first.map { it.rid to it.data.getString("state") })
        assertTrue(d.update(emptyList(), listOf("P0420"), 200).isEmpty())
        val moved = DtcTracker(dir) { "text $it" }.update(listOf("P0420"), emptyList(), 300)
        assertEquals(listOf("dtc:P0420:100" to "stored"), moved.map { it.rid to it.data.getString("state") })
        val d2 = DtcTracker(dir) { "x" }
        assertEquals(1, d2.current(400).size)
        val gone = d2.update(emptyList(), emptyList(), 500)
        assertEquals(listOf("dtc:P0420:100" to "cleared"), gone.map { it.rid to it.data.getString("state") })
        assertTrue(d2.current(600).isEmpty())
    }
}

class StoreUpsertTripTest {
    @Test fun upsertReplacesMatchingStartWallAndPreservesOrder() {
        val t1 = TripRow(1765600000000L, 120.0, 1.50, 0.120, 12.0, 10.0, 5.0, 4.0, 88.0, 0, 0, 0, 100.5)
        val t2 = TripRow(1765700000000L, 60.0, 0.80, 0.060, 6.0, 5.0, 2.0, 1.0, 85.0, 0, 0, 0, 101.3)
        var csv = Store.upsertTripText(null, t1)
        csv = Store.upsertTripText(csv, t2)
        val t1Updated = t1.copy(durationS = 300.0, km = 4.25, litres = 0.300, rupees = 31.0, maxCoolant = 93.0)
        csv = Store.upsertTripText(csv, t1Updated)

        val rows = Store.parseTrips(csv)
        assertEquals(2, rows.size)
        val updated = rows.first { it.startWallMs == t1.startWallMs }
        assertEquals(4.25, updated.km, 0.001)
        assertEquals(300.0, updated.durationS, 0.01)
        assertEquals(93.0, updated.maxCoolant!!, 0.01)
        assertEquals(1765700000000L, rows.first().startWallMs)
    }
}

class PullBatchSizeTest {
    @get:Rule val tmp = TemporaryFolder()

    /** 200 full trip summaries don't fit in one 64 KB line; the phone must still get every one. */
    @Test fun batchesStayUnderTheLineLimitAndLoseNothing() {
        val dir = tmp.newFolder()
        val journal = SyncJournal(dir)
        val n = 450
        repeat(n) { i ->
            journal.put(CarLink.trip(TripRow(1765600000000L + i * 3_600_000L, 1680.4, 123.45, 10.789, 1181.5, 1240.0, 18.3, 1420.0, 96.0, 10, 11, 13, 140223.4,
                harshAccel = 12, harshBrake = 11, lugging = 13, idleLitres = 0.064, smooth = 87, peakBrakeG = 0.41, peakCornerG = 0.33)))
        }
        val phones = PhoneRegistry(dir) { "tok" }
        phones.add("Pixel", 1L)
        val backend = object : CarLinkBackend {
            override val huId = "hu"
            override val huName = "HU"
            override val version = "1"
            override fun wall() = 1L
            override fun status() = JSONObject()
            override fun live(): JSONObject? = null
            override fun confirmPairing(phoneName: String) = false
            override fun onPaired(phone: PhoneRegistry.Phone) {}
        }
        val out = ArrayDeque<JSONObject>()
        val session = CarLinkSession(backend, journal, phones, PairingGate({ 0L }) { "000000" }) { out.addLast(it) }
        session.onLine("""{"t":"hello","id":1,"v":1,"app":"ubiverse","ver":"1","phone":"Pixel","token":"tok"}""")
        out.removeFirst()
        val got = ArrayList<Long>()
        var after = 0L
        var batches = 0
        do {
            session.onLine("""{"t":"pull","id":2,"after":$after,"max":200}""")
            val b = out.removeFirst()
            assertTrue(b.toString().toByteArray().size < CarLink.MAX_LINE_BYTES)
            val items = b.getJSONArray("items")
            for (i in 0 until items.length()) got += items.getJSONObject(i).getLong("seq")
            after = b.getLong("last")
            batches++
        } while (b.getBoolean("more"))
        assertEquals((1L..n).toList(), got)
        assertTrue(batches > 3)
    }

    @Test fun aRecordAboveTheBatchSizeIsStillSent() {
        val dir = tmp.newFolder()
        val journal = SyncJournal(dir)
        journal.put(CarLink.alert(1L, "A", 1, "x".repeat(CarLink.MAX_BATCH_BYTES + 100)))
        journal.put(CarLink.alert(2L, "B", 1, "short"))
        val phones = PhoneRegistry(dir) { "tok" }
        phones.add("Pixel", 1L)
        val out = ArrayDeque<JSONObject>()
        val backend = object : CarLinkBackend {
            override val huId = "hu"
            override val huName = "HU"
            override val version = "1"
            override fun wall() = 1L
            override fun status() = JSONObject()
            override fun live(): JSONObject? = null
            override fun confirmPairing(phoneName: String) = false
            override fun onPaired(phone: PhoneRegistry.Phone) {}
        }
        val session = CarLinkSession(backend, journal, phones, PairingGate({ 0L }) { "000000" }) { out.addLast(it) }
        session.onLine("""{"t":"hello","id":1,"v":1,"token":"tok"}""")
        out.removeFirst()
        session.onLine("""{"t":"pull","id":2,"after":0,"max":200}""")
        val b = out.removeFirst()
        assertEquals(1, b.getJSONArray("items").length())
        assertEquals(1L, b.getLong("last"))
        assertTrue(b.getBoolean("more"))
    }
}

class CarLinkViewsLiveTest {
    private val curTrip = TripRow(1765600000000L, 420.0, 5.42, 0.320, 33.6, 45.0, 8.0, 18.0, 92.0, 0, 0, 0,
        harshBrake = 1, idleLitres = 0.012, smooth = 90)

    private fun snapshot(tel: com.copilot.amaze.core.Telemetry?) = com.copilot.amaze.core.Snapshot(
            now = 2000L, demo = false, link = com.copilot.amaze.core.LinkState.OPEN, linkText = "OK",
            espConnected = true, espEverSeen = true, obdConnected = true, obdHz = 8.0, elm = "connected",
            imuState = 1, recording = true, t = tel, rpm = 2150.0, thr = 24.0, lod = null,
            map = null, maf = null, ect = 90.0, iat = 35.0, stft = null, ltft = null, trimTotal = null,
            baro = null, obdVolt = 14.1, obdSpeedRaw = 48.0, batteryV = 14.12,
            config = null, configRxMs = 0L, lifetime = null, discovery = null, boot = null,
            diag = null, diagRxMs = 0L, dtc = null, freeze = null, misfire = emptyList(),
            trims = emptyList(), dyno = null, probes = emptyList(), probesRxMs = 0L,
            can = null, cranks = emptyList(), alerts = emptyList(), oversize = null,
            oversizeCount = 0L, price = 105.0,
            app = com.copilot.amaze.core.AppSide(
                trip = com.copilot.amaze.core.TripView.EMPTY.copy(tripSeconds = 420.0, maxCoolant = 92.0),
                currentTrip = curTrip,
                phonePaired = 1,
                phoneConnected = 1,
                phoneLive = true
            )
        )

    @Test fun liveIncludesOriginalAndAdditiveFields() {
        val tel = com.copilot.amaze.core.Telemetry(
            gear = 3, recGear = 4, shift = "UP", spd = 48.2, grade = 1.4,
            fx = null, vdot = null, lph = 2.84, kml = 17.0, cut = false,
            brakeIdx = 12.3, tripKm = 5.42, tripL = 0.320, tripRs = 33.6,
            cutKm = 0.4, idleS = 45.0, clutchKj = 18.0,
            ventC = 11.2, ambC = 32.5, cabinC = 25.0,
            vbat = 14.12, hb = null, hbFault = null, obdHz = 8.0, bt = true, espT = 1000L
        )
        val o = CarLinkViews.live(snapshot(tel), seqHead = 42L)
        assertEquals(3, o.getInt("gear"))
        assertEquals(48.2, o.getDouble("spd"), 0.01)
        assertEquals(2150, o.getInt("rpm"))
        assertEquals(90, o.getInt("ect"))
        assertEquals("EFFICIENCY", o.getString("focus"))
        assertTrue(o.getBoolean("esp"))
        assertTrue(o.getBoolean("obd"))
        assertFalse(o.getBoolean("demo"))
        assertEquals(24, o.getInt("thr"))
        assertEquals(16.9, o.getDouble("avgKml"), 0.1)
        assertEquals(34, o.getInt("tripRs"))
        assertEquals(420, o.getInt("tripS"))
        assertEquals(45, o.getInt("idleS"))
        assertEquals(18, o.getInt("clutchKj"))
        assertEquals(92, o.getInt("maxEct"))
        assertEquals(11.2, o.getDouble("ventC"), 0.01)
        assertEquals(25.0, o.getDouble("cabinC"), 0.01)
        assertEquals(32.5, o.getDouble("ambC"), 0.01)
        assertFalse(o.getBoolean("ambIsIat"))
        assertEquals(1765600000000L, o.getLong("tripStartWall"))
        assertEquals(42L, o.getLong("seqHead"))
        assertEquals(0.4, o.getDouble("cutKm"), 0.001)
        // The nested trip is the same record the journal gets.
        assertEquals(CarLinkFixturesTest.canon(CarLink.trip(curTrip).data), CarLinkFixturesTest.canon(o.getJSONObject("trip")))
        assertEquals(0.32, o.getJSONObject("trip").getDouble("litres"), 0.001)
        assertEquals(34, o.getJSONObject("trip").getInt("rupees"))
        assertEquals(1, o.getJSONObject("trip").getInt("harshBrake"))
    }

    /** Engine off: no telemetry, but the phone still sees the trip's fuel and cost, not just zeros. */
    @Test fun liveKeepsTheTripSummaryWithoutTelemetry() {
        val o = CarLinkViews.live(snapshot(null), seqHead = 42L)
        assertTrue(o.isNull("spd"))
        assertEquals(5.42, o.getDouble("tripKm"), 0.001)
        assertEquals(0.32, o.getDouble("tripL"), 0.001)
        assertEquals(34, o.getInt("tripRs"))
        assertEquals(45, o.getInt("idleS"))
        assertEquals(16.9, o.getDouble("avgKml"), 0.1)
        assertEquals(5.42, o.getJSONObject("trip").getDouble("km"), 0.001)
    }
}
