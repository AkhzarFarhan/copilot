package com.copilot.amaze.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** Number formatting from ANDROID_UI_SPEC 2.5. Pure; locale-independent. */
object Fmt {
    const val DASH = "--"
    const val MINUS = "−"
    const val RUPEE = "₹"

    fun one(v: Double?): String = if (v == null) DASH else String.format(Locale.US, "%.1f", v).fixNegZero()

    fun two(v: Double?): String = if (v == null) DASH else String.format(Locale.US, "%.2f", v).fixNegZero()

    fun int(v: Double?): String = if (v == null) DASH else group(v.roundToLong())

    /** Signed with a true minus sign: +1.2, −0.8. */
    fun signedOne(v: Double?): String {
        if (v == null) return DASH
        val r = Math.round(v * 10) / 10.0
        val body = String.format(Locale.US, "%.1f", abs(r))
        return when {
            r > 0 -> "+$body"
            r < 0 -> "$MINUS$body"
            else -> body
        }
    }

    fun grade(v: Double?): String = if (v == null) DASH else signedOne(v) + "°"

    /** Thousands with commas (rpm, km). */
    fun group(n: Long): String {
        val s = abs(n).toString()
        val sb = StringBuilder()
        for (i in s.indices) {
            if (i > 0 && (s.length - i) % 3 == 0) sb.append(',')
            sb.append(s[i])
        }
        return (if (n < 0) MINUS else "") + sb
    }

    /** Indian grouping: 1,24,560. */
    fun indian(n: Long): String {
        val s = abs(n).toString()
        if (s.length <= 3) return (if (n < 0) MINUS else "") + s
        val last3 = s.substring(s.length - 3)
        var rest = s.substring(0, s.length - 3)
        val parts = ArrayList<String>()
        while (rest.length > 2) {
            parts.add(0, rest.substring(rest.length - 2))
            rest = rest.substring(0, rest.length - 2)
        }
        if (rest.isNotEmpty()) parts.add(0, rest)
        return (if (n < 0) MINUS else "") + parts.joinToString(",") + "," + last3
    }

    /** ₹ with Indian grouping, whole rupees. */
    fun money(v: Double?): String = if (v == null) "$RUPEE$DASH" else RUPEE + indian(v.roundToLong())

    /** ₹ with one decimal for small amounts (idle cost of a stop). */
    fun moneySmall(v: Double?): String = when {
        v == null -> "$RUPEE$DASH"
        abs(v) < 100 -> RUPEE + String.format(Locale.US, "%.1f", v)
        else -> money(v)
    }

    fun rupeesPerKm(price: Double, kml: Double?): String =
        if (kml == null || kml < 0.5) "$RUPEE$DASH" else RUPEE + String.format(Locale.US, "%.1f", price / kml)

    /** 1 decimal below 100 km, integer above. */
    fun km(v: Double?): String = when {
        v == null -> DASH
        abs(v) < 100 -> one(v)
        else -> int(v)
    }

    fun rpm(v: Double?): String = if (v == null) DASH else group(v.roundToLong())

    /** Trip clock h:mm. */
    fun clock(seconds: Double?): String {
        if (seconds == null) return DASH
        val m = (seconds / 60).toLong()
        return String.format(Locale.US, "%d:%02d", m / 60, m % 60)
    }

    /** Stop timer m:ss. */
    fun minSec(seconds: Double?): String {
        if (seconds == null) return DASH
        val s = seconds.toLong().coerceAtLeast(0)
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    /** 1 h 12 min / 14 min / 40 s. */
    fun duration(seconds: Double?): String {
        if (seconds == null) return DASH
        val s = seconds.toLong().coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        return when {
            h > 0 -> "$h h $m min"
            m > 0 -> "$m min"
            else -> "$s s"
        }
    }

    fun ageDays(days: Int): String = when {
        days < 1 -> "today"
        days < 60 -> "$days days"
        days < 730 -> "${days / 30} months"
        else -> String.format(Locale.US, "%.1f years", days / 365.0)
    }

    fun gear(g: Int?): String = when (g) {
        null, 0 -> "–"
        -1 -> "N"
        else -> g.toString()
    }

    fun ordinal(n: Int): String = n.toString() + when {
        n % 100 in 11..13 -> "th"
        n % 10 == 1 -> "st"
        n % 10 == 2 -> "nd"
        n % 10 == 3 -> "rd"
        else -> "th"
    }

    fun celsius(v: Double?): String = if (v == null) DASH else Math.round(v).toString()

    private fun String.fixNegZero() = if (this == "-0.0" || this == "-0.00") substring(1) else replace("-", MINUS)
}
