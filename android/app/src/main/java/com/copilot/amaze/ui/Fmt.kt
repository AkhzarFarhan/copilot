package com.copilot.amaze.ui

import com.copilot.amaze.R
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Number formatting per UI spec §2.5: unknown is always `--`, never 0/NaN. */
object Fmt {
    private val inLocale = Locale("en", "IN")

    fun intRounded(v: Double?): String =
        v?.let { String.format(Locale.US, "%,.0f", it) } ?: "--"

    fun oneDecimal(v: Double?): String =
        v?.let { String.format(Locale.US, "%.1f", it) } ?: "--"

    fun signedOne(v: Double?): String = v?.let {
        if (it >= 0) "+" + String.format(Locale.US, "%.1f", it)
        else "−" + String.format(Locale.US, "%.1f", abs(it))
    } ?: "--"

    fun distanceKm(v: Double?): String = v?.let {
        if (abs(it) < 100) String.format(Locale.US, "%.1f", it) else String.format(Locale.US, "%,.0f", it)
    } ?: "--"

    fun money(v: Double?): String {
        if (v == null) return "--"
        return "₹" + NumberFormat.getIntegerInstance(inLocale).format(v.roundToInt())
    }

    fun moneyOne(v: Double?): String =
        v?.let { "₹" + String.format(Locale.US, "%.1f", it) } ?: "--"

    fun moneyPerKm(price: Double?, kml: Double?): String {
        if (price == null || kml == null || kml <= 0.05) return "--"
        return "₹" + String.format(Locale.US, "%.1f", price / kml)
    }

    /** Idle burn in rupees per minute from the live fuel rate (L/h) and price (₹/L). */
    fun idleCostPerMinute(lph: Double?, price: Double?): String {
        if (lph == null || price == null || lph < 0 || price <= 0) return "--"
        return "₹" + String.format(Locale.US, "%.2f", lph * price / 60.0)
    }

    fun duration(totalSeconds: Double?): String {
        if (totalSeconds == null) return "--"
        val s = totalSeconds.roundToInt().coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    fun durationWords(totalSeconds: Double?): String {
        if (totalSeconds == null) return "--"
        val s = totalSeconds.roundToInt().coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        return if (h > 0) "$h h $m min" else "$m min"
    }

    fun gearText(gear: Int?): String = when (gear) {
        null, 0 -> "–"
        -1 -> "N"
        else -> gear.toString()
    }

    fun coolantState(c: Double?): Pair<String, Int> = when {
        c == null -> "--" to R.color.stale
        c < 60 -> "Cold" to R.color.info
        c < 100 -> "Normal" to R.color.good
        c < 103 -> "Hot" to R.color.warn_text
        else -> "Overheat" to R.color.crit_text
    }

    fun coolantColorRes(c: Double?): Int = when {
        c == null -> R.color.stale
        c < 60 -> R.color.info
        c < 100 -> R.color.good
        c < 103 -> R.color.warn
        else -> R.color.crit
    }

    fun brakeColorRes(v: Double?): Int = when {
        v == null -> R.color.stale
        v < 60 -> R.color.good
        v < 80 -> R.color.warn
        else -> R.color.crit
    }

    fun ordinal(n: Int): String = when (n) {
        1 -> "1st"
        2 -> "2nd"
        3 -> "3rd"
        else -> "${n}th"
    }
}
