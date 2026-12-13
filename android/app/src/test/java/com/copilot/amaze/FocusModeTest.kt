package com.copilot.amaze

import com.copilot.amaze.state.FocusMode
import com.copilot.amaze.state.FocusModeSelector
import com.copilot.amaze.state.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class FocusModeTest {
    private fun snap(
        coolant: Double? = 88.0,
        grade: Double? = 0.0,
        brake: Double? = 0.0,
        speed: Double? = 42.0,
        rpm: Double? = 2200.0,
        gear: Int? = 3
    ) = Snapshot(
        nowElapsedMs = 0,
        esp32Connected = true,
        obdConnected = true,
        gear = gear,
        speedCorrected = speed,
        grade = grade,
        brakeIndex = brake,
        coolant = coolant,
        rpm = rpm
    )

    @Test
    fun coolantPreemptsImmediatelyAndClearsAfterThirtySeconds() {
        val selector = FocusModeSelector()
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(), 0))
        assertEquals(FocusMode.COOLANT, selector.update(snap(coolant = 104.0), 1000))
        assertEquals(FocusMode.COOLANT, selector.update(snap(coolant = 97.0), 2000))
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(coolant = 97.0), 33000))
    }

    @Test
    fun descentNeedsFiveSecondsAndHigherPriorityWaitsEightSeconds() {
        val selector = FocusModeSelector()
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(), 0))
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(grade = -4.0), 1000))
        assertEquals(FocusMode.DESCENT, selector.update(snap(grade = -4.0), 7000))
        assertEquals(FocusMode.DESCENT, selector.update(snap(grade = 4.0), 8000))
        assertEquals(FocusMode.CLIMB, selector.update(snap(grade = 4.0), 19000))
    }

    @Test
    fun idleNeedsTenSecondsAndAlwaysEfficiencySuppressesNonCoolant() {
        val selector = FocusModeSelector()
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(speed = 0.0, rpm = 800.0), 0))
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(speed = 0.0, rpm = 800.0), 9000))
        assertEquals(FocusMode.IDLE, selector.update(snap(speed = 0.0, rpm = 800.0), 11000))
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(speed = 10.0, rpm = 1500.0), 12000))

        val always = FocusModeSelector { true }
        assertEquals(FocusMode.EFFICIENCY, always.update(snap(grade = -5.0, brake = 70.0), 0))
        assertEquals(FocusMode.COOLANT, always.update(snap(coolant = 101.0, grade = -5.0, brake = 70.0), 1000))
    }

    @Test
    fun missingGradeNeverEntersDescentOrClimb() {
        val selector = FocusModeSelector()
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(grade = null), 0))
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(grade = null), 20000))
    }

    @Test
    fun coolantHoldsBetween98And100InsteadOfFlipping() {
        val selector = FocusModeSelector()
        selector.update(snap(), 0)
        assertEquals(FocusMode.COOLANT, selector.update(snap(coolant = 101.0), 1000))
        // 99 °C is below the 100 °C entry line but above the 98 °C exit line.
        for (t in 2000L..120_000L step 1000L) {
            assertEquals("at $t ms", FocusMode.COOLANT, selector.update(snap(coolant = 99.0), t))
        }
        assertEquals(FocusMode.COOLANT, selector.update(snap(coolant = 100.5), 121_000))
        // Below 98 °C for 30 s leaves.
        assertEquals(FocusMode.COOLANT, selector.update(snap(coolant = 97.5), 122_000))
        assertEquals(FocusMode.COOLANT, selector.update(snap(coolant = 97.5), 151_000))
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(coolant = 97.5), 152_000))
    }

    @Test
    fun coolantTimerRestartsIfItClimbsBackAbove98() {
        val selector = FocusModeSelector()
        selector.update(snap(coolant = 104.0), 0)
        selector.update(snap(coolant = 97.0), 1000)
        selector.update(snap(coolant = 98.5), 20_000)
        assertEquals(FocusMode.COOLANT, selector.update(snap(coolant = 97.0), 21_000))
        assertEquals(FocusMode.COOLANT, selector.update(snap(coolant = 97.0), 40_000))
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(coolant = 97.0), 51_000))
    }

    @Test
    fun climbLeavesWhenImuStopsReportingGrade() {
        val selector = FocusModeSelector()
        selector.update(snap(grade = 4.0), 0)
        assertEquals(FocusMode.CLIMB, selector.update(snap(grade = 4.0), 5_000))
        assertEquals(FocusMode.CLIMB, selector.update(snap(grade = null), 14_000))
        assertEquals(FocusMode.CLIMB, selector.update(snap(grade = null), 23_000))
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(grade = null), 24_000))
    }

    @Test
    fun descentLeavesWhenImuStopsReportingGrade() {
        val selector = FocusModeSelector()
        selector.update(snap(grade = -4.0), 0)
        assertEquals(FocusMode.DESCENT, selector.update(snap(grade = -4.0), 5_000))
        assertEquals(FocusMode.DESCENT, selector.update(snap(grade = null, brake = 10.0), 14_000))
        assertEquals(FocusMode.EFFICIENCY, selector.update(snap(grade = null, brake = 10.0), 24_000))
    }

    @Test
    fun descentWithHotBrakesStaysEvenWithoutGrade() {
        val selector = FocusModeSelector()
        selector.update(snap(grade = -4.0, brake = 50.0), 0)
        assertEquals(FocusMode.DESCENT, selector.update(snap(grade = -4.0, brake = 50.0), 5_000))
        assertEquals(FocusMode.DESCENT, selector.update(snap(grade = null, brake = 50.0), 60_000))
    }
}
