package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripBookTest {
    private fun t(km: Double, l: Double, idle: Double = 0.0, spd: Double = 40.0, lph: Double = 2.0, cut: Boolean = false, vdot: Double = 0.0, rs: Double = l * 105,
                  fx: Double? = 0.0, fy: Double? = null) =
        Telemetry(
            gear = 3, recGear = null, shift = null, spd = spd, grade = 0.0, fx = fx, vdot = vdot, lph = lph,
            kml = null, cut = cut, brakeIdx = 0.0, tripKm = km, tripL = l, tripRs = rs, cutKm = 0.0,
            idleS = idle, clutchKj = 0.0, ventC = null, ambC = null, cabinC = null, vbat = null, hb = null,
            hbFault = null, obdHz = 7.0, bt = true, espT = null, fy = fy
        )

    private val finished = ArrayList<TripRow>()
    private val book = TripBook { finished += it }

    @Test fun deltasAccumulateAndSurviveAnAppRestart() {
        book.onTelemetry(t(1.0, 0.07), 0, 0, "d1", 105.0, 85.0, 2000.0)
        book.onTelemetry(t(2.0, 0.14), 200, 200, "d1", 105.0, 90.0, 2000.0)
        assertEquals(2.0, book.current()!!.km, 1e-9)
        assertEquals(0.14, book.fuelSinceFillL, 1e-9)

        // App restarts: a new book loads the saved state, the ESP32 trip went on to 5 km.
        val saved = book.toJson()
        val again = TripBook { finished += it }
        again.load(saved)
        again.onTelemetry(t(5.0, 0.35), 100, 60_000, "d1", 105.0, 92.0, 2000.0)
        assertEquals(5.0, again.current()!!.km, 1e-9)
        assertEquals(0.35, again.fuelSinceFillL, 1e-9)
        assertEquals(92.0, again.current()!!.maxCoolant!!, 0.0)
        assertTrue(finished.isEmpty())
    }

    @Test fun valuesGoingDownStartANewTrip() {
        book.onTelemetry(t(12.0, 0.8), 0, 0, "d1", 105.0, null, null)
        book.onTelemetry(t(12.5, 0.83), 200, 200_000, "d1", 105.0, null, null)
        book.onTelemetry(t(0.1, 0.01), 400, 400_000, "d1", 105.0, null, null)
        assertEquals(1, finished.size)
        assertEquals(12.5, finished[0].km, 1e-9)
        assertEquals(0.1, book.current()!!.km, 1e-9)
        assertEquals(0.84, book.fuelSinceFillL, 1e-9)
    }

    @Test fun keyOnBootStartsANewTripEvenIfValuesGrew() {
        book.onBootInfo(12, tripRestored = false, again = false)
        book.onTelemetry(t(2.0, 0.1), 0, 0, "d1", 105.0, null, null)
        book.onBootInfo(13, tripRestored = false, again = true)    // missed the real boot; replay shows a new boot count
        book.onTelemetry(t(9.0, 0.6), 200, 300_000, "d1", 105.0, null, null)
        assertEquals(1, finished.size)
        assertEquals(9.0, book.current()!!.km, 1e-9)
    }

    @Test fun restoredTripAfterEsp32CrashContinues() {
        book.onBootInfo(13, tripRestored = false, again = false)
        book.onTelemetry(t(2.0, 0.1), 0, 0, "d1", 105.0, null, null)
        book.onBootInfo(14, tripRestored = true, again = false)    // brownout, trip restored
        book.onTelemetry(t(2.5, 0.13), 200, 200, "d1", 105.0, null, null)
        assertTrue(finished.isEmpty())
        assertEquals(2.5, book.current()!!.km, 1e-9)
    }

    @Test fun resetTripStartsANewOne() {
        book.onTelemetry(t(3.0, 0.2), 0, 0, "d1", 105.0, null, null)
        book.onResetTrip()
        book.onTelemetry(t(0.0, 0.0), 200, 200_000, "d1", 105.0, null, null)
        assertEquals(1, finished.size)
        assertEquals(0.0, book.current()!!.km, 1e-9)
    }

    @Test fun idleStopCostAndTodayRollover() {
        // 10 s stopped at 0.9 L/h, price 100: 0.0025 L, ₹0.25
        var now = 0L
        book.onTelemetry(t(1.0, 0.1, idle = 0.0, spd = 0.0, lph = 0.9), now, 0, "d1", 100.0, null, 800.0)
        repeat(50) {
            now += 200
            book.onTelemetry(t(1.0, 0.1, idle = now / 1000.0, spd = 0.0, lph = 0.9), now, now, "d1", 100.0, null, 800.0)
        }
        val v = book.view(now, "d1", 100.0)
        assertTrue(v.stopActive)
        assertEquals(10.0, v.stopSeconds, 0.01)
        assertEquals(0.0025, v.stopLitres, 1e-6)
        assertEquals(0.25, v.stopRupees, 1e-6)
        // The trip so far already counts the fuel of this stop.
        assertEquals(0.0025, book.current()!!.idleLitres, 1e-6)
        assertEquals(0.9 * 100 / 60, v.idleRupeesPerMin!!, 1e-9)
        assertEquals(10.0, v.todayIdleSeconds, 1e-9)
        // Moving ends the stop and banks its cost for today.
        book.onTelemetry(t(1.01, 0.1, idle = 10.0, spd = 12.0), now + 200, now + 200, "d1", 100.0, null, 1500.0)
        val after = book.view(now + 200, "d1", 100.0)
        assertEquals(0.25, after.todayIdleRupees, 1e-6)
        assertNull(after.idleRupeesPerMin)
        // Next day starts from zero.
        val next = book.view(now + 400, "d2", 100.0)
        assertEquals(0.0, next.todayIdleSeconds, 0.0)
        assertEquals(0.0, next.todayIdleRupees, 0.0)
    }

    @Test fun fuelCutShareHarshEventsAndAlertCounts() {
        var now = 0L
        repeat(10) { now += 200; book.onTelemetry(t(1.0 + now / 1e6, 0.1, cut = it < 5), now, now, "d", 105.0, null, 2000.0) }
        repeat(5) { now += 200; book.onTelemetry(t(1.1, 0.1, vdot = 3.0), now, now, "d", 105.0, null, 2000.0) }
        book.onEvent(AlertEvent("LUG_DOWNSHIFT", 2, "x", null, true, null, null, 0, 0))
        book.onEvent(AlertEvent("COOLANT_OVERHEAT", 1, "x", null, true, null, null, 0, 0))
        book.onEvent(AlertEvent("ROAD", 3, null, null, false, null, null, 0, 0))
        val row = book.current()!!
        assertEquals(1, row.p1)
        assertEquals(1, row.p2)
        assertEquals(0, row.p3)
        assertEquals(1, book.view(now, "d", 105.0).harshAccel)
        assertEquals(1, book.view(now, "d", 105.0).lugging)
        assertEquals(0.8 / 2.8 * 100, row.cutPct, 0.1)
    }

    @Test fun smoothnessAndPeakG() {
        var now = 0L
        repeat(160) { now += 200; book.onTelemetry(t(1.0 + now / 1e7, 0.1, fx = 0.05, fy = 0.0), now, now, "d", 105.0, null, 2000.0) }
        repeat(40) { now += 200; book.onTelemetry(t(1.0 + now / 1e7, 0.1, fx = -0.4, fy = 0.0), now, now, "d", 105.0, null, 2000.0) }
        now += 200; book.onTelemetry(t(1.1, 0.1, fx = 0.0, fy = 0.35), now, now, "d", 105.0, null, 2000.0)
        val v = book.view(now, "d", 105.0)
        assertEquals(80, v.smooth)
        assertEquals(0.4, v.peakBrakeG!!, 1e-9)
        assertEquals(0.35, v.peakCornerG!!, 0.01)
        assertEquals(0.0, v.gLong!!, 1e-9)
        val row = book.current()!!
        assertEquals(80, row.smooth)
        // Survives an app restart
        val again = TripBook()
        again.load(book.toJson())
        assertEquals(80, again.current()!!.smooth)
    }

    @Test fun noSmoothnessWithoutEnoughMovingTime() {
        var now = 0L
        repeat(20) { now += 200; book.onTelemetry(t(1.0, 0.1, fx = 0.05), now, now, "d", 105.0, null, 2000.0) }
        assertNull(book.view(now, "d", 105.0).smooth)
        assertNull(book.current()!!.smooth)
    }

    @Test fun fillResetsTheLedger() {
        book.onTelemetry(t(30.0, 2.0), 0, 0, "d", 105.0, null, null)
        book.onFill()
        book.onTelemetry(t(31.0, 2.07), 200, 200, "d", 105.0, null, null)
        assertEquals(0.07, book.fuelSinceFillL, 1e-9)
        assertEquals(1.0, book.kmSinceFill, 1e-9)
    }
}

class FuelLedgerTest {
    @Test fun calibratesOnlyBetweenTwoFullFills() {
        val r = FuelLedger.compute(1.0, 30.0, 28.0, 500.0, thisFull = true, previousFull = true)
        assertEquals(30.0 / 28.0, r.newCal!!, 1e-9)
        assertEquals(500.0 / 30.0, r.realKml!!, 1e-9)
        assertNull(FuelLedger.compute(1.0, 30.0, 28.0, 500.0, thisFull = false, previousFull = true).newCal)
        assertNull(FuelLedger.compute(1.0, 30.0, 28.0, 500.0, thisFull = true, previousFull = false).newCal)
        assertNull(FuelLedger.compute(1.0, 9.0, 8.0, 100.0, thisFull = true, previousFull = true).newCal)
    }

    @Test fun clampsToFifteenPercent() {
        assertEquals(1.15, FuelLedger.compute(1.0, 40.0, 20.0, 300.0, true, true).newCal!!, 1e-9)
        assertEquals(0.85, FuelLedger.compute(1.0, 10.0, 20.0, 300.0, true, true).newCal!!, 1e-9)
    }
}

class TripGradeTest {
    private fun row(km: Double, smooth: Int?, ha: Int = 0, hb: Int = 0, lug: Int = 0, l: Double = 1.0, start: Long = 0) =
        TripRow(start, 1200.0, km, l, 100.0, 60.0, 5.0, 10.0, 90.0, 0, 0, 0,
            harshAccel = ha, harshBrake = hb, lugging = lug, smooth = smooth)

    @Test fun scoreAndLetter() {
        assertEquals(94, TripGrade.score(row(5.0, 94)))
        assertEquals("A", TripGrade.letter(94))
        // 2 harsh + 1 lugging on a 5 km trip: 15 points off
        assertEquals(79, TripGrade.score(row(5.0, 94, ha = 1, hb = 1, lug = 1)))
        assertEquals("C", TripGrade.letter(79))
        // Same events over 40 km count a quarter as much
        assertEquals(90, TripGrade.score(row(40.0, 94, ha = 1, hb = 1, lug = 1)))
        // No motion sensor: start from 100
        assertEquals(100, TripGrade.score(row(5.0, null)))
        assertEquals("E", TripGrade.letter(10))
    }

    @Test fun usualKmlSkipsTheReportedTrip() {
        val h = listOf(row(10.0, 90, l = 1.0, start = 3), row(12.0, 90, l = 1.0, start = 2), row(14.0, 90, l = 1.0, start = 1))
        assertEquals(13.0, TripGrade.usualKml(h, exceptStart = 3)!!, 1e-9)
        assertNull(TripGrade.usualKml(h.take(1), exceptStart = 0))
    }
}
