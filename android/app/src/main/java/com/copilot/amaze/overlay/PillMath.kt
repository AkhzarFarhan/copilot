package com.copilot.amaze.overlay

import com.copilot.amaze.state.AlertSnapshot

/** Pure helpers for the floating pill, kept apart from Views so they can be unit-tested. */
object PillMath {
    const val P1_SHOW_MS = 10_000L
    const val P2_SHOW_MS = 6_000L

    /** x for a window with gravity TOP|START: snap to the nearer of the left or right edge. */
    fun snapX(x: Int, pillWidth: Int, screenWidth: Int, margin: Int): Int {
        val right = (screenWidth - pillWidth - margin).coerceAtLeast(margin)
        val center = x + pillWidth / 2
        return if (center < screenWidth / 2) margin else right
    }

    fun clampY(y: Int, pillHeight: Int, screenHeight: Int, margin: Int): Int {
        val bottom = (screenHeight - pillHeight - margin).coerceAtLeast(margin)
        return y.coerceIn(margin, bottom)
    }

    /** Default spot: top right corner. */
    fun defaultX(pillWidth: Int, screenWidth: Int, margin: Int): Int =
        (screenWidth - pillWidth - margin).coerceAtLeast(margin)

    /** The alert the pill should show now: a P1 for 10 s (red), else a P2 for 6 s (amber border). */
    fun pillAlert(alerts: List<AlertSnapshot>, nowMs: Long): AlertSnapshot? {
        alerts.lastOrNull { it.priority == 1 && nowMs - it.receivedElapsedMs in 0 until P1_SHOW_MS }
            ?.let { return it }
        return alerts.lastOrNull { it.priority == 2 && nowMs - it.receivedElapsedMs in 0 until P2_SHOW_MS }
    }
}
