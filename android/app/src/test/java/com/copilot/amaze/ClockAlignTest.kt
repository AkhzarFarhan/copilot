package com.copilot.amaze

import com.copilot.amaze.gps.GpsClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClockAlignTest {
    @Test
    fun keepsMinimumOffsetAndResetsOnBoot() {
        val clock = GpsClock()
        clock.noteLine(esp32Ms = 1000, androidElapsedMs = 5100)
        clock.noteLine(esp32Ms = 2000, androidElapsedMs = 6200)
        clock.noteLine(esp32Ms = 3000, androidElapsedMs = 7050)
        assertEquals(4050L, clock.offsetMs())
        assertEquals(2950L, clock.toEsp32Time(7000))
        clock.reset()
        assertNull(clock.offsetMs())
    }
}
