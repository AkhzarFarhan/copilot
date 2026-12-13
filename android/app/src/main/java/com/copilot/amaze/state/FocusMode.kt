package com.copilot.amaze.state

enum class FocusMode { COOLANT, ROAD_AHEAD, DESCENT, CLIMB, IDLE, EFFICIENCY }

/**
 * Pure priority/state machine for the Drive screen Focus panel.
 * Time is injected so the rules can be unit-tested deterministically.
 */
class FocusModeSelector(private val alwaysEfficiency: () -> Boolean = { false }) {
    var mode: FocusMode = FocusMode.EFFICIENCY
        private set

    private var shownSinceMs: Long? = null
    private var descentCandidateSince: Long? = null
    private var climbCandidateSince: Long? = null
    private var idleCandidateSince: Long? = null
    private var coolantClearSince: Long? = null
    private var descentClearSince: Long? = null
    private var climbClearSince: Long? = null
    private var lastOverheatEventMs: Long = Long.MIN_VALUE / 4
    private var roadAheadUntilMs: Long = -1L
    private var roadAheadDistanceM: Int? = null

    fun noteOverheatEvent(nowMs: Long) { lastOverheatEventMs = nowMs }

    fun noteRoadAhead(distanceM: Int, nowMs: Long) {
        roadAheadDistanceM = distanceM
        roadAheadUntilMs = nowMs + 10_000L
    }

    fun update(snapshot: Snapshot, nowMs: Long): FocusMode {
        val coolant = snapshot.coolant
        val overheatRecent = nowMs - lastOverheatEventMs in 0..120_000L
        val hot = (coolant != null && coolant >= 100.0) || overheatRecent
        // Spec: COOLANT stays until coolant is below 98 °C for 30 s and no overheat
        // event in the last 2 min. Between 98 and 100 °C the panel must hold, not
        // flip back and forth. Unknown coolant (OBD gone) counts toward leaving so
        // the panel cannot get stuck on a dead reading.
        val coolantActive = if (mode == FocusMode.COOLANT && !hot) {
            if (coolant == null || coolant < 98.0) {
                if (coolantClearSince == null) coolantClearSince = nowMs
                nowMs - (coolantClearSince ?: nowMs) < 30_000L
            } else {
                coolantClearSince = null
                true
            }
        } else {
            if (hot) coolantClearSince = null
            hot
        }

        val desired = desiredMode(snapshot, nowMs, coolantActive)
        if (desired != mode) {
            val higherPriority = desired.ordinal < mode.ordinal
            val heldLongEnough = shownSinceMs == null || nowMs - (shownSinceMs ?: nowMs) >= 8_000L
            val idleExit = mode == FocusMode.IDLE &&
                snapshot.speedCorrected != null && snapshot.speedCorrected > 0.0
            if (higherPriority || heldLongEnough || idleExit) {
                mode = desired
                shownSinceMs = nowMs
            }
        }
        if (shownSinceMs == null) shownSinceMs = nowMs
        return mode
    }

    fun roadAheadDistanceM(nowMs: Long): Int? =
        roadAheadDistanceM?.takeIf { nowMs <= roadAheadUntilMs }

    private fun desiredMode(s: Snapshot, nowMs: Long, coolantActive: Boolean): FocusMode {
        if (coolantActive) return FocusMode.COOLANT
        if (alwaysEfficiency()) return FocusMode.EFFICIENCY
        if (nowMs <= roadAheadUntilMs) return FocusMode.ROAD_AHEAD

        val descent = updateCandidate(
            active = s.grade != null && s.grade <= -2.3 || (s.brakeIndex ?: 0.0) >= 40.0,
            // A missing grade (IMU stale) counts as level so the panel can't stick.
            clear = (s.grade == null || s.grade > -1.2) && (s.brakeIndex ?: 0.0) < 30.0,
            candidate = descentCandidateSince,
            setCandidate = { descentCandidateSince = it },
            clearSince = descentClearSince,
            setClear = { descentClearSince = it },
            nowMs = nowMs, enterAfterMs = 5_000L, exitAfterMs = 10_000L, currently = mode == FocusMode.DESCENT
        )

        val climb = updateCandidate(
            active = s.grade != null && s.grade >= 2.3,
            clear = s.grade == null || s.grade < 1.2,
            candidate = climbCandidateSince,
            setCandidate = { climbCandidateSince = it },
            clearSince = climbClearSince,
            setClear = { climbClearSince = it },
            nowMs = nowMs, enterAfterMs = 5_000L, exitAfterMs = 10_000L, currently = mode == FocusMode.CLIMB
        )

        if (descent) return FocusMode.DESCENT
        if (climb) return FocusMode.CLIMB

        val spd = s.speedCorrected
        val rpm = s.rpm
        if (spd != null && spd == 0.0 && rpm != null && rpm > 400.0) {
            if (idleCandidateSince == null) idleCandidateSince = nowMs
            if (nowMs - (idleCandidateSince ?: nowMs) >= 10_000L) return FocusMode.IDLE
        } else {
            idleCandidateSince = null
        }
        return FocusMode.EFFICIENCY
    }

    private fun updateCandidate(
        active: Boolean,
        clear: Boolean,
        candidate: Long?,
        setCandidate: (Long?) -> Unit,
        clearSince: Long?,
        setClear: (Long?) -> Unit,
        nowMs: Long,
        enterAfterMs: Long,
        exitAfterMs: Long,
        currently: Boolean
    ): Boolean {
        if (currently) {
            if (clear) {
                if (clearSince == null) setClear(nowMs)
                val held = nowMs - (clearSince ?: nowMs) >= exitAfterMs
                if (held) { setClear(null); setCandidate(null); return false }
                return true
            }
            setClear(null)
            return true
        }
        if (active) {
            if (candidate == null) setCandidate(nowMs)
            return nowMs - (candidate ?: nowMs) >= enterAfterMs
        }
        setCandidate(null)
        return false
    }
}
