package com.copilot.amaze.core

/**
 * The fixed sentences the app says, each with a sound file of its own. One file per sentence, not
 * per alert: LUG_DOWNSHIFT alone says three different things.
 *
 * [Line.key] is the file name without its ending, both in `assets/voice/` and for the owner's own
 * files. The texts are the firmware's and the engine's, word for word; a test compares them.
 */
object VoiceLines {
    class Line(val key: String, val event: String, val text: String)

    const val NEW_CODE = "new_engine_code"
    const val TEST = "voice_test"

    val ALL = listOf(
        Line("rolling_back", "HILL_ROLLBACK", "Rolling back!"),
        Line("handbrake_on", "HANDBRAKE_DRIVING", "Handbrake is engaged!"),
        Line("coolant_critical", "COOLANT_OVERHEAT", "Coolant temperature critical. AC off, heater full hot, blower full. Pull over safely."),
        Line("fan_not_running", "FAN_NOT_RUNNING", "Radiator fan may not be running. AC off, heater full hot, blower full."),
        Line("overheating_at_speed", "OVERHEAT_HIGHWAY", "Engine heating at speed. Pull over safely and switch off."),
        Line("brakes_very_hot", "BRAKE_HOT_80", "Brakes very hot. Pull over safely and let them cool."),
        Line("brakes_getting_hot", "BRAKE_HOT_60", "Brakes getting hot. Use a lower gear."),
        Line("long_descent", "USE_LOWER_GEAR", "Long descent. Use third gear and let the engine brake."),
        Line("speed_breaker_ahead", "ROAD_AHEAD", "Speed breaker ahead"),
        Line("pothole_ahead", "ROAD_AHEAD", "Pothole ahead"),
        Line("scraper_ahead", "ROAD_AHEAD", "Scraper ahead, crawl"),
        Line("downshift_to_second", "LUG_DOWNSHIFT", "Downshift to second"),
        Line("downshift_to_third", "LUG_DOWNSHIFT", "Downshift to third"),
        Line("downshift_to_fourth", "LUG_DOWNSHIFT", "Downshift to fourth"),
        Line("engine_cold", "COLD_ENGINE_REV", "Engine cold, keep under 2500 RPM"),
        Line("clutch_slipping", "CLUTCH_WORN", "Clutch may be slipping under full throttle. Get it inspected."),
        Line("battery_weak", "BATTERY_WEAK", "Battery dipped below 9.5 volts while cranking. Have it tested."),
        Line("battery_not_charging", "CHARGING_LOW", "Battery not charging. Check the alternator belt and battery."),
        Line("charging_too_high", "CHARGING_HIGH", "Charging voltage too high. Have the alternator checked."),
        Line("ac_weak", "AC_WEAK", "AC is not cooling well. Check the refrigerant gas and cabin filter."),
        Line("handbrake_sensor", "HANDBRAKE_SENSOR_FAULT", "Handbrake sensor reads engaged while driving. Check its wire."),
        Line("take_a_break", "BREAK_REMINDER", "You have been driving for two hours. Time for a short break."),
        Line("dtc_cleared", "DTC_CLEARED", "Engine codes cleared."),
        Line("dtc_not_cleared", "DTC_CLEARED", "Could not clear engine codes."),
        // Said when no text-to-speech is there to read out the codes themselves
        Line(NEW_CODE, "DTC_PENDING", "New pending engine code. Check the dashboard for details."),
        Line(TEST, "", "Co-Pilot voice test")
    )

    private val byText = ALL.associateBy { plain(it.text) }
    private val byKey = ALL.associateBy { it.key }

    /** The file for exactly this sentence, or null when it has words that change. */
    fun keyOf(text: String?): String? = text?.let { byText[plain(it)]?.key }

    fun line(key: String): Line? = byKey[key]

    /**
     * The sentence a picked file is meant for, from its name: `Speed Breaker Ahead (1).mp3` and
     * `speed_breaker_ahead.mp3` both are, and so is a name made of the sentence itself.
     */
    fun keyOfFile(name: String): String? {
        val base = name.substringAfterLast('/').substringBeforeLast('.').replace(COPY, "")
        val p = plain(base)
        return byKey.keys.firstOrNull { plain(it) == p } ?: byText[p]?.key
    }

    /** "name (1)", the way browsers name a second download. */
    private val COPY = Regex("""\s*\(\d+\)\s*$""")

    private fun plain(s: String) = s.lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }
}
