package com.copilot.amaze.core

/** Fill-up maths (plan 10.3). Pure. */
object FuelLedger {
    data class Result(
        /** New `fuel_cal`, or null when this fill can't calibrate. */
        val newCal: Double?,
        /** km driven ÷ litres added (meaningful when the tank was filled to full twice in a row). */
        val realKml: Double?,
        /** Why no calibration happened, for the UI. Null when [newCal] is set. */
        val reason: String?
    )

    fun compute(
        oldCal: Double,
        litresAdded: Double,
        fuelSinceFillL: Double,
        kmSinceFill: Double,
        thisFull: Boolean,
        previousFull: Boolean
    ): Result {
        if (litresAdded <= 0) return Result(null, null, "Enter the litres added")
        val real = if (thisFull && previousFull && litresAdded > 0) kmSinceFill / litresAdded else null
        val reason = when {
            !thisFull -> "Calibrates only after a fill to full"
            !previousFull -> "The previous fill was not to full"
            fuelSinceFillL < 10.0 -> "Needs at least 10 L used since the last fill"
            else -> null
        }
        if (reason != null) return Result(null, real, reason)
        val raw = oldCal * litresAdded / fuelSinceFillL
        val cal = raw.coerceIn(oldCal * 0.85, oldCal * 1.15)
        return Result(cal, real, null)
    }
}
