package com.copilot.amaze.data

import java.io.File

data class TripRow(
    val startTime: String,
    val durationSec: Double,
    val km: Double,
    val litres: Double,
    val costRupees: Double,
    val avgKmPerLitre: Double?,
    val idleMinutes: Double,
    val fuelCutPercent: Double,
    val clutchKj: Double,
    val maxCoolant: Double?,
    val p1: Int,
    val p2: Int,
    val p3: Int
)

object TripHistory {
    fun append(file: File, row: TripRow) {
        runCatching {
            file.parentFile?.mkdirs()
            val line = listOf(
                row.startTime, row.durationSec, row.km, row.litres, row.costRupees,
                row.avgKmPerLitre ?: "", row.idleMinutes, row.fuelCutPercent, row.clutchKj,
                row.maxCoolant ?: "", row.p1, row.p2, row.p3
            ).joinToString(",")
            file.appendText(line + "\n", Charsets.UTF_8)
            val lines = file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            if (lines.size > 500) {
                file.writeText(lines.takeLast(500).joinToString("\n") + "\n", Charsets.UTF_8)
            }
        }
    }

    fun lastRows(file: File, limit: Int = 30): List<TripRow> {
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8).mapNotNull { line ->
            val p = line.split(',')
            if (p.size < 13) null else TripRow(
                startTime = p[0],
                durationSec = p[1].toDoubleOrNull() ?: 0.0,
                km = p[2].toDoubleOrNull() ?: 0.0,
                litres = p[3].toDoubleOrNull() ?: 0.0,
                costRupees = p[4].toDoubleOrNull() ?: 0.0,
                avgKmPerLitre = p[5].toDoubleOrNull(),
                idleMinutes = p[6].toDoubleOrNull() ?: 0.0,
                fuelCutPercent = p[7].toDoubleOrNull() ?: 0.0,
                clutchKj = p[8].toDoubleOrNull() ?: 0.0,
                maxCoolant = p[9].toDoubleOrNull(),
                p1 = p[10].toIntOrNull() ?: 0,
                p2 = p[11].toIntOrNull() ?: 0,
                p3 = p[12].toIntOrNull() ?: 0
            )
        }.takeLast(limit).reversed()
    }

    fun lastThreeFillsRealKmPerLitre(file: File): Double? {
        if (!file.exists()) return null
        val values = file.readLines(Charsets.UTF_8).mapNotNull { line ->
            val p = line.split(',')
            // fills.csv columns: date,litres,price,km,realKmPerLitre
            if (p.size >= 5) p[4].toDoubleOrNull() else null
        }.takeLast(3)
        if (values.isEmpty()) return null
        return values.average()
    }
}
