package com.copilot.amaze.core

/**
 * At most three spoken warnings or tips in ten minutes (claude_plan.md, idea 4): an app that nags
 * gets muted as a whole. Over the limit an alert still shows its banner and plays its chime.
 *
 * P1 safety alerts are never limited and don't count. The road warnings, which come in clusters,
 * may use two of the three, so one is always left for the car itself.
 */
class TipLimit {
    private class Said(val at: Long, val road: Boolean)

    private val said = ArrayDeque<Said>()

    /** May [id] be spoken now? If so it counts. */
    fun allow(id: String, prio: Int, now: Long): Boolean {
        if (prio == 1 || id in ANSWERS) return true
        while (said.isNotEmpty() && now - said.first().at >= WINDOW_MS) said.removeFirst()
        val road = id == "ROAD_AHEAD"
        if (said.size >= MAX) return false
        if (road && said.count { it.road } >= MAX_ROAD) return false
        said.addLast(Said(now, road))
        return true
    }

    companion object {
        const val WINDOW_MS = 10 * 60_000L
        const val MAX = 3
        const val MAX_ROAD = 2
        /** The answer to a button the driver just pressed is neither a warning nor a tip. */
        private val ANSWERS = setOf("DTC_CLEARED")
    }
}
