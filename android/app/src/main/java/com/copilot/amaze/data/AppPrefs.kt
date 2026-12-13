package com.copilot.amaze.data

import android.content.Context

class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("copilot", Context.MODE_PRIVATE)

    var voiceLevel: String
        get() = prefs.getString("voice_level", "driving") ?: "driving"
        set(v) { prefs.edit().putString("voice_level", v).apply() }

    var alertChannel: String
        get() = prefs.getString("alert_channel", "navigation") ?: "navigation"
        set(v) { prefs.edit().putString("alert_channel", v).apply() }

    var volumeBoostPercent: Int
        get() = prefs.getInt("volume_boost", 0)
        set(v) { prefs.edit().putInt("volume_boost", v).apply() }

    var logMode: String
        get() = prefs.getString("log_mode", "full") ?: "full"
        set(v) { prefs.edit().putString("log_mode", v).apply() }

    var logCapMb: Long
        get() = prefs.getLong("log_cap_mb", 1024L)
        set(v) { prefs.edit().putLong("log_cap_mb", v).apply() }

    var pillEnabled: Boolean
        get() = prefs.getBoolean("pill_enabled", true)
        set(v) { prefs.edit().putBoolean("pill_enabled", v).apply() }

    var pillCompactDefault: Boolean
        get() = prefs.getBoolean("pill_compact", false)
        set(v) { prefs.edit().putBoolean("pill_compact", v).apply() }

    /** Pill position from the screen's top-left corner (gravity TOP|START). */
    var pillXPx: Int
        get() = prefs.getInt("pill_left", Int.MIN_VALUE)
        set(v) { prefs.edit().putInt("pill_left", v).apply() }

    var pillYPx: Int
        get() = prefs.getInt("pill_top", Int.MIN_VALUE)
        set(v) { prefs.edit().putInt("pill_top", v).apply() }

    var themeMode: String
        get() = prefs.getString("theme_mode", "light") ?: "light"
        set(v) { prefs.edit().putString("theme_mode", v).apply() }

    var alwaysEfficiency: Boolean
        get() = prefs.getBoolean("always_efficiency", false)
        set(v) { prefs.edit().putBoolean("always_efficiency", v).apply() }

    var onboardingDone: Boolean
        get() = prefs.getBoolean("onboarding_done", false)
        set(v) { prefs.edit().putBoolean("onboarding_done", v).apply() }

    var quitRequested: Boolean
        get() = prefs.getBoolean("quit_requested", false)
        set(v) { prefs.edit().putBoolean("quit_requested", v).apply() }
}
