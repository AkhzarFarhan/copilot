package com.copilot.amaze.core

import org.json.JSONObject

/** Fault-code phrases (plan 8.3). The table comes from assets/dtc_en.json. */
class Dtc(private val table: Map<String, String>) {

    fun phrase(code: String): String {
        val c = code.trim().uppercase()
        table[c]?.let { return it }
        if (c.length != 5) return "Unknown code"
        return when (c[0]) {
            'P' -> if (c[1] == '0' || c[1] == '2') "Generic engine code" else "Honda-specific engine code"
            'B' -> "Body code"
            'C' -> "Chassis code"
            'U' -> "Network code"
            else -> "Unknown code"
        }
    }

    companion object {
        fun parse(json: String): Dtc {
            val map = HashMap<String, String>()
            try {
                val o = JSONObject(json)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k.uppercase()] = o.optString(k)
                }
            } catch (_: Exception) {
            }
            return Dtc(map)
        }

        val EMPTY = Dtc(emptyMap())
    }
}
