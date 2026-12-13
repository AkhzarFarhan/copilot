package com.copilot.amaze

import com.copilot.amaze.overlay.PillMath
import com.copilot.amaze.state.AlertSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PillMathTest {
    private fun alert(id: String, prio: Int, at: Long) =
        AlertSnapshot(id, prio, id, null, true, at, null)

    @Test
    fun snapsToTheNearerEdgeOnBothSides() {
        // 1024 px screen, 200 px pill, 16 px margin.
        assertEquals(16, PillMath.snapX(100, 200, 1024, 16))
        assertEquals(1024 - 200 - 16, PillMath.snapX(700, 200, 1024, 16))
        // Dragging past the left edge still snaps left.
        assertEquals(16, PillMath.snapX(-80, 200, 1024, 16))
    }

    @Test
    fun clampsVerticallyAndDefaultsTopRight() {
        assertEquals(16, PillMath.clampY(-50, 80, 600, 16))
        assertEquals(600 - 80 - 16, PillMath.clampY(900, 80, 600, 16))
        assertEquals(1024 - 200 - 16, PillMath.defaultX(200, 1024, 16))
    }

    @Test
    fun p1BeatsP2AndBothTimeOut() {
        val p2 = alert("BRAKE_HOT_60", 2, 1_000)
        val p1 = alert("FAN_NOT_RUNNING", 1, 2_000)
        assertEquals("FAN_NOT_RUNNING", PillMath.pillAlert(listOf(p2, p1), 3_000)?.id)
        // P1 shows for 10 s.
        assertNull(PillMath.pillAlert(listOf(p1), 12_000))
        // P2 shows for 6 s.
        assertEquals("BRAKE_HOT_60", PillMath.pillAlert(listOf(p2), 6_999)?.id)
        assertNull(PillMath.pillAlert(listOf(p2), 7_000))
        // P3 never shows on the pill.
        assertNull(PillMath.pillAlert(listOf(alert("DTC_PENDING", 3, 1_000)), 1_500))
    }
}
