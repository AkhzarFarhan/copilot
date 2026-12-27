package com.copilot.amaze.engine

import com.copilot.amaze.core.Place
import com.copilot.amaze.core.Telemetry
import com.copilot.amaze.core.TimeSource
import com.copilot.amaze.core.TripBook
import com.copilot.amaze.core.TripRow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor

class TripSaverTest {
    @get:Rule val tmp = TemporaryFolder()

    private class PowerCut : RuntimeException()

    /** Writes at once, until the power goes. */
    private class Disk(private var writesLeft: Int = Int.MAX_VALUE, private val after: () -> Unit = {}) : Executor {
        var writes = 0
        override fun execute(r: Runnable) {
            if (writesLeft-- <= 0) throw PowerCut()
            writes++
            r.run()
            after()
        }
    }

    /** What a restart would find now: km by trip, from trips.csv and the trip book. */
    private fun onDisk(dir: File): Map<String, Double> {
        val s = Store(dir)
        val open = s.read(s.tripBookFile)?.let { TripBook().apply { load(it) }.current() }
        return (s.trips() + listOfNotNull(open)).groupBy { it.key }.mapValues { (_, r) -> r.maxOf { it.km } }.filterValues { it >= 0.1 }
    }

    /** One run of the app on the files in [dir]. */
    private inner class App(dir: File, disk: Executor = Disk()) {
        val sent = ArrayList<TripRow>()
        val store = Store(dir, disk)
        val book: TripBook = TripBook { saver.finished(it) }
        val saver: TripSaver = TripSaver(store, book, { 40_000.0 }) { sent += it }

        init { saver.load() }

        fun boot(n: Long, again: Boolean = false) = book.onBootInfo(n, tripRestored = false, again = again)

        /** One telemetry line with the ESP32's trip counters, [s] seconds into the test. */
        fun line(s: Int, km: Double, spd: Double = 40.0) {
            val o = JSONObject().put("trip_km", km).put("trip_l", km / 18).put("trip_rs", km * 6).put("spd", spd).put("idle_s", 0)
            book.onTelemetry(Telemetry.from(o), s * 1000L, T0 + s * 1000L, "d", 105.0, 90.0, 2000.0)
            saver.tick(s * 1000L, stopped = spd == 0.0)
        }

        fun engineOff() {
            book.onDataLost()
            saver.flush()
        }
    }

    /** Drives [km] in steps of 0.2 km, 10 s each. */
    private fun App.drive(boot: Long, from: Int, km: Double, engineOff: Boolean = true) {
        boot(boot)
        var s = from
        var d = 0.0
        while (d < km - 1e-9) {
            d += 0.2
            s += 10
            line(s, d)
        }
        if (engineOff) {
            line(s + 1, d, spd = 0.0)
            engineOff()
        }
    }

    @Test fun aPowerCutAtAnyPointLosesNothingThatWasSaved() {
        val scenario: App.() -> Unit = {
            drive(1, 0, 2.0)
            drive(2, 5_000, 3.0, engineOff = false)      // ends with the next start, without an engine-off save
            drive(3, 9_000, 4.0, engineOff = false)
            line(9_300, 0.2)                             // or with "Reset trip" while driving
            line(9_330, 0.6)
            drive(4, 12_000, 1.4)
        }
        val complete = tmp.newFolder()
        val total = Disk().also { App(complete, it).scenario() }.writes
        assertEquals(listOf(1.4, 0.6, 4.0, 3.0, 2.0), Store(complete).trips().map { Math.round(it.km * 10) / 10.0 })

        for (cut in 0..total) {
            val dir = tmp.newFolder()
            val saved = HashMap<String, Double>()
            val check = {
                val now = onDisk(dir)
                for ((trip, km) in saved) assertTrue("write $cut: $trip had $km km, now ${now[trip]}", (now[trip] ?: 0.0) >= km - 0.01)
                saved.putAll(now)
            }
            try {
                App(dir, Disk(cut, check)).scenario()
            } catch (_: PowerCut) {
            }
            // The next start: the ESP32 lost its power too, so a new trip begins.
            App(dir, Disk(after = check)).drive(9, 20_000, 1.0)
            val rows = Store(dir).trips()
            assertEquals("cut $cut: every trip once", rows.size, rows.map { it.key }.toSet().size)
            assertEquals("cut $cut: all saved trips and the new one", saved.keys, rows.map { it.key }.toSet())
        }
    }

    @Test fun aUsbDropThatLeavesTheEsp32RunningDoesNotSplitTheTrip() {
        val dir = tmp.newFolder()
        val a = App(dir)
        a.boot(7)
        a.line(0, 0.0)
        a.line(100, 1.0)
        a.engineOff()                         // the cable moved
        a.boot(7, again = true)               // the ESP32 repeats its BOOT line on request
        a.line(130, 1.4)
        a.engineOff()
        // The same with the app restarting in between.
        val b = App(dir)
        b.boot(7, again = true)
        b.line(200, 2.5)
        b.engineOff()
        val rows = Store(dir).trips()
        assertEquals(1, rows.size)
        assertEquals(2.5, rows[0].km, 0.001)
        assertEquals(200.0, rows[0].durationS, 0.5)
        assertEquals(40_000.0, rows[0].totalKm!!, 0.0)
    }

    @Test fun theRunningTripIsSavedEvery15SecondsAndAtEachStop() {
        val dir = tmp.newFolder()
        fun savedKm() = Store(dir).let { s -> s.read(s.tripBookFile) }?.let { TripBook().apply { load(it) }.current()?.km } ?: 0.0
        val a = App(dir)
        a.line(0, 0.0)
        a.line(5, 0.2)
        assertEquals(0.0, savedKm(), 0.0)
        a.line(15, 0.4)
        assertEquals(0.4, savedKm(), 1e-9)
        a.line(20, 0.5, spd = 0.0)
        assertEquals(0.5, savedKm(), 1e-9)
        assertFalse("trips.csv waits for the engine to go off", File(dir, "trips.csv").exists())
        assertEquals(0.5, a.store.trips().single().km, 1e-9)       // but every screen has it
        a.engineOff()
        assertEquals(0.5, Store(dir).trips().single().km, 1e-9)
    }

    @Test fun aTripThatMissedItsEngineOffSaveIsCompletedAtTheNextStart() {
        val dir = tmp.newFolder()
        App(dir).apply { line(0, 0.0); line(20, 3.0) }           // then the power went
        val b = App(dir)
        assertEquals(3.0, b.saver.history.single().km, 1e-9)
        assertEquals(3.0, Store(dir).trips().single().km, 1e-9)
        assertEquals(1, b.sent.size)
        assertEquals("the phone already has it", 0, App(dir).sent.size)
    }

    @Test fun anEmptyTripsFileFallsBackToThePreviousCopy() {
        val dir = tmp.newFolder()
        App(dir).apply { drive(1, 0, 2.0); drive(2, 5_000, 3.0) }
        File(dir, "trips.csv").writeText("")
        val rows = App(dir).saver.history
        assertEquals(listOf(3.0, 2.0), rows.map { Math.round(it.km * 10) / 10.0 })
    }

    @Test fun drivesStayInDrivingOrderWhenTheClockGoesBackYears() {
        val dir = tmp.newFolder()
        val real = 1_798_365_600_000
        val reset = 1_262_304_000_000
        fun App.go(boot: Long, from: Long, wall: Long, source: TimeSource, km: Double) {
            boot(boot)
            for (i in 0..10) {
                val o = JSONObject().put("trip_km", km * i / 10).put("trip_l", km * i / 180).put("spd", 40.0)
                book.onTelemetry(Telemetry.from(o), from + i * 60_000L, wall + i * 60_000L, "d", 105.0, 90.0, 2000.0, source)
                saver.tick(from + i * 60_000L)
            }
            engineOff()
        }
        val a = App(dir)
        a.go(1, 0, real, TimeSource.GPS, 5.0)
        a.go(2, 7_200_000, reset, TimeSource.UNSET, 6.0)             // the battery was changed
        val b = App(dir)
        assertEquals(listOf(6.0, 5.0), b.saver.history.map { it.km })
        assertEquals(listOf(600.0, 600.0), b.saver.history.map { it.durationS })
        assertEquals(listOf(reset, real), b.saver.history.map { it.startWallMs })
        // Next key-on, now with GPS: the second drive gets its true date and stays one drive, second in order.
        b.go(3, 10_800_000, real + 10_800_000, TimeSource.GPS, 7.0)
        val rows = Store(dir).trips()
        assertEquals(listOf(7.0, 6.0, 5.0), rows.map { it.km })
        assertEquals(listOf(real + 10_800_000, real + 7_200_000, real), rows.map { it.startWallMs })
        assertEquals("the phone gets the corrected drive under the same name", rows[1].key, b.sent.last { it.km == 6.0 }.key)
    }

    @Test fun fillsAreAppendedAndSeenAtOnce() {
        val dir = tmp.newFolder()
        val f = Store.Fill(1765650000000, 30.12, 103.45, 512.3, true, 17.01, 1.0213, 40722.9)
        val s = Store(dir, Disk())
        s.appendFill(f)
        s.appendFill(f.copy(wallMs = f.wallMs + 1, full = false))
        assertEquals(2, s.fills().size)
        assertEquals(s.fills(), Store(dir).fills())
        assertEquals(3, s.fillsExport().trim().lines().size)
    }

    @Test fun writesReachTheDiskInOrderAndOnlyTheNewestOfEachFile() {
        val dir = tmp.newFolder()
        val tasks = ArrayDeque<Runnable>()
        val s = Store(dir) { tasks += it }
        val row = TripRow(1, 60.0, 5.0, 0.3, 30.0, 0.0, 0.0, 0.0, null, 0, 0, 0)
        s.save(s.tripBookFile, """{"n":1}""")
        s.putTrip(row, toDisk = true)
        s.save(s.tripBookFile, """{"n":2}""")
        tasks.removeFirst().run()
        assertTrue("the finished trip is safe before the book moves on", s.tripsFile.exists() && !s.tripBookFile.exists())
        tasks.removeFirst().run()
        assertEquals("""{"n":2}""", s.read(s.tripBookFile))
        tasks.removeFirst().run()
        assertTrue(tasks.isEmpty())
    }

    private val full = TripRow(1, 60.0, 5.0, 0.3, 30.0, 0.0, 0.0, 0.0, 91.0, 0, 0, 0, smooth = 80, peakBrakeG = 0.3, peakCornerG = 0.2,
        tid = "3f9c0b7a51de", clock = TimeSource.GPS, from = Place(12.97123, 77.59456), to = Place(-33.8688, 151.2093))

    @Test fun tripsComeBackAsTheyWereSaved() {
        val dir = tmp.newFolder()
        Store(dir, Disk()).putTrip(full, toDisk = true)
        assertEquals(full, Store(dir).trips().single())
        // Rows from before each group of columns was added
        val line = Store.tripLine(full).split(',')
        for (columns in listOf(12, 13, 20, 22)) {
            val old = Store.parseTrip(line.take(columns).joinToString(","))!!
            assertEquals(5.0, old.km, 0.0)
            assertEquals(null, old.from)
            assertEquals(if (columns < 22) "1" else "3f9c0b7a51de", old.key)
        }
        assertEquals(null, Store.parseTrip(Store.tripLine(full.copy(to = null)))!!.to)
    }

    @Test fun theExportNamesEveryColumnAndNoPlace() {
        val s = Store(tmp.newFolder(), Disk())
        s.putTrip(full, toDisk = false)
        val lines = s.tripsExport().trim().lines()
        assertEquals(2, lines.size)
        assertEquals(lines[0].split(',').size, lines[1].split(',').size)
        for (n in listOf("12.97", "77.59", "33.86", "151.20")) {
            assertFalse(lines[1], lines[1].contains(n))
            assertFalse("nor does the phone get it", com.copilot.amaze.carlink.CarLink.trip(full).data.toString().contains(n))
        }
    }

    private companion object { const val T0 = 1_800_000_000_000L }
}
