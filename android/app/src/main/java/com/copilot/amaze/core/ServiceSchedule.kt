package com.copilot.amaze.core

/**
 * Service ledger (plan 10.2). Intervals are typical for a petrol Honda Amaze;
 * the owner's service booklet is the authority. Pure.
 */
object ServiceSchedule {
    data class Item(
        val key: String,
        val title: String,
        val km: Double?,
        val months: Int,
        val severeKm: Double? = null,
        val severeMonths: Int? = null
    )

    enum class Level { OK, SOON, DUE, UNKNOWN }

    data class Status(val item: Item, val kmSince: Double?, val daysSince: Int?, val level: Level, val text: String)

    val ITEMS = listOf(
        Item("oil", "Engine oil and filter", 10_000.0, 12, 5_000.0, 6),
        Item("air", "Air filter", 20_000.0, 24),
        Item("brake", "Brake fluid", 40_000.0, 24),
        Item("coolant", "Coolant", 50_000.0, 36),
        Item("battery", "Battery (age)", null, 36)
    )

    /** Severe use: idle above 25 % of engine time, or short trips above 40 % of cold starts. */
    fun severe(engH: Double?, idleH: Double?, coldStarts: Double?, shortTrips: Double?): Boolean {
        val idlePct = if (engH != null && idleH != null && engH > 1) idleH / engH * 100 else 0.0
        val shortPct = if (coldStarts != null && shortTrips != null && coldStarts > 5) shortTrips / coldStarts * 100 else 0.0
        return idlePct > 25 || shortPct > 40
    }

    fun status(item: Item, lastWall: Long?, lastKm: Double?, nowWall: Long, totalKm: Double?, severe: Boolean): Status {
        if (lastWall == null) return Status(item, null, null, Level.UNKNOWN, "Not recorded yet")
        val days = ((nowWall - lastWall) / 86_400_000L).toInt().coerceAtLeast(0)
        val kmSince = if (lastKm != null && totalKm != null) (totalKm - lastKm).coerceAtLeast(0.0) else null
        val limKm = if (severe) item.severeKm ?: item.km else item.km
        val limMonths = if (severe) item.severeMonths ?: item.months else item.months
        val limDays = limMonths * 30.4
        val frac = maxOf(
            days / limDays,
            if (limKm != null && kmSince != null) kmSince / limKm else 0.0
        )
        val level = when {
            frac >= 1.0 -> Level.DUE
            frac >= 0.85 -> Level.SOON
            else -> Level.OK
        }
        val parts = ArrayList<String>()
        if (kmSince != null) parts += "${Fmt.int(kmSince)} km"
        parts += Fmt.ageDays(days)
        val limit = buildString {
            append("every ")
            if (limKm != null) append("${Fmt.int(limKm)} km or ")
            append("$limMonths months")
        }
        return Status(item, kmSince, days, level, parts.joinToString(" · ") + " ago · $limit")
    }
}
