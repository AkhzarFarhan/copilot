package com.copilot.amaze.ui

import kotlin.math.abs

/** The limits that turn a number into a warning, in one place for every screen. */
object Levels {
    const val COOLANT_COLD = 60.0
    const val COOLANT_WARN = 100.0
    const val COOLANT_CRIT = 103.0
    const val BRAKE_WARN = 60.0
    const val BRAKE_CRIT = 80.0
    const val INTAKE_WARN = 60.0
    const val LOAD_WARN = 90.0
    const val TRIM_WARN = 15.0
    const val ACCEL_WARN = 0.35
    const val ACCEL_CRIT = 0.5
    /** Volts with the engine running. */
    const val BATTERY_WARN = 12.4
    const val BATTERY_CRIT = 12.0

    private fun above(v: Double?, warn: Double, crit: Double = Double.MAX_VALUE): Tone = when {
        v == null -> Tone.NONE
        v >= crit -> Tone.CRIT
        v >= warn -> Tone.WARN
        else -> Tone.NONE
    }

    fun coolant(c: Double?): Tone = if (c != null && c < COOLANT_COLD) Tone.INFO else above(c, COOLANT_WARN, COOLANT_CRIT)
    /** Highest coolant of a drive: a low maximum is not worth a colour. */
    fun coolantMax(c: Double?): Tone = above(c, COOLANT_WARN, COOLANT_CRIT)
    fun brake(b: Double?): Tone = above(b, BRAKE_WARN, BRAKE_CRIT)
    fun intake(c: Double?): Tone = above(c, INTAKE_WARN)
    fun load(l: Double?): Tone = above(l, LOAD_WARN)
    fun trim(t: Double?): Tone = above(t?.let { abs(it) }, TRIM_WARN)
    fun accel(g: Double?): Tone = above(g?.let { abs(it) }, ACCEL_WARN, ACCEL_CRIT)

    fun battery(v: Double?, running: Boolean): Tone = when {
        v == null || !running -> Tone.NONE
        v < BATTERY_CRIT -> Tone.CRIT
        v < BATTERY_WARN -> Tone.WARN
        else -> Tone.NONE
    }

    /** G-ball and peak g of a trip. */
    fun gForce(g: Double?): Tone = when {
        g == null -> Tone.NONE
        g < 0.25 -> Tone.GOOD
        g < 0.45 -> Tone.WARN
        else -> Tone.CRIT
    }

    fun smooth(v: Int?): Tone = when {
        v == null -> Tone.NONE
        v >= 80 -> Tone.GOOD
        v >= 60 -> Tone.WARN
        else -> Tone.CRIT
    }

    fun count(n: Int): Tone = if (n > 0) Tone.WARN else Tone.NONE

    fun grade(letter: String): Tone = when (letter) {
        "A", "B" -> Tone.GOOD
        "C", "D" -> Tone.WARN
        else -> Tone.CRIT
    }
}
