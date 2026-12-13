package com.copilot.amaze.proto

import org.json.JSONObject

object Proto {
    const val KIND_OBD = "O"
    const val KIND_TELEMETRY = "T"
    const val KIND_EVENT = "E"
    const val KIND_DIAGNOSTIC = "D"
    const val KIND_SUMMARY = "S"
    const val KIND_CAN = "C"
    const val KIND_GPS = "G"

    const val CMD_STATUS = """{"cmd":"status"}"""
    const val CMD_HEARTBEAT = """{"cmd":"heartbeat"}"""

    fun cmdSet(key: String, value: Number): String =
        JSONObject().put("cmd", "set").put("key", key).put("val", value).toString()

    fun cmdOledPage(page: Int): String =
        JSONObject().put("cmd", "oled_page").put("page", page.coerceIn(0, 2)).toString()

    fun cmdDsRole(role: String, idx: Int): String =
        JSONObject().put("cmd", "ds_role").put("role", role).put("idx", idx).toString()

    fun cmdClearDtc(): String =
        JSONObject().put("cmd", "clear_dtc").put("confirm", true).toString()

    fun cmdElmMac(mac: String): String =
        JSONObject().put("cmd", "elm_mac").put("mac", mac).toString()
}
