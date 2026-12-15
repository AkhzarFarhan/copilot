package com.copilot.amaze.core

import java.math.BigDecimal
import java.math.RoundingMode

/** Command lines for the ESP32 (PROTOCOL 4). Numbers never use exponent notation. */
object Commands {
    const val STATUS = """{"cmd":"status"}"""
    const val HEARTBEAT = """{"cmd":"heartbeat"}"""
    const val READ_DTC = """{"cmd":"read_dtc"}"""
    const val CLEAR_DTC = """{"cmd":"clear_dtc","confirm":true}"""
    const val CAL_MOUNT_START = """{"cmd":"cal_mount_start"}"""
    const val CAL_MOUNT_STOP = """{"cmd":"cal_mount_stop"}"""
    const val CAL_GEAR_START = """{"cmd":"cal_gear_start"}"""
    const val CAL_GEAR_STOP = """{"cmd":"cal_gear_stop"}"""
    const val DS_LIST = """{"cmd":"ds_list"}"""
    const val RESET_TRIP = """{"cmd":"reset_trip"}"""
    const val REBOOT = """{"cmd":"reboot"}"""
    /** Replays the ESP32's kept LOG entries (firmware 1.1+). */
    const val LOGS = """{"cmd":"logs"}"""
    /** Replays the ESP32's kept TRC entries (firmware 1.2+). */
    const val TRACE = """{"cmd":"trace"}"""

    fun set(key: String, value: Double): String = """{"cmd":"set","key":"${esc(key)}","val":${plain(value)}}"""

    fun oledPage(page: Int): String = """{"cmd":"oled_page","page":${page.coerceIn(0, 2)}}"""

    fun dsRole(role: String, idx: Int): String = """{"cmd":"ds_role","role":"${esc(role)}","idx":$idx}"""

    fun elmMac(mac: String): String = """{"cmd":"elm_mac","mac":"${esc(mac)}"}"""

    fun elmName(name: String): String = """{"cmd":"elm_name","name":"${esc(name)}"}"""

    /** Up to 6 decimals, no exponent, no trailing zeros. */
    fun plain(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return "0"
        val s = BigDecimal(v).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        return if (s == "-0") "0" else s
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
