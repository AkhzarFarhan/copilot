package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedVolumeTest {
    /** A head unit with 15 volume steps, looked at once a second. */
    private class Unit(var level: Int = 6, val max: Int = 15, val strength: Int = 3) {
        val v = SpeedVolume()
        var now = 0L
        var busy = false
        val moves = ArrayList<Int>()

        fun drive(kmh: Double?, seconds: Int) = repeat(seconds) {
            now += 1_000
            v.tick(now, kmh, level, max, busy, strength)?.let { level = it; moves += it }
        }
    }

    @Test fun louderWithSpeedAndBackAgain() {
        val u = Unit()
        u.drive(0.0, 5)
        assertEquals(6, u.level)
        u.drive(95.0, 20)
        assertEquals("three steps, one at a time", listOf(7, 8, 9), u.moves)
        u.drive(0.0, 20)
        assertEquals("back at the driver's own level", 6, u.level)
    }

    @Test fun oneStepAtATime() {
        val u = Unit()
        u.drive(0.0, 3)
        u.drive(120.0, 1)
        assertEquals(7, u.level)
        u.drive(120.0, 1)
        assertEquals("not a second one within 2 s", 7, u.level)
        u.drive(120.0, 1)
        assertEquals(8, u.level)
    }

    @Test fun aSteadySpeedAtABorderDoesNotPump() {
        val u = Unit()
        u.drive(0.0, 3)
        repeat(60) { u.drive(if (it % 2 == 0) 49.0 else 51.0, 3) }
        assertEquals("one step up and no more", listOf(7), u.moves)
    }

    @Test fun aManualChangeAlwaysWins() {
        val u = Unit()
        u.drive(0.0, 3)
        u.drive(95.0, 20)
        assertEquals(9, u.level)
        u.moves.clear()
        u.level = 4                                    // too loud: the driver turns it down at speed
        u.drive(95.0, 120)
        assertEquals("nothing turns it back", emptyList<Int>(), u.moves)
        assertEquals(4, u.level)
        u.level = 12
        u.drive(95.0, 120)
        assertEquals(12, u.level)
    }

    @Test fun nothingMovesDuringAnAlert() {
        val u = Unit()
        u.drive(0.0, 3)
        u.busy = true
        u.drive(120.0, 30)
        assertEquals(emptyList<Int>(), u.moves)
        u.busy = false
        u.drive(120.0, 1)
        assertEquals("nor right after it", emptyList<Int>(), u.moves)
        u.drive(120.0, 5)
        assertTrue(u.moves.isNotEmpty())
    }

    @Test fun aHeadUnitThatLowersTheMusicForAnAlertIsNoManualChange() {
        val u = Unit()
        u.drive(0.0, 3)
        u.drive(95.0, 20)
        u.busy = true
        u.level = 3
        u.drive(95.0, 4)
        u.level = 9
        u.busy = false
        u.drive(0.0, 30)
        assertEquals("still knows the driver's level", 6, u.level)
    }

    @Test fun mutedMusicStaysMutedAndTheTopIsTheTop() {
        val muted = Unit(level = 0)
        muted.drive(0.0, 3); muted.drive(120.0, 30)
        assertEquals(emptyList<Int>(), muted.moves)
        val loud = Unit(level = 14)
        loud.drive(0.0, 3); loud.drive(120.0, 30)
        assertEquals(listOf(15), loud.moves)
        loud.drive(0.0, 30)
        assertEquals(14, loud.level)
    }

    @Test fun lostSpeedCountsAsStandingAfterAWhile() {
        val u = Unit()
        u.drive(0.0, 3); u.drive(95.0, 20)
        u.drive(null, 5)
        assertEquals("a gap is no reason to move", 9, u.level)
        u.drive(null, 30)
        assertEquals(6, u.level)
    }

    @Test fun aRestartTakesTheAddedStepsBack() {
        val u = Unit()
        u.drive(0.0, 3); u.drive(95.0, 20)
        val again = Unit(level = 9)
        again.v.restore(u.v.applied, 9)
        again.drive(0.0, 30)
        assertEquals(6, again.level)
        val changed = Unit(level = 5)
        changed.v.restore(u.v.applied, 5)              // the head unit starts at a level of its own
        changed.drive(0.0, 30)
        assertEquals(5, changed.level)
    }

    @Test fun switchingOffGivesTheLevelBack() {
        val u = Unit()
        u.drive(0.0, 3); u.drive(95.0, 20)
        assertEquals(6, u.v.release(9))
        assertNull(u.v.release(6))
    }

    @Test fun finerVolumesGetMoreSteps() {
        val u = Unit(level = 20, max = 40, strength = 2)
        u.drive(0.0, 3); u.drive(95.0, 40)
        assertEquals("two fifteenths of 40", 25, u.level)
    }

    @Test fun knobTest() {
        val moves = KnobTest(0, 8)
        assertEquals(KnobTest.Result.WAITING, moves.look(5_000, 8))
        assertEquals(KnobTest.Result.MOVES, moves.look(6_000, 9))
        assertEquals("stays decided", KnobTest.Result.MOVES, moves.look(60_000, 8))
        val still = KnobTest(0, 8)
        assertEquals(15, still.secondsLeft(0))
        assertEquals(KnobTest.Result.STILL, still.look(15_000, 8))
    }
}
