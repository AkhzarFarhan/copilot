package com.copilot.amaze.data

import com.copilot.amaze.state.AppSideState
import com.copilot.amaze.state.RoadPoint
import java.io.File

/** CSV persistence for road memory (spec §10.5). */
object RoadMemoryStore {
    fun save(file: File, points: List<RoadPoint>) {
        runCatching {
            file.parentFile?.mkdirs()
            val text = points.joinToString("\n") { point ->
                listOf(
                    point.lat, point.lon, point.headingDeg ?: "", point.type,
                    point.hits, point.passes, point.maxPeakG, point.scrape,
                    point.minHitSpeedKmh ?: "", point.lastSeenMs
                ).joinToString(",")
            }
            file.writeText(text, Charsets.UTF_8)
        }
    }

    fun load(file: File, into: MutableList<RoadPoint>) {
        runCatching {
            if (!file.exists()) return
            file.readLines(Charsets.UTF_8).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split(',')
                if (parts.size < 10) return@forEach
                into += RoadPoint(
                    lat = parts[0].toDoubleOrNull() ?: return@forEach,
                    lon = parts[1].toDoubleOrNull() ?: return@forEach,
                    headingDeg = parts[2].toDoubleOrNull(),
                    type = parts[3],
                    hits = parts[4].toIntOrNull() ?: 0,
                    passes = parts[5].toIntOrNull() ?: 0,
                    maxPeakG = parts[6].toDoubleOrNull() ?: 0.0,
                    scrape = parts[7].toBoolean(),
                    minHitSpeedKmh = parts[8].toDoubleOrNull(),
                    lastSeenMs = parts[9].toLongOrNull() ?: 0L
                )
            }
        }
    }

    fun cellKey(lat: Double, lon: Double): Long {
        val latCell = kotlin.math.floor(lat / 0.0005).toLong()
        val lonCell = kotlin.math.floor(lon / 0.0005).toLong()
        return (latCell shl 32) xor (lonCell and 0xFFFFFFFFL)
    }

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        AppSideState.distanceM(lat1, lon1, lat2, lon2)
}
