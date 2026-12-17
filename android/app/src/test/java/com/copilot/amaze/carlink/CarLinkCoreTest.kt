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
