package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class TrustedClockTest {
    private var elapsed = 1_000_000L
    private var unit = NOW
    private val clock = TrustedClock({ elapsed }, { unit })

    /** Real time passes: both clocks move. */
    private fun pass(ms: Long) { elapsed += ms; unit += ms }

    private fun fixes(time: Long, n: Int = 3) = repeat(n) { clock.onGps(time + it * 1000L, elapsed); pass(1000) }

    @Test fun usesTheHeadUnitUntilSomethingBetterIsKnown() {
        assertEquals(TrustedClock.Reading(NOW, TimeSource.UNIT), clock.read())
        assertEquals("head unit", clock.describe())
        unit = 1_262_304_000_000                                    // 1 Jan 2010, what a reset unit shows
        assertEquals(TimeSource.UNSET, clock.read().source)
        assertFalse(clock.read().known)
        assertEquals("head unit, not set", clock.describe())
    }

    @Test fun gpsCorrectsTheHeadUnitAndIgnoresItsJumps() {
        unit = NOW - 180_000
        fixes(NOW)
        assertEquals(TrustedClock.Reading(NOW + 3000, TimeSource.GPS), clock.read())
        assertEquals("GPS · head unit 3 min behind", clock.describe())
        unit = 1_262_304_000_000
        assertEquals(NOW + 3000, clock.now())
        pass(60_000)
        assertEquals(NOW + 63_000, clock.now())
        assertTrue(clock.describe(), clock.describe().endsWith("head unit 16 years behind"))
    }

    @Test fun aSingleOddFixChangesNothing() {
        fixes(NOW, n = 2)
        assertEquals(TimeSource.UNIT, clock.read().source)
        fixes(NOW + 5_000, n = 3)
        assertEquals(TimeSource.GPS, clock.read().source)
        val before = clock.now()
        clock.onGps(before + 7 * 86_400_000L, elapsed)
        clock.onGps(before, elapsed)
        clock.onGps(before + 7 * 86_400_000L, elapsed)
        assertEquals(before, clock.now())
        // Three that agree with each other do count: a clock that was wrong since the last sleep.
        fixes(before + 600_000)
        assertEquals(before + 603_000, clock.now())
    }

    @Test fun aLateFixIsNotMistakenForALateClock() {
        repeat(3) { clock.onGps(NOW, elapsed); }
        pass(4_000)
        repeat(3) { clock.onGps(NOW, elapsed - 4_000) }              // delivered 4 s after it was taken
        assertEquals(NOW + 4_000, clock.now())
        // A unit that doesn't say when the fix was taken: now is the best guess.
        val c = TrustedClock({ elapsed }, { unit })
        repeat(3) { c.onGps(NOW, 0) }
        assertEquals(NOW, c.now())
    }

    @Test fun gpsWeekRolloverIsRepaired() {
        fixes(NOW - 1024L * 7 * 86_400_000)
        assertEquals(TrustedClock.Reading(NOW + 3000, TimeSource.GPS), clock.read())
    }

    @Test fun gpsTimeThatIsOnlyTheHeadUnitsResetClockIsIgnored() {
        unit = 1_262_304_000_000
        repeat(5) { clock.onGps(unit, elapsed); pass(1000) }
        assertEquals(TimeSource.UNSET, clock.read().source)
        repeat(5) { clock.onGps(0, elapsed); pass(1000) }            // no time at all
        assertEquals(TimeSource.UNSET, clock.read().source)
    }

    @Test fun phoneHelpsWithoutGps() {
        unit = 1_262_304_000_000
        clock.onPhone(1_262_304_000_000)                             // a phone can be wrong too
        assertEquals(TimeSource.UNSET, clock.read().source)
        clock.onPhone(NOW)
        pass(10_000)
        assertEquals(TrustedClock.Reading(NOW + 10_000, TimeSource.PHONE), clock.read())
        fixes(NOW + 10_500)
        assertEquals(TimeSource.GPS, clock.read().source)
    }

    @Test fun phoneAndHeadUnitTogetherBeatAWrongGpsDate() {
        fixes(NOW + 40L * 86_400_000)
        assertEquals(TimeSource.GPS, clock.read().source)
        clock.onPhone(unit + 20_000)
        assertEquals(TrustedClock.Reading(unit + 20_000, TimeSource.PHONE), clock.read())
        // But a wrong phone alone does not beat GPS.
        val c = TrustedClock({ elapsed }, { unit - 900_000 })
        repeat(3) { c.onGps(NOW, elapsed) }
        c.onPhone(NOW + 3_600_000)
        assertEquals(TimeSource.GPS, c.read().source)
    }

    @Test fun showsTimesInThePhonesZoneOrAsTheHeadUnitsClockDoes() {
        val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
        fun offset(z: TimeZone) = z.getOffset(NOW) / 60_000
        assertSame(shanghai, TrustedClock.zone(shanghai, null, 0, NOW))
        assertEquals("Asia/Kolkata", TrustedClock.zone(shanghai, "Asia/Kolkata", 0, NOW).id)
        assertSame(shanghai, TrustedClock.zone(shanghai, "Moon/Base", 0, NOW))
        // Indian time typed into a unit set to Shanghai: its clock runs 2.5 h behind the true time.
        assertEquals(330, offset(TrustedClock.zone(shanghai, null, -9_000_000L - 40_000, NOW)))
        // An ordinary wrong clock (7 min, or years) keeps the unit's zone.
        assertSame(shanghai, TrustedClock.zone(shanghai, null, 420_000, NOW))
        assertSame(shanghai, TrustedClock.zone(shanghai, null, -500_000_000_000, NOW))
    }

    private companion object { const val NOW = 1_798_365_600_000L }  // 27 Dec 2026
}
