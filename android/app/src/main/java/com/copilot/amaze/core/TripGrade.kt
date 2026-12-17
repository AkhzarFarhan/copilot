package com.copilot.amaze.core

import kotlin.math.max
import kotlin.math.roundToInt

/** Score and letter grade for the trip report. */
object TripGrade {

    /**
     * 0–100: the smoothness score (100 without the motion sensor), less points
     * for harsh starts, harsh stops and lugging, counted per 10 km so a long
     * drive isn't punished for its length.
     */
    fun score(r: TripRow): Int {
        val per10km = 10.0 / max(r.km, 10.0)
        val penalty = (6.0 * (r.harshAccel + r.harshBrake) + 3.0 * r.lugging) * per10km
        return ((r.smooth ?: 100) - penalty).roundToInt().coerceIn(0, 100)
    }

    fun letter(score: Int): String = when {
        score >= 90 -> "A"
        score >= 80 -> "B"
        score >= 70 -> "C"
        score >= 60 -> "D"
        else -> "E"
    }

    /** km/L over up to 20 earlier trips with enough fuel used, or null. */
    fun usualKml(history: List<TripRow>, exceptStart: Long): Double? {
        val rows = history.filter { it.startWallMs != exceptStart && it.litres >= 0.2 }.take(20)
        val l = rows.sumOf { it.litres }
        return if (rows.size >= 2 && l >= 0.5) rows.sumOf { it.km } / l else null
    }

    fun report(row: TripRow, finished: Boolean, history: List<TripRow>): TripReport {
        val s = score(row)
        return TripReport(row, finished, usualKml(history, row.startWallMs), s, letter(s))
    }
}
