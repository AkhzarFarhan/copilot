package com.copilot.amaze

import com.copilot.amaze.ui.Fmt
import org.junit.Assert.assertEquals
import org.junit.Test

class FmtTest {
    @Test
    fun idleCostPerMinuteComesFromFuelRateAndPrice() {
        // 0.8 L/h at ₹105/L = ₹84/h = ₹1.40 per minute.
        assertEquals("₹1.40", Fmt.idleCostPerMinute(0.8, 105.0))
        assertEquals("₹0.95", Fmt.idleCostPerMinute(0.6, 95.0))
        assertEquals("--", Fmt.idleCostPerMinute(null, 105.0))
        assertEquals("--", Fmt.idleCostPerMinute(0.8, null))
    }
}
