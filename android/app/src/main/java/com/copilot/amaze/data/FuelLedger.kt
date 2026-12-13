package com.copilot.amaze.data

/** Pure fill-up calculation (spec §10.3) — unit-tested on the JVM. */
object FuelLedger {
    data class Result(
        val shouldCalibrate: Boolean,
        val newCalibration: Double?,
        val realKmPerLitre: Double?
    )

    fun compute(
        oldCalibration: Double,
        litresAdded: Double,
        fuelSinceFillLitres: Double,
        kmSinceFill: Double,
        thisFillWasFull: Boolean,
        previousFillWasFull: Boolean
    ): Result {
        if (litresAdded <= 0) return Result(false, null, null)
        val eligible = thisFillWasFull && previousFillWasFull && fuelSinceFillLitres >= 10.0
        val newCal = if (eligible && fuelSinceFillLitres > 0) {
            val raw = oldCalibration * litresAdded / fuelSinceFillLitres
            raw.coerceIn(oldCalibration * 0.85, oldCalibration * 1.15)
        } else null
        return Result(eligible && newCal != null, newCal, realKmPerLitre(kmSinceFill, litresAdded))
    }

    fun realKmPerLitre(kmSinceFill: Double, litresAdded: Double): Double? =
        if (litresAdded > 0) kmSinceFill / litresAdded else null
}
