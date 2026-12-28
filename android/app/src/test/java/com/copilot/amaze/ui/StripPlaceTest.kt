package com.copilot.amaze.ui

import com.copilot.amaze.overlay.StripPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The quick strip stays on the screen, beside the pill, and off Maps' turn card at the top left. */
class StripPlaceTest {
    private val w = 472
    private val h = 76
    private val pw = 380
    private val ph = 68

    @Test fun opensUnderThePillAtItsDefaultPlace() {
        assertEquals(1024 - 16 - w to 16 + ph + 8, StripPlace.of(1024 - 16 - pw, 16, pw, ph, w, h, 1024, 600, 8))
    }

    @Test fun neverOnTheTurnCardThePillOrOutsideTheScreen() {
        for ((sw, sh) in listOf(1024 to 600, 800 to 480, 1280 to 720, 2000 to 1200)) {
            for (px in listOf(16, sw - 16 - pw)) for (py in 0..(sh - ph) step 4) {
                val (x, y) = StripPlace.of(px, py, pw, ph, w, h, sw, sh, 8)
                val at = "$sw x $sh, pill at $px, $py, strip at $x, $y"
                assertTrue(at, x >= 0 && y >= 0 && x + w <= sw && y + h <= sh)
                assertTrue("on the turn card: $at", x >= sw * StripPlace.CARD_W || y >= (sh * StripPlace.CARD_H).toInt())
                assertTrue("on the pill: $at", y >= py + ph || y + h <= py || x >= px + pw || x + w <= px)
            }
        }
    }
}
