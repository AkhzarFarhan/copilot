package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NightChooserTest {
    private val n = NightChooser()

    @Test
    fun settingWins() {
        n.headlights(true, 0)
        assertFalse(n.night("light", systemNight = true, sunDown = true))
        assertTrue(n.night("dark", systemNight = false, sunDown = false))
    }

    @Test
    fun withoutTheHeadlightWireItFollowsTheSunAndTheHeadUnit() {
        n.headlights(null, 0)
        assertNull(n.lights)
        assertFalse(n.night("auto", systemNight = false, sunDown = false))
        assertFalse(n.night("auto", systemNight = false, sunDown = null))
        assertTrue(n.night("auto", systemNight = false, sunDown = true))
        assertTrue(n.night("auto", systemNight = true, sunDown = false))
    }

    @Test
    fun theFirstHeadlightReportCountsAtOnce() {
        n.headlights(null, 0)
        n.headlights(true, 200)
        assertTrue(n.night("auto", systemNight = false, sunDown = false))
    }

    /** The screen asks five times a second; a switch must come within 2 seconds, once. */
    @Test
    fun aSwitchComesOnceWithinTwoSeconds() {
        var t = 0L
        n.headlights(false, t)
        var changes = 0
        var changedAt = -1L
        var last = false
        while (t < 10_000) {
            t += 200
            n.headlights(t >= 3_000, t)
            val now = n.night("auto", systemNight = false, sunDown = false)
            if (now != last) { changes++; changedAt = t }
            last = now
        }
        assertEquals(1, changes)
        assertTrue("took ${changedAt - 3_000} ms", changedAt - 3_000 in 0..2_000)
    }

    @Test
    fun flashingTheLightsDoesNothing() {
        var t = 0L
        n.headlights(false, t)
        repeat(60) { i ->
            t += 200
            n.headlights((i / 3) % 2 == 0, t)      // 0.6 s on, 0.6 s off
            assertFalse(n.night("auto", systemNight = false, sunDown = false))
        }
    }

    /** Driving at night with the lights off for a moment must not turn the screen white. */
    @Test
    fun lightsOffNeverMakesItDayAfterSunset() {
        n.headlights(false, 0)
        n.headlights(false, 5_000)
        assertTrue(n.night("auto", systemNight = false, sunDown = true))
    }

    @Test
    fun anEsp32ThatFallsSilentHandsBackToTheSun() {
        n.headlights(true, 0)
        n.headlights(null, 1_000)
        assertEquals(true, n.lights)
        n.headlights(null, 2_600)
        assertNull(n.lights)
        assertFalse(n.night("auto", systemNight = false, sunDown = false))
    }
}
