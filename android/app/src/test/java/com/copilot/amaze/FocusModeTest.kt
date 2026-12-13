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
}
