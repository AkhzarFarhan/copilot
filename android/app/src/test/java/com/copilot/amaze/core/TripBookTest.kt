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

    /** Telemetry at [now] (monotonic) and [wall], [km] into the ESP32's trip. */
    private fun TripBook.at(now: Long, wall: Long, km: Double, source: TimeSource = TimeSource.UNIT) =
        onTelemetry(t(km, km / 15), now, wall, "d", 105.0, null, null, source)

    @Test fun aClockThatJumpsByYearsChangesNeitherTheLengthNorTheName() {
        val reset = 1_262_304_000_000                                // 1 Jan 2010
        val real = 1_798_365_600_000                                 // 27 Dec 2026
        book.at(1_000, reset, 0.1, TimeSource.UNSET)
        val name = book.current()!!.key
        book.at(301_000, reset + 300_000, 3.0, TimeSource.UNSET)
        assertEquals(TimeSource.UNSET, book.current()!!.clock)

        book.at(601_000, real, 6.0, TimeSource.GPS)                  // GPS found: 16 years forward
        fun check(r: TripRow, seconds: Double) {
            assertEquals(name, r.key)
            assertEquals(seconds, r.durationS, 0.0)
            assertEquals(real - 600_000, r.startWallMs)
            assertEquals(TimeSource.GPS, r.clock)
        }
        check(book.current()!!, 600.0)

        // The app restarts and has only the reset clock for a while: the good start stays.
        val again = TripBook().apply { load(book.toJson()) }
        again.at(661_000, reset + 660_000, 6.5, TimeSource.UNSET)
        check(again.current()!!, 660.0)
        // Somebody sets the head unit's clock, still nothing moves.
        again.at(721_000, real - 86_400_000, 7.0, TimeSource.UNIT)
        check(again.current()!!, 720.0)
        assertEquals(720.0, again.view(721_000, "d", 105.0).tripSeconds, 0.0)
    }

    @Test fun settingTheHeadUnitsClockMovesTheStartWithIt() {
        book.at(0, 1_000_000_000, 0.1)
        book.at(60_000, 1_000_060_000 - 3_600_000, 1.0)              // one hour back
        assertEquals(1_000_000_000 - 3_600_000, book.current()!!.startWallMs)
        assertEquals(60.0, book.current()!!.durationS, 0.0)
        book.at(120_000, 1_000_120_000 - 3_600_000 + 5_000, 2.0)     // a few seconds are not worth a new date
        assertEquals(1_000_000_000 - 3_600_000, book.current()!!.startWallMs)
    }

    @Test fun aHeadUnitRestartDuringTheDriveCountsItsPauseOnlyIfThatMakesSense() {
        fun restarted(wallAfter: Long): TripRow {
            val before = TripBook(boot = 7).apply { at(500_000, 1_000_000_000, 0.1); at(560_000, 1_000_060_000, 1.0) }
            return TripBook(boot = 8).apply {
                load(before.toJson())
                at(900_000, wallAfter, 1.5)                          // a later monotonic time, but of another boot
                at(910_000, wallAfter + 10_000, 1.6)
            }.current()!!
        }
        assertEquals(60.0 + 90 + 10, restarted(1_000_150_000).durationS, 0.0)
        assertEquals(60.0 + 10, restarted(1_000_060_000 - 500_000_000_000).durationS, 0.0)
        assertEquals(60.0 + 10, restarted(1_000_060_000 + 500_000_000_000).durationS, 0.0)
    }

    @Test fun aDriveThatWasRunningWhenTheAppWasUpdatedKeepsItsIdentity() {
        // As an older version saved it: no name, no length, no monotonic time.
        val old = """{"v":1,"boots":5,"pending":false,"day":"d","last":{"km":4.0,"l":0.27,"rs":28,"cut":0,"idle":0,"clutch":0},
            "row":{"start":1765600000000,"lastWall":1765600600000,"km":4.0,"l":0.27,"rs":28,"idle":0,"clutch":0}}"""
        val b = TripBook { finished += it }.apply { load(old) }
        assertEquals("1765600000000", b.current()!!.key)
        assertEquals(600.0, b.current()!!.durationS, 0.0)
        b.at(50_000, 1_765_600_660_000, 4.5)
        b.at(110_000, 1_798_365_600_000, 5.0, TimeSource.GPS)
        assertEquals("1765600000000", b.current()!!.key)             // the phone already knows it by its start
        assertEquals(1_765_600_000_000, b.current()!!.startWallMs)
        assertEquals(720.0, b.current()!!.durationS, 0.0)
        assertNull(b.current()!!.clock)
    }

    @Test fun aDriveThatEndedBeforeTheTimeWasKnownIsDatedAfterwards() {
        val real = 1_798_365_600_000
        book.at(0, 1_262_304_000_000, 0.1, TimeSource.UNSET)
        book.at(900_000, 1_262_304_900_000, 8.0, TimeSource.UNSET)
        book.onBootInfo(2, tripRestored = false, again = false)      // parked for an hour, then key-on with GPS
        book.at(4_500_000, real, 0.1, TimeSource.GPS)
        val r = finished.single()
        assertEquals(real - 4_500_000, r.startWallMs)
        assertEquals(900.0, r.durationS, 0.0)
        assertEquals(TimeSource.GPS, r.clock)
        assertTrue(r.key != book.current()!!.key)
    }

    @Test fun linesBetweenKeyOnAndTheFirstNumbersBelongToNoDrive() {
        book.at(0, 0, 0.1)
        book.at(60_000, 60_000, 2.0)
        book.onBootInfo(2, tripRestored = false, again = false)
        val noNumbers = t(0.0, 0.0).copy(tripKm = null)
        book.onTelemetry(noNumbers, 7_200_000, 7_200_000, "d", 105.0, 40.0, 900.0)
        assertEquals(60.0, book.current()!!.durationS, 0.0)
        assertEquals(7_140_000L, book.sinceLast(7_200_000, 7_200_000))
        book.at(7_201_000, 7_201_000, 0.0)
        assertEquals(60.0, finished.single().durationS, 0.0)
        assertEquals(7_201_000, book.current()!!.startWallMs)
    }

    @Test fun todayIsNotResetWhileTheDateIsUnknown() {
        repeat(6) { book.onTelemetry(t(1.0, 0.1, idle = it * 10.0, spd = 0.0), it * 200L, 0, "20261227", 100.0, null, 800.0) }
        assertEquals(50.0, book.view(1_000, "", 100.0).todayIdleSeconds, 0.0)
        assertEquals(50.0, book.view(1_200, "20261227", 100.0).todayIdleSeconds, 0.0)
        assertEquals(0.0, book.view(1_400, "20261228", 100.0).todayIdleSeconds, 0.0)
    }

    // About 1 km apart, along one road
    private val home = Place(12.97000, 77.59000)
    private val oneKm = Place(12.97905, 77.59000)
    private val fiveKm = Place(13.01523, 77.59000)

    private fun TripBook.fix(p: Place, now: Long, acc: Double? = 8.0) = onFix(p.lat, p.lon, acc, now)

    @Test fun aDriveHasThePlacesWhereItBeganAndEnded() {
        book.fix(home, 0)                                            // before the engine runs
        book.at(20_000, 0, 0.0)
        assertEquals(home, book.current()!!.from)
        book.at(100_000, 0, 1.0)
        book.fix(oneKm, 100_500)
        book.fix(fiveKm, 101_000, acc = 120.0)                       // too vague to count
        book.fix(fiveKm, 400_000)                                    // engine off, and carried elsewhere
        assertEquals(home, book.current()!!.from)
        assertEquals(oneKm, book.current()!!.to)
        val again = TripBook().apply { load(book.toJson()) }
        assertEquals(home, again.current()!!.from)
        assertEquals(oneKm, again.current()!!.to)
    }

    @Test fun aLateGpsFixStillFindsTheStartWhereTheCarWasParked() {
        fun secondDrive(firstEndsAt: Place?, kmBeforeTheFix: Double, fix: Place): TripRow {
            val b = TripBook()
            b.at(0, 0, 0.0)
            b.at(60_000, 0, 2.0)
            firstEndsAt?.let { b.fix(it, 60_500) }
            b.onBootInfo(2, tripRestored = false, again = false)
            val restarted = TripBook().apply { load(b.toJson()) }
            restarted.at(9_000_000, 0, 0.0)
            restarted.at(9_060_000, 0, kmBeforeTheFix)
            restarted.fix(fix, 9_060_500)
            return restarted.current()!!
        }
        assertEquals("early enough to be the start itself", oneKm, secondDrive(home, 0.2, oneKm).from)
        assertEquals("1.1 km driven, 1 km away: it was parked at home", home, secondDrive(home, 1.1, oneKm).from)
        assertNull("5 km away after 1.1 km: it was moved without the app", secondDrive(home, 1.1, fiveKm).from)
        assertNull("nobody knows where it was parked", secondDrive(null, 1.1, oneKm).from)
        assertEquals(fiveKm, secondDrive(home, 1.1, fiveKm).to)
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
        assertEquals(13.0, TripGrade.usualKml(h, exceptKey = "3")!!, 1e-9)
        assertNull(TripGrade.usualKml(h.take(1), exceptKey = "0"))
    }
}
