package com.copilot.amaze.core

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Turns the music up a little with speed and down again (claude_plan.md, F-02). Pure; [tick] gets
 * the volume once a second and says what to set, or null to leave it alone.
 *
 * - The driver's own setting always wins: a level this class didn't set becomes the new base at the
 *   speed of that moment, and is never turned back.
 * - Nothing moves while an alert or the welcome sound plays, nor for [AFTER_ALERT_MS] after it.
 * - One step at a time, at least [STEP_MS] apart, and going down needs [HYST_KMH] less than going up.
 * - Muted music stays muted.
 */
class SpeedVolume {
    /** What this class added to the driver's level, in steps, and the level that made. */
    data class Applied(val level: Int, val steps: Int)

    var applied: Applied? = null
        private set

    /** The wish at the moment the driver last set the volume; only changes from there count. */
    private var origin = 0
    private var steps = 0
    private var wish = 0
    private var stepAt = Long.MIN_VALUE / 2
    private var busyAt = Long.MIN_VALUE / 2
    private var speedAt = Long.MIN_VALUE / 2
    private var speed = 0.0

    /** After an app restart: the boost of last time is taken back only if the volume is still what it made. */
    fun restore(a: Applied?, level: Int) {
        if (a == null || a.level != level || a.steps !in 1..MAX_STEPS) return
        applied = a
        steps = a.steps
        wish = a.steps
    }

    /**
     * @param speedKmh null when nothing is known; after [LOST_MS] that counts as standing
     * @param strength 1 to 3: how many fifteenths of the range are added at [TOP_KMH] and above
     */
    fun tick(now: Long, speedKmh: Double?, level: Int, maxLevel: Int, busy: Boolean, strength: Int): Int? {
        if (busy) busyAt = now
        if (now - busyAt < AFTER_ALERT_MS) return null
        if (speedKmh != null) { speed = speedKmh; speedAt = now } else if (now - speedAt > LOST_MS) speed = 0.0

        val top = max(1, (strength.coerceIn(1, 3) * maxLevel / 15.0).roundToInt()).coerceAtMost(MAX_STEPS)
        wish = wanted(speed, top, wish)
        val a = applied
        if (a == null || a.level != level) {        // the driver turned the knob, or this is the first look
            applied = Applied(level, 0)
            origin = wish
            steps = 0
            return null
        }
        if (level == 0) return null
        val want = wish - origin
        if (want == steps || now - stepAt < STEP_MS) return null
        val next = level + if (want > steps) 1 else -1
        if (next !in 1..maxLevel) return null
        steps += next - level
        stepAt = now
        applied = Applied(next, steps)
        return next
    }

    /** Switched off: the level without what was added, or null when there is nothing to take back. */
    fun release(level: Int): Int? {
        val a = applied
        val s = steps
        applied = null
        steps = 0
        origin = 0
        wish = 0
        return if (a != null && a.level == level && s > 0 && level > 0) (level - s).coerceAtLeast(1) else null
    }

    /** Steps for this speed, kept at [was] until the speed is clearly past the border. */
    private fun wanted(kmh: Double, top: Int, was: Int): Int {
        fun at(v: Double) = (((v - FROM_KMH) / (TOP_KMH - FROM_KMH)).coerceIn(0.0, 1.0) * top).toInt()
        val up = at(kmh)
        val down = at(kmh + HYST_KMH)
        return if (up > was) up else if (down < was) down else was.coerceAtMost(top)
    }

    companion object {
        const val FROM_KMH = 30.0
        const val TOP_KMH = 90.0
        const val HYST_KMH = 6.0
        const val STEP_MS = 2_000L
        const val AFTER_ALERT_MS = 2_000L
        const val LOST_MS = 10_000L
        private const val MAX_STEPS = 12
    }
}

/**
 * Does the volume knob move Android's own music volume? If not, the loudness is set outside Android
 * and this app can't change it. The driver turns the knob while the test looks at the volume.
 */
class KnobTest(private val startedAt: Long, private val from: Int) {
    enum class Result { WAITING, MOVES, STILL }

    @Volatile var to = from
        private set
    @Volatile var result = Result.WAITING
        private set

    fun look(now: Long, level: Int): Result {
        if (result != Result.WAITING) return result
        if (level != from) { to = level; result = Result.MOVES } else if (now - startedAt >= LENGTH_MS) result = Result.STILL
        return result
    }

    fun secondsLeft(now: Long): Int = ((LENGTH_MS - (now - startedAt) + 999) / 1000).toInt().coerceIn(0, 15)

    companion object { const val LENGTH_MS = 15_000L }
}
