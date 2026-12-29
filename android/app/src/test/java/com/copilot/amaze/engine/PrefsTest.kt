package com.copilot.amaze.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsTest {
    @Test
    fun defaultDriverRightDetectsRhdAndLhdRegions() {
        for (tz in listOf("Asia/Kolkata", "Europe/London", "Asia/Tokyo", "Australia/Sydney", "Pacific/Auckland")) {
            assertTrue("Expected RHD for $tz", Prefs.defaultDriverRight(tz))
        }
        for (tz in listOf("America/New_York", "Europe/Berlin", "UTC")) {
            assertFalse("Expected LHD for $tz", Prefs.defaultDriverRight(tz))
        }
    }
}
