package com.copilot.amaze.ui

import android.content.Context
import android.content.res.Configuration
import com.copilot.amaze.data.AppPrefs

/**
 * Light / Dark / Auto theme (UI spec §2). Colors come from values/ (day) and
 * values-night/ (night). "light" and "dark" force the matching set whatever the
 * head unit's own day/night state is; "auto" follows the head unit.
 */
object ThemeManager {
    const val LIGHT = "light"
    const val DARK = "dark"
    const val AUTO = "auto"

    /** Night-mode bits to force for a theme setting, or null to follow the system. */
    fun forcedNightBits(mode: String): Int? = when (mode) {
        LIGHT -> Configuration.UI_MODE_NIGHT_NO
        DARK -> Configuration.UI_MODE_NIGHT_YES
        else -> null
    }

    /** True when the screen is (or will be) dark for this setting and system state. */
    fun isDark(mode: String, systemUiMode: Int): Boolean {
        val forced = forcedNightBits(mode)
        val bits = forced ?: (systemUiMode and Configuration.UI_MODE_NIGHT_MASK)
        return bits == Configuration.UI_MODE_NIGHT_YES
    }

    /**
     * Override for Activity.applyOverrideConfiguration (same approach as AppCompat's
     * night mode): only the night bits are set, everything else stays as the system has it.
     */
    fun overrideConfiguration(mode: String): Configuration? {
        val bits = forcedNightBits(mode) ?: return null
        return Configuration().apply {
            fontScale = 0f
            uiMode = bits or Configuration.UI_MODE_TYPE_UNDEFINED
        }
    }

    /** A context whose resources use the chosen theme (for the floating pill, which has no activity). */
    fun themedContext(base: Context, prefs: AppPrefs): Context {
        val bits = forcedNightBits(prefs.themeMode) ?: return base
        val config = Configuration(base.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or bits
        return base.createConfigurationContext(config)
    }

    /** The order the quick toggle on the rail walks through. */
    fun next(mode: String): String = when (mode) {
        LIGHT -> DARK
        DARK -> AUTO
        else -> LIGHT
    }

    fun label(mode: String): String = when (mode) {
        LIGHT -> "Light"
        DARK -> "Dark"
        else -> "Auto"
    }
}
