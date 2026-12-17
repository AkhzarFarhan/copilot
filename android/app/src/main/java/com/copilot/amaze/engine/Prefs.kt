package com.copilot.amaze.engine

import android.content.Context
import android.content.SharedPreferences
import com.copilot.amaze.core.Voice

/**
 * App settings. Values are cached in memory (read on hot paths without a
 * SharedPreferences lookup); writes go through [edit] and update the cache.
 */
class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("copilot_v2", Context.MODE_PRIVATE)

    @Volatile var voice: Voice = Voice.of(sp.getString("voice", null)); private set
    @Volatile var alertChannel: String = sp.getString("channel", "navigation") ?: "navigation"; private set
    @Volatile var boost: Int = sp.getInt("boost", 0); private set
    @Volatile var logMode: String = sp.getString("log", "events") ?: "events"; private set
    @Volatile var logCapMb: Int = sp.getInt("log_cap", 1024); private set
    @Volatile var pillOn: Boolean = sp.getBoolean("pill", true); private set
    @Volatile var pillCompact: Boolean = sp.getBoolean("pill_compact", false); private set
    @Volatile var theme: String = sp.getString("theme", "auto") ?: "auto"; private set
    @Volatile var alwaysEfficiency: Boolean = sp.getBoolean("always_eff", false); private set
    /** Drive screen layout: cockpit, cluster, calm, eco or classic. */
    @Volatile var dashStyle: String = sp.getString("dash_style", "telemetry") ?: "telemetry"; private set
    @Volatile var onboarded: Boolean = sp.getBoolean("onboarded", false); private set
    @Volatile var lastLat: Double? = sp.getString("last_lat", null)?.toDoubleOrNull(); private set
    @Volatile var lastLon: Double? = sp.getString("last_lon", null)?.toDoubleOrNull(); private set

    /** Pill position (px from the top-left of the screen); null = default top-right. */
    var pillX: Int?
        get() = sp.getInt("pill_x", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
        set(v) = sp.edit().putInt("pill_x", v ?: Int.MIN_VALUE).apply()
    var pillY: Int?
        get() = sp.getInt("pill_y", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
        set(v) = sp.edit().putInt("pill_y", v ?: Int.MIN_VALUE).apply()

    fun setVoice(v: Voice) { voice = v; sp.edit().putString("voice", v.key).apply() }
    fun setAlertChannel(v: String) { alertChannel = v; sp.edit().putString("channel", v).apply() }
    fun setBoost(v: Int) { boost = v; sp.edit().putInt("boost", v).apply() }
    fun setLogMode(v: String) { logMode = v; sp.edit().putString("log", v).apply() }
    fun setLogCapMb(v: Int) { logCapMb = v; sp.edit().putInt("log_cap", v).apply() }
    fun setPillOn(v: Boolean) { pillOn = v; sp.edit().putBoolean("pill", v).apply() }
    fun setPillCompact(v: Boolean) { pillCompact = v; sp.edit().putBoolean("pill_compact", v).apply() }
    fun setTheme(v: String) { theme = v; sp.edit().putString("theme", v).apply() }
    fun setAlwaysEfficiency(v: Boolean) { alwaysEfficiency = v; sp.edit().putBoolean("always_eff", v).apply() }
    fun setDashStyle(v: String) { dashStyle = v; sp.edit().putString("dash_style", v).apply() }
    fun setOnboarded(v: Boolean) { onboarded = v; sp.edit().putBoolean("onboarded", v).apply() }

    fun setLastLocation(lat: Double, lon: Double) {
        lastLat = lat
        lastLon = lon
        sp.edit().putString("last_lat", lat.toString()).putString("last_lon", lon.toString()).apply()
    }

    /** Every setting for the diagnostic report, sorted; anything that looks secret is left out. */
    fun dump(): Map<String, String> =
        sp.all.filterKeys { k -> SECRET.none { k.contains(it, ignoreCase = true) } }
            .mapValues { (_, v) -> if (v is Long && v == Long.MIN_VALUE) "unset" else v.toString().take(80) }
            .toSortedMap()

    private companion object {
        val SECRET = listOf("token", "secret", "password", "pin", "key", "last_lat", "last_lon", "welcome_name")
    }

    fun getLong(key: String): Long? = sp.getLong(key, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }
    fun putLong(key: String, v: Long?) = sp.edit().putLong(key, v ?: Long.MIN_VALUE).apply()
    fun getString(key: String): String? = sp.getString(key, null)
    fun putString(key: String, v: String?) = sp.edit().putString(key, v).apply()
    fun getDouble(key: String): Double? = sp.getString(key, null)?.toDoubleOrNull()
    fun putDouble(key: String, v: Double?) = sp.edit().putString(key, v?.toString()).apply()
}
