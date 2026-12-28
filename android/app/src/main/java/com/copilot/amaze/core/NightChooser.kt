package com.copilot.amaze.core

/**
 * Day or night colours. Pure, so it can be tested.
 *
 * Night when the headlights are on (only if the ESP32 reports the headlight
 * wire), when the head unit itself is in night mode, or between sunset and
 * sunrise. The headlight signal must hold still for [HOLD_MS] before it counts,
 * so flashing the lights never flickers the screen. Speed is never an input.
 */
class NightChooser {
    private var raw: Boolean? = null
    private var rawAt = 0L
    private var seen = false

    /** The headlight state that counts now; null = not reported. */
    var lights: Boolean? = null
        private set

    /** Feeds the headlight state from the latest `T` line; [nowMs] is monotonic. */
    fun headlights(on: Boolean?, nowMs: Long) {
        if (!seen) {
            // The first word at start is taken at once: no white flash when starting in the dark.
            if (on != null) { seen = true; lights = on }
            raw = on
            rawAt = nowMs
            return
        }
        if (on != raw) {
            raw = on
            rawAt = nowMs
        }
        if (lights != raw && nowMs - rawAt >= HOLD_MS) lights = raw
    }

    /** [setting] is "light", "dark" or anything else for automatic; [sunDown] null = place or time unknown. */
    fun night(setting: String, systemNight: Boolean, sunDown: Boolean?): Boolean = when (setting) {
        "light" -> false
        "dark" -> true
        else -> lights == true || systemNight || sunDown == true
    }

    companion object {
        /** With the screen's 200 ms refresh this switches within 2 seconds. */
        const val HOLD_MS = 1_500L
    }
}
