package com.copilot.amaze

import android.content.res.Configuration
import com.copilot.amaze.ui.ThemeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeManagerTest {
    private val systemDay = Configuration.UI_MODE_NIGHT_NO or Configuration.UI_MODE_TYPE_CAR
    private val systemNight = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_CAR

    @Test
    fun lightAndDarkIgnoreTheHeadUnitAndAutoFollowsIt() {
        assertFalse(ThemeManager.isDark(ThemeManager.LIGHT, systemNight))
        assertTrue(ThemeManager.isDark(ThemeManager.DARK, systemDay))
        assertTrue(ThemeManager.isDark(ThemeManager.AUTO, systemNight))
        assertFalse(ThemeManager.isDark(ThemeManager.AUTO, systemDay))
        assertNull(ThemeManager.forcedNightBits(ThemeManager.AUTO))
    }

    @Test
    fun railToggleCyclesLightDarkAuto() {
        assertEquals(ThemeManager.DARK, ThemeManager.next(ThemeManager.LIGHT))
        assertEquals(ThemeManager.AUTO, ThemeManager.next(ThemeManager.DARK))
        assertEquals(ThemeManager.LIGHT, ThemeManager.next(ThemeManager.AUTO))
        // An unknown stored value falls back to Light.
        assertEquals(ThemeManager.LIGHT, ThemeManager.next("night"))
    }
}
