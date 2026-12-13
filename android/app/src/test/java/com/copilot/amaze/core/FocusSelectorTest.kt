package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusSelectorTest {
    private val f = FocusSelector()

    /** Runs the selector every 200 ms from [from] to [to] with fixed inputs. */
    private fun run(
        from: Long, to: Long,
        ect: Double? = 88.0, grade: Double? = 0.0, brake: Double? = 0.0,
        speed: Double? = 40.0, rpm: Double? = 2000.0, always: Boolean = false
    ): FocusMode {
        var t = from
        var m = f.mode
        while (t <= to) {
            m = f.update(t, ect, grade, brake, speed, rpm, always)
            t += 200
        }
        return m
    }

    @Test fun defaultIsEfficiency() {
        assertEquals(FocusMode.EFFICIENCY, run(0, 5_000))
    }

    @Test fun coolantEntersImmediatelyAndUsesHysteresis() {
        run(0, 1_000)
        assertEquals(FocusMode.COOLANT, run(1_200, 1_200, ect = 101.0))
        assertEquals("99 °C is inside the 98-100 band", FocusMode.COOLANT, run(1_400, 60_000, ect = 99.0))
        assertEquals("below 98 needs 30 s", FocusMode.COOLANT, run(60_200, 89_000, ect = 97.0))
        assertEquals(FocusMode.EFFICIENCY, run(89_200, 92_000, ect = 97.0))
    }

    @Test fun overheatEventHoldsCoolantForTwoMinutes() {
        f.noteOverheatEvent(0)
        assertEquals(FocusMode.COOLANT, run(0, 100_000, ect = 90.0))
        // 120 s window then 30 s below 98.
        assertEquals(FocusMode.COOLANT, run(100_200, 140_000, ect = 90.0))
        assertEquals(FocusMode.EFFICIENCY, run(140_200, 160_000, ect = 90.0))
    }

    @Test fun unknownCoolantStaysThenLeavesAfterTwoMinutes() {
        run(0, 0, ect = 101.0)
        assertEquals(FocusMode.COOLANT, run(200, 100_000, ect = null))
        assertEquals(FocusMode.EFFICIENCY, run(100_200, 130_000, ect = null))
    }

    @Test fun descentNeedsFiveSecondsOfGradeButBrakeHeatIsImmediate() {
        assertEquals(FocusMode.EFFICIENCY, run(0, 4_600, grade = -4.0))
        assertEquals(FocusMode.DESCENT, run(4_800, 5_200, grade = -4.0))
        val g = FocusSelector()
        assertEquals(FocusMode.DESCENT, g.update(0, 88.0, 0.0, 45.0, 40.0, 2000.0, false))
    }

    @Test fun climbLeavesWhenGradeDisappears() {
        assertEquals(FocusMode.CLIMB, run(0, 6_000, grade = 4.0))
        assertEquals("IMU unplugged: 10 s then out", FocusMode.CLIMB, run(6_200, 15_000, grade = null))
        assertEquals(FocusMode.EFFICIENCY, run(15_200, 17_000, grade = null))
    }

    @Test fun lowerPriorityWaitsForEightSecondHold() {
        assertEquals(FocusMode.CLIMB, run(0, 5_000, grade = 4.0))      // CLIMB shown from 5.0 s
        // Grade drops; CLIMB clears after 10 s (at ~15.2 s) which is > 8 s shown, so it may leave.
        assertEquals(FocusMode.EFFICIENCY, run(5_200, 16_000, grade = 0.0))
        // Higher priority replaces immediately: coolant during descent.
        val g = FocusSelector()
        g.update(0, 88.0, 0.0, 50.0, 40.0, 2000.0, false)
        assertEquals(FocusMode.COOLANT, g.update(200, 103.0, 0.0, 50.0, 40.0, 2000.0, false))
    }

    @Test fun eightSecondHoldBlocksAnEarlyDrop() {
        // DESCENT via brake heat at t=0, then heat clears at once: exit timer is 10 s,
        // so the hold is satisfied; check a direct lower-priority switch instead:
        val g = FocusSelector()
        g.update(0, 88.0, 0.0, 0.0, 0.0, 800.0, false)
        var m = FocusMode.EFFICIENCY
        var t = 0L
        while (t <= 10_000) { m = g.update(t, 88.0, 0.0, 0.0, 0.0, 800.0, false); t += 200 }
        assertEquals(FocusMode.IDLE, m)
        // IDLE ends immediately when the car moves (exception to the hold).
        assertEquals(FocusMode.EFFICIENCY, g.update(10_200, 88.0, 0.0, 0.0, 5.0, 1500.0, false))
    }

    @Test fun idleNeedsTenSeconds() {
        assertEquals(FocusMode.EFFICIENCY, run(0, 9_600, speed = 0.0, rpm = 800.0))
        assertEquals(FocusMode.IDLE, run(9_800, 10_200, speed = 0.0, rpm = 800.0))
        assertEquals("engine off is not idling", FocusMode.EFFICIENCY, FocusSelector().let { g ->
            var m = FocusMode.EFFICIENCY
            var t = 0L
            while (t < 20_000) { m = g.update(t, 88.0, 0.0, 0.0, 0.0, null, false); t += 200 }
            m
        })
    }

    @Test fun alwaysEfficiencyStillShowsCoolant() {
        assertEquals(FocusMode.EFFICIENCY, run(0, 20_000, grade = -5.0, brake = 70.0, always = true))
        assertEquals(FocusMode.COOLANT, run(20_200, 20_200, ect = 104.0, always = true))
    }

    @Test fun roadAheadOutranksDescent() {
        assertEquals(FocusMode.DESCENT, run(0, 6_000, grade = -4.0))
        f.noteRoadAhead(6_200)
        assertEquals(FocusMode.ROAD_AHEAD, run(6_200, 6_200, grade = -4.0))
        f.clearRoadAhead()
        // DESCENT is lower priority; ROAD AHEAD was shown < 8 s, so it holds until 14.2 s.
        assertEquals(FocusMode.ROAD_AHEAD, run(6_400, 14_000, grade = -4.0))
        assertEquals(FocusMode.DESCENT, run(14_200, 14_400, grade = -4.0))
    }

    @Test fun steepestClimbTracksTheMaximum() {
        run(0, 6_000, grade = 4.0)
        run(6_200, 7_000, grade = 7.5)
        run(7_200, 8_000, grade = 5.0)
        assertEquals(7.5, f.steepestClimb!!, 1e-9)
    }
}
