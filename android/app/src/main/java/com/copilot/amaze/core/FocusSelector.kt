package com.copilot.amaze.core

/**
 * Chooses the Drive screen's Focus panel mode (ANDROID_UI_SPEC 5.1).
 *
 * Call [update] on a steady tick (every 200 ms). Every condition timer is
 * advanced on every tick, whatever mode is shown, so no timer goes stale.
 *
 * Rules:
 *  - COOLANT: ect >= 100 or an overheat/fan event in the last 2 min (immediate).
 *    Leaves after ect < 98 for 30 s with no such event for 2 min. While ect is
 *    unknown it stays (hero shows --) unless ect has been unknown for 2 min.
 *  - ROAD AHEAD: a remembered point is close ahead; leaves when passed or after 10 s.
 *  - DESCENT: grade <= -2.3 for 5 s, or brake_idx >= 40 (immediate).
 *    Leaves after (grade > -1.2 or unknown) and (brake_idx < 30 or unknown) for 10 s.
 *  - CLIMB: grade >= +2.3 for 5 s. Leaves after grade < +1.2 or unknown for 10 s.
 *  - IDLE: speed 0 and rpm > 400 for 10 s. Leaves as soon as that stops being true.
 *  - EFFICIENCY otherwise.
 * A higher-priority mode replaces the current one immediately; a lower-priority
 * one only after the current mode has been shown for 8 s (IDLE ending is immediate).
 * "Always efficiency" hides DESCENT, CLIMB, IDLE and ROAD AHEAD; COOLANT still shows.
 */
class FocusSelector {
    var mode = FocusMode.EFFICIENCY
        private set
    var steepestClimb: Double? = null
        private set

    private var shownSince = Long.MIN_VALUE / 4

    private var lastOverheatEvent = Long.MIN_VALUE / 4
    private var coolantClearSince: Long? = null
    private var ectUnknownSince: Long? = null
    private var coolantOn = false

    private var roadUntil = Long.MIN_VALUE / 4

    private var descentEnterSince: Long? = null
    private var descentClearSince: Long? = null
    private var descentOn = false

    private var climbEnterSince: Long? = null
    private var climbClearSince: Long? = null
    private var climbOn = false

    private var idleSince: Long? = null
    private var idleOn = false

    fun noteOverheatEvent(now: Long) { lastOverheatEvent = now }

    /** A road-memory warning is active; ROAD AHEAD shows for up to 10 s. */
    fun noteRoadAhead(now: Long) { roadUntil = now + 10_000L }

    /** The car passed the remembered point. */
    fun clearRoadAhead() { roadUntil = Long.MIN_VALUE / 4 }

    fun update(
        now: Long,
        ect: Double?,
        grade: Double?,
        brakeIdx: Double?,
        speed: Double?,
        rpm: Double?,
        alwaysEfficiency: Boolean
    ): FocusMode {
        updateCoolant(now, ect)
        updateDescent(now, grade, brakeIdx)
        updateClimb(now, grade)
        updateIdle(now, speed, rpm)
        val road = now < roadUntil

        val desired = when {
            coolantOn -> FocusMode.COOLANT
            alwaysEfficiency -> FocusMode.EFFICIENCY
            road -> FocusMode.ROAD_AHEAD
            descentOn -> FocusMode.DESCENT
            climbOn -> FocusMode.CLIMB
            idleOn -> FocusMode.IDLE
            else -> FocusMode.EFFICIENCY
        }
        if (desired != mode) {
            val higher = desired.ordinal < mode.ordinal
            val held = now - shownSince >= HOLD_MS
            val idleEnded = mode == FocusMode.IDLE && !idleOn
            if (higher || held || idleEnded) {
                mode = desired
                shownSince = now
            }
        }
        if (mode == FocusMode.CLIMB && grade != null) {
            steepestClimb = maxOf(steepestClimb ?: grade, grade)
        } else if (mode != FocusMode.CLIMB) {
            steepestClimb = null
        }
        return mode
    }

    private fun updateCoolant(now: Long, ect: Double?) {
        val eventRecent = now - lastOverheatEvent in 0..EVENT_WINDOW_MS
        if (ect == null) {
            if (ectUnknownSince == null) ectUnknownSince = now
        } else {
            ectUnknownSince = null
        }
        val hot = (ect != null && ect >= 100.0) || eventRecent
        if (hot) {
            coolantOn = true
            coolantClearSince = null
            return
        }
        if (!coolantOn) return
        when {
            ect == null -> {
                coolantClearSince = null
                if (now - (ectUnknownSince ?: now) >= EVENT_WINDOW_MS) coolantOn = false
            }
            ect < 98.0 -> {
                val since = coolantClearSince ?: now.also { coolantClearSince = it }
                if (now - since >= 30_000L) {
                    coolantOn = false
                    coolantClearSince = null
                }
            }
            else -> coolantClearSince = null   // 98..100: hysteresis band, stay
        }
    }

    private fun updateDescent(now: Long, grade: Double?, brakeIdx: Double?) {
        val steep = grade != null && grade <= -2.3
        if (steep) {
            if (descentEnterSince == null) descentEnterSince = now
        } else {
            descentEnterSince = null
        }
        val enter = (brakeIdx != null && brakeIdx >= 40.0) ||
            (descentEnterSince != null && now - descentEnterSince!! >= 5_000L)
        if (enter) {
            descentOn = true
            descentClearSince = null
            return
        }
        if (!descentOn) return
        val clear = (grade == null || grade > -1.2) && (brakeIdx == null || brakeIdx < 30.0)
        if (clear) {
            val since = descentClearSince ?: now.also { descentClearSince = it }
            if (now - since >= 10_000L) {
                descentOn = false
                descentClearSince = null
            }
        } else {
            descentClearSince = null
        }
    }

    private fun updateClimb(now: Long, grade: Double?) {
        val steep = grade != null && grade >= 2.3
        if (steep) {
            if (climbEnterSince == null) climbEnterSince = now
        } else {
            climbEnterSince = null
        }
        if (climbEnterSince != null && now - climbEnterSince!! >= 5_000L) {
            climbOn = true
            climbClearSince = null
            return
        }
        if (!climbOn) return
        val clear = grade == null || grade < 1.2
        if (clear) {
            val since = climbClearSince ?: now.also { climbClearSince = it }
            if (now - since >= 10_000L) {
                climbOn = false
                climbClearSince = null
            }
        } else {
            climbClearSince = null
        }
    }

    private fun updateIdle(now: Long, speed: Double?, rpm: Double?) {
        val stopped = speed != null && speed == 0.0 && rpm != null && rpm > 400.0
        if (!stopped) {
            idleSince = null
            idleOn = false
            return
        }
        val since = idleSince ?: now.also { idleSince = it }
        idleOn = now - since >= 10_000L
    }

    companion object {
        const val HOLD_MS = 8_000L
        const val EVENT_WINDOW_MS = 120_000L
        val OVERHEAT_EVENTS = setOf("COOLANT_OVERHEAT", "FAN_NOT_RUNNING", "OVERHEAT_HIGHWAY")
    }
}
