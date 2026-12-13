package com.copilot.amaze

import com.copilot.amaze.data.FuelLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FillUpTest {
    @Test
    fun calibratesWhenBothFillsFullAndEnoughFuel() {
        val result = FuelLedger.compute(
            oldCalibration = 1.0,
            litresAdded = 20.0,
            fuelSinceFillLitres = 25.0,
            kmSinceFill = 400.0,
            thisFillWasFull = true,
            previousFillWasFull = true
        )
        assertTrue(result.shouldCalibrate)
        // Raw 20/25 = 0.8 clamps to the −15 % floor (0.85).
        assertEquals(0.85, result.newCalibration!!, 0.0001)
        assertEquals(20.0, result.realKmPerLitre!!, 0.0001)
    }

    @Test
    fun clampsToPlusMinusFifteenPercent() {
        val result = FuelLedger.compute(
            oldCalibration = 1.0,
            litresAdded = 40.0,
            fuelSinceFillLitres = 10.0,
            kmSinceFill = 200.0,
            thisFillWasFull = true,
            previousFillWasFull = true
        )
        assertTrue(result.shouldCalibrate)
        assertEquals(1.15, result.newCalibration!!, 0.0001)
    }

    @Test
    fun doesNotCalibrateOnPartialFillOrTooLittleFuel() {
        val partial = FuelLedger.compute(1.0, 10.0, 12.0, 180.0, thisFillWasFull = false, previousFillWasFull = true)
        assertFalse(partial.shouldCalibrate)
        assertNull(partial.newCalibration)

        val recent = FuelLedger.compute(1.0, 9.0, 9.5, 150.0, thisFillWasFull = true, previousFillWasFull = true)
        assertFalse(recent.shouldCalibrate)
        assertNull(recent.newCalibration)
        assertEquals(150.0 / 9.0, recent.realKmPerLitre!!, 0.0001)
    }

    @Test
    fun realKmPerLitreGuardsZeroLitres() {
        assertNull(FuelLedger.realKmPerLitre(100.0, 0.0))
        assertEquals(20.0, FuelLedger.realKmPerLitre(400.0, 20.0)!!, 0.0001)
    }
}
