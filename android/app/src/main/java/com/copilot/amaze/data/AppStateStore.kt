package com.copilot.amaze.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Crash-safe persisted app-side accumulators and Phase C ledgers. */
class AppStateStore(context: Context) : com.copilot.amaze.state.SessionPersistence {
    private val dir = File(context.filesDir, "copilot").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("app_state", Context.MODE_PRIVATE)

    var todayIdleSeconds: Double
        get() {
            if (prefs.getString("idle_day", todayKey()) != todayKey()) return 0.0
            return prefs.getString("today_idle_seconds", "0")?.toDoubleOrNull() ?: 0.0
        }
        set(v) {
            prefs.edit().putString("idle_day", todayKey()).putString("today_idle_seconds", v.toString())
                .putString("today_idle_cost", todayIdleCost.toString()).apply()
        }

    var todayIdleCost: Double
        get() {
            if (prefs.getString("idle_day", todayKey()) != todayKey()) return 0.0
            return prefs.getString("today_idle_cost", "0")?.toDoubleOrNull() ?: 0.0
        }
        set(v) {
            prefs.edit().putString("idle_day", todayKey()).putString("today_idle_cost", v.toString()).apply()
        }

    var currentStopCost: Double
        get() = prefs.getString("current_stop_cost", "0")?.toDoubleOrNull() ?: 0.0
        set(v) { prefs.edit().putString("current_stop_cost", v.toString()).apply() }

    var currentStopMs: Long
        get() = prefs.getLong("current_stop_ms", 0L)
        set(v) { prefs.edit().putLong("current_stop_ms", v).apply() }

    var currentStopLitres: Double
        get() = prefs.getString("current_stop_litres", "0")?.toDoubleOrNull() ?: 0.0
        set(v) { prefs.edit().putString("current_stop_litres", v.toString()).apply() }

    /** One write for the running stop instead of three (called at most every few seconds). */
    fun saveCurrentStop(startedMs: Long, litres: Double, cost: Double) {
        prefs.edit().putLong("current_stop_ms", startedMs)
            .putString("current_stop_litres", litres.toString())
            .putString("current_stop_cost", cost.toString()).apply()
    }

    /** Adds a finished drive's idle seconds to today's total (resets on a new day). */
    fun addTodayIdleSeconds(seconds: Double) {
        todayIdleSeconds = todayIdleSeconds + seconds
    }

    override fun loadProgress(): String? = prefs.getString("session_progress", null)

    override fun saveProgress(json: String?) {
        // commit(): this is the copy that survives a power cut, and it runs on the worker thread.
        prefs.edit().putString("session_progress", json).commit()
    }

    var fuelSinceFillLitres: Double
        get() = prefs.getString("fuel_since_fill_l", "0")?.toDoubleOrNull() ?: 0.0
        set(v) { prefs.edit().putString("fuel_since_fill_l", v.toString()).apply() }

    var kmSinceFill: Double
        get() = prefs.getString("km_since_fill", "0")?.toDoubleOrNull() ?: 0.0
        set(v) { prefs.edit().putString("km_since_fill", v.toString()).apply() }

    var previousFillWasFull: Boolean
        get() = prefs.getBoolean("previous_fill_full", false)
        set(v) { prefs.edit().putBoolean("previous_fill_full", v).apply() }

    var lastSessionIdleSeconds: Double
        get() = prefs.getString("last_session_idle_s", "0")?.toDoubleOrNull() ?: 0.0
        set(v) { prefs.edit().putString("last_session_idle_s", v.toString()).apply() }

    var lastSessionTripLitres: Double
        get() = prefs.getString("last_session_trip_l", "0")?.toDoubleOrNull() ?: 0.0
        set(v) { prefs.edit().putString("last_session_trip_l", v.toString()).apply() }

    var lastSessionTripKm: Double
        get() = prefs.getString("last_session_trip_km", "0")?.toDoubleOrNull() ?: 0.0
        set(v) { prefs.edit().putString("last_session_trip_km", v.toString()).apply() }

    val ledgerFile: File get() = File(dir, "ledger.json")
    val tripsFile: File get() = File(dir, "trips.csv")
    val fillsFile: File get() = File(dir, "fills.csv")
    val roadFile: File get() = File(dir, "road.csv")

    fun appendLine(file: File, line: String) {
        file.parentFile?.mkdirs()
        file.appendText(line.removeSuffix("\n") + "\n", Charsets.UTF_8)
    }

    fun todayKey(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Calendar.getInstance().time)
}
