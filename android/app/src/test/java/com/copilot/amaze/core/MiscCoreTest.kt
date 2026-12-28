package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadMemoryTest {
    private val lat = 12.9716
    private val lon = 77.5946

    /** A position [m] metres north of the base point. */
    private fun north(m: Double) = lat + m / 110_540.0

    @Test fun clustersNearbyHitsWithSameHeading() {
        val r = RoadMemory()
        r.addHit(lat, lon, 0.0, "BREAKER", 0.4, 25.0, false, 0, 0)
        r.addHit(north(8.0), lon, 5.0, "BREAKER", 0.5, 22.0, true, 120_000, 1)
        r.addHit(north(8.0), lon, 180.0, "BREAKER", 0.5, 22.0, false, 240_000, 2)   // opposite direction
        assertEquals(2, r.size)
        val p = r.nearest(lat, lon, 1).single().first
        assertEquals(2, p.hits)
        assertEquals(2, p.passes)
        assertTrue(p.scrape)
        assertEquals(22.0, p.minHitSpeed!!, 0.0)
    }

    @Test fun warnsAheadOnlyWhenConfidentAndClose() {
        val r = RoadMemory()
        r.addHit(north(80.0), lon, 0.0, "BREAKER", 0.4, 20.0, false, 0, 0)
        assertNull("one hit is not enough", r.onFix(lat, lon, 0.0, 60.0, 200_000, 0))
        r.addHit(north(80.0), lon, 0.0, "BREAKER", 0.4, 20.0, false, 300_000, 0)
        // 80 m ahead at 60 km/h = 4.8 s: warn.
        val w = r.onFix(lat, lon, 0.0, 60.0, 400_000, 0)
        assertNotNull(w)
        assertEquals(80.0, w!!.distanceM, 0.5)
        assertNull("once per 2 minutes", r.onFix(north(10.0), lon, 0.0, 60.0, 401_000, 0))
        // Heading the other way: no warning.
        assertNull(r.onFix(north(200.0), lon, 180.0, 60.0, 600_000, 0))
        // Too slow (under 15 km/h or under the slowest hit speed): no warning.
        assertNull(r.onFix(north(95.0), lon, 0.0, 12.0, 800_000, 0))
    }

    @Test fun passesWithoutHitsLowerConfidenceAndForget() {
        val r = RoadMemory()
        r.addHit(lat, lon, 90.0, "BUMP", 0.3, 30.0, false, 0, 0)
        var now = 0L
        repeat(5) {
            now += 61_000
            r.onFix(lat, lon + 3.0 / 111_320.0, 90.0, 40.0, now, 0)
        }
        assertEquals("1 hit in 6 passes is under 0.2: forgotten", 0, r.size)
    }

    @Test fun aMarkedBreakerWarnsFromTheNextPassOn() {
        val r = RoadMemory()
        r.mark(north(80.0), lon, 0.0, null, 0, 0)
        assertNull("not about the one under the car", r.onFix(lat, lon, 0.0, 60.0, 60_000, 0))
        assertNotNull(r.onFix(lat, lon, 0.0, 60.0, 200_000, 0))
        var now = 200_000L
        repeat(20) {                                   // crossed so gently that the ESP32 never feels it
            now += 200_000
            r.onFix(north(80.0), lon, 0.0, 12.0, now, 0)
        }
        assertEquals("only the driver forgets it", 1, r.size)
        assertNotNull(r.onFix(lat, lon, 0.0, 60.0, now + 200_000, 0))
        assertNull("the other direction has none", r.onFix(north(160.0), lon, 180.0, 60.0, now + 400_000, 0))
    }

    @Test fun markingUsesTheBumpThatWasFelt() {
        val r = RoadMemory()
        val felt = r.addHit(lat, lon, 0.0, "BUMP", 0.4, 45.0, false, 0, 0)
        val p = r.mark(north(40.0), lon, 0.0, felt, 4_000, 0)
        assertTrue("the bump itself becomes the breaker", p === felt)
        assertEquals("BREAKER", p.type)
        assertEquals(lat, p.lat, 1e-9)
        assertEquals(1, r.size)
        assertTrue("a known point nearby is used too", r.mark(north(12.0), lon, 0.0, null, 300_000, 0) === felt)
        assertFalse("but not one of the other direction", r.mark(north(12.0), lon, 180.0, null, 600_000, 0) === felt)
        assertEquals(2, r.size)
        r.forgetNearest(lat, lon)
        assertFalse("a forgotten bump isn't brought back", r.mark(north(40.0), lon, 0.0, felt, 700_000, 0) === felt)
    }

    @Test fun marksAreSaved() {
        val r = RoadMemory()
        r.mark(lat, lon, 90.0, null, 0, 7)
        r.addHit(north(500.0), lon, 0.0, "BUMP", 0.4, 45.0, false, 0, 0)
        val copy = RoadMemory()
        copy.loadCsv(r.toCsv())
        assertEquals(listOf(true, false), copy.all().sortedByDescending { it.manual }.map { it.manual })
        copy.loadCsv("$lat,$lon,0.0,BREAKER,2,2,0.4,0,20.0,5")
        assertFalse("a file from before", copy.all().single().manual)
    }

    @Test fun csvRoundTrip() {
        val r = RoadMemory()
        r.addHit(lat, lon, 45.0, "POTHOLE", 0.8, 33.0, true, 0, 1_700_000_000_000)
        val copy = RoadMemory()
        copy.loadCsv(r.toCsv())
        val p = copy.all().single()
        assertEquals("POTHOLE", p.type)
        assertEquals(lat, p.lat, 1e-6)
        assertTrue(p.scrape)
        assertEquals(1_700_000_000_000, p.lastSeenWall)
    }

    @Test fun alongCrossGeometry() {
        val (along, cross) = RoadMemory.alongCross(lat, lon, 90.0, lat, lon + 50 / (111_320.0 * Math.cos(Math.toRadians(lat))))
        assertEquals(50.0, along, 0.2)
        assertEquals(0.0, cross, 0.2)
    }
}

class GpsTrackTest {
    @Test fun interpolatesBetweenFixes() {
        val g = GpsTrack()
        g.add(Fix(1_000, 10.0, 20.0, 36.0, 90.0, 5.0))
        g.add(Fix(2_000, 10.0, 20.001, 36.0, 90.0, 5.0))
        val f = g.at(1_500)!!
        assertEquals(20.0005, f.lon, 1e-9)
        assertNull("too far from any fix", g.at(5_000))
        g.add(Fix(3_000, 10.0, 20.002, 36.0, 90.0, 35.0))
        assertNull("poor accuracy", g.at(2_900))
    }
}

class ClockAlignTest {
    @Test fun keepsTheSmallestRecentOffsetAndResets() {
        val c = ClockAlign()
        c.note(1_000, 11_050)
        c.note(1_200, 11_210)   // offset 10_010 (least delayed)
        c.note(1_400, 11_480)
        assertEquals(10_010L, c.offset(11_500))
        assertEquals(1_490L, c.toEsp(11_500, 11_500))
        assertNotNull("still valid within 10 s window", c.offset(20_000))
        assertNull("window expired", c.offset(22_000))
        c.reset()
        assertNull(c.offset(11_500))
    }
}

class AlertPolicyTest {
    private fun e(id: String, prio: Int, msg: String? = "Text", audio: Boolean = true, chime: String? = "soft_bell") =
        AlertEvent(id, prio, msg, chime, audio, null, null, 0, 0)

    @Test fun voiceLevels() {
        assertTrue(AlertPolicy.decide(e("X", 1), Voice.SAFETY, "Text").sound)
        assertFalse(AlertPolicy.decide(e("X", 2), Voice.SAFETY, "Text").sound)
        assertTrue(AlertPolicy.decide(e("X", 2), Voice.DRIVING, "Text").sound)
        assertFalse(AlertPolicy.decide(e("X", 3), Voice.DRIVING, "Text").sound)
        assertTrue(AlertPolicy.decide(e("X", 3), Voice.ALL, "Text").sound)
        assertTrue("banner regardless of voice", AlertPolicy.decide(e("X", 3), Voice.SAFETY, "Text").banner)
        assertTrue(AlertPolicy.decide(e("X", 1), Voice.ALL, "Text").preempt)
    }

    @Test fun silentAndRedline() {
        assertEquals(AlertPolicy.SILENT, AlertPolicy.decide(e("ROAD", 3, audio = false), Voice.ALL, null))
        val r = AlertPolicy.decide(e("REDLINE_BEEP", 2, msg = null, chime = "redline_beep"), Voice.SAFETY, null)
        assertTrue(r.sound)
        assertFalse(r.banner)
        assertNull(r.speech)
    }

    @Test fun dtcPendingPhrase() {
        val ev = AlertEvent("DTC_PENDING", 3, "New pending engine code.", "soft_bell", true,
            org.json.JSONObject("""{"codes":["P0302"]}"""), null, 0, 0)
        val dtc = Dtc(mapOf("P0302" to "Cylinder 2 misfire"))
        assertEquals("New engine code P0302, cylinder 2 misfire.", AlertPolicy.text(ev, dtc::phrase))
        assertEquals("Honda-specific engine code", dtc.phrase("P1259"))
    }

    @Test fun debounceAndBanner() {
        val d = Debouncer()
        assertTrue(d.allow("A", 2, 0))
        assertFalse(d.allow("A", 2, 9_000))
        assertTrue(d.allow("A", 2, 10_500))
        assertTrue(d.allow("P", 1, 0))
        assertTrue(d.allow("P", 1, 4_100))

        val b = BannerSlot()
        b.offer(2, "amber", "A", 0)
        b.offer(3, "blue", "B", 1_000)
        assertEquals("lower priority does not replace", "amber", b.active(1_000)!!.text)
        b.offer(1, "red", "C", 2_000)
        assertEquals("red", b.active(2_000)!!.text)
        assertEquals("P1 lasts 15 s", "red", b.active(16_000)!!.text)
        assertNull(b.active(17_100))
    }
}

class FmtTest {
    @Test fun formats() {
        assertEquals("₹1,24,560", Fmt.money(124_560.4))
        assertEquals("₹24", Fmt.money(24.0))
        assertEquals("₹0.9", Fmt.moneySmall(0.94))
        assertEquals("+1.2°", Fmt.grade(1.24))
        assertEquals("−0.8°", Fmt.grade(-0.8))
        assertEquals("0.0°", Fmt.grade(-0.04))
        assertEquals("2,450", Fmt.rpm(2450.0))
        assertEquals("4.1", Fmt.km(4.12))
        assertEquals("128", Fmt.km(128.4))
        assertEquals("0:18", Fmt.clock(18 * 60.0 + 5))
        assertEquals("1 h 12 min", Fmt.duration(72 * 60.0))
        assertEquals("0:42", Fmt.minSec(42.0))
        assertEquals("--", Fmt.one(null))
        assertEquals("−3.5", Fmt.one(-3.5))
        assertEquals("N", Fmt.gear(-1))
        assertEquals("–", Fmt.gear(0))
        assertEquals("3rd", Fmt.ordinal(3))
        assertEquals("₹6.1", Fmt.rupeesPerKm(105.0, 17.2))
    }

    @Test fun commandNumbersHaveNoExponent() {
        assertEquals("""{"cmd":"set","key":"brake_k1","val":0.00019}""", Commands.set("brake_k1", 1.9e-4))
        assertEquals("""{"cmd":"set","key":"mass","val":1200}""", Commands.set("mass", 1200.0))
        assertEquals("""{"cmd":"set","key":"speed_cal","val":1.031234}""", Commands.set("speed_cal", 1.0312341))
    }
}

class SunAndScheduleTest {
    @Test fun dayAndNightInBengaluru() {
        // 2026-06-01 06:30 UTC = 12:00 IST (day); 2026-06-01 17:30 UTC = 23:00 IST (night)
        assertFalse(Sun.isNight(12.97, 77.59, 1_780_295_400_000))
        assertTrue(Sun.isNight(12.97, 77.59, 1_780_335_000_000))
    }

    @Test fun serviceDue() {
        val oil = ServiceSchedule.ITEMS.first { it.key == "oil" }
        val day = 86_400_000L
        assertEquals(ServiceSchedule.Level.OK, ServiceSchedule.status(oil, 0, 10_000.0, 30 * day, 12_000.0, false).level)
        assertEquals(ServiceSchedule.Level.DUE, ServiceSchedule.status(oil, 0, 10_000.0, 30 * day, 20_500.0, false).level)
        assertEquals(ServiceSchedule.Level.DUE, ServiceSchedule.status(oil, 0, 10_000.0, 200 * day, 12_000.0, true).level)
        assertEquals(ServiceSchedule.Level.UNKNOWN, ServiceSchedule.status(oil, null, null, 0, null, false).level)
    }

    @Test fun speedCalNeedsTenSteadySeconds() {
        val s = SpeedCal()
        var r = s.sample(0, 60.0, 5.0, 58.0)
        for (i in 1..9) r = s.sample(i * 1_000L, 60.0 + (i % 2) * 0.5, 5.0, 58.0)
        assertFalse(r.ready)
        r = s.sample(10_000, 60.0, 5.0, 58.0)
        assertTrue(r.ready)
        assertEquals(60.25 / 58.0, r.ratio!!, 0.01)
        assertFalse(s.sample(11_000, 60.0, 15.0, 58.0).ready)
    }
}
