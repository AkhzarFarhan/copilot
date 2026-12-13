package com.copilot.amaze.data

import android.content.Context
import org.json.JSONObject

object DtcTable {
    @Volatile private var phrases: Map<String, String>? = null

    fun load(context: Context): Map<String, String> {
        phrases?.let { return it }
        val loaded = try {
            val text = context.assets.open("dtc_en.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val obj = JSONObject(text)
            val map = mutableMapOf<String, String>()
            for (key in obj.keys()) map[key] = obj.optString(key)
            map
        } catch (_: Exception) {
            emptyMap()
        }
        phrases = loaded
        return loaded
    }

    fun phrase(context: Context, code: String): String {
        val normalized = code.trim().uppercase()
        load(context)[normalized]?.let { return it }
        return when {
            normalized.startsWith("P0") -> "Generic powertrain code"
            normalized.startsWith("P1") -> "Manufacturer specific powertrain code"
            normalized.startsWith("C") -> "Chassis code"
            normalized.startsWith("B") -> "Body code"
            normalized.startsWith("U") -> "Network code"
            else -> "Unknown fault code"
        }
    }

    fun spoken(context: Context, code: String): String = "$code, ${phrase(context, code)}"
}
