package com.copilot.amaze.replay

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.copilot.amaze.gps.GpsClock
import com.copilot.amaze.proto.Parser
import java.io.BufferedReader
import java.io.InputStreamReader
import org.json.JSONObject

/**
 * Debug-only source that feeds a .jsonl log through the same parser pipeline.
 * GPS rows are routed to [onGpsLine] instead of the ESP32 parser.
 */
class ReplaySource(
    private val parser: Parser,
    private val gpsClock: GpsClock,
    private val onGpsLine: (String) -> Unit = {}
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start(context: Context, uri: Uri, speedMultiplier: Float = 1f): Boolean {
        stop()
        val lines = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readLines()
            } ?: return false
        } catch (_: Exception) {
            return false
        }
        running = true
        thread = Thread({
            var previousEspMs: Long? = null
            var previousWallMs = SystemClock.elapsedRealtime()
            for ((index, line) in lines.withIndex()) {
                if (!running) break
                val espMs = extractEspTime(line)
                val nowWall = SystemClock.elapsedRealtime()
                if (espMs != null && previousEspMs != null && index > 0) {
                    val espDelta = (espMs - previousEspMs).coerceIn(0L, 60_000L)
                    val waitMs = (espDelta / speedMultiplier.coerceAtLeast(0.05f)).toLong()
                    val target = previousWallMs + waitMs
                    while (running) {
                        val remaining = target - SystemClock.elapsedRealtime()
                        if (remaining <= 0) break
                        try { Thread.sleep(minOf(remaining, 100L)) } catch (_: InterruptedException) { break }
                    }
                }
                previousWallMs = SystemClock.elapsedRealtime()
                if (espMs != null) previousEspMs = espMs
                val now = SystemClock.elapsedRealtime()
                if (line.startsWith("I,")) {
                    // Raw IMU is intentionally not parsed; ReplaySource mirrors the USB fast path.
                    continue
                }
                if (line.contains("\"k\":\"G\"")) {
                    onGpsLine(line)
                } else {
                    if (espMs != null) gpsClock.noteLine(espMs, now)
                    parser.handle(line, now)
                }
            }
            running = false
        }, "replay").apply { isDaemon = true; start() }
        return true
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun extractEspTime(line: String): Long? {
        if (line.startsWith("I,")) {
            return line.split(',', limit = 3).getOrNull(1)?.toLongOrNull()
        }
        return try {
            val obj = JSONObject(line)
            if (obj.has("t")) obj.optLong("t", -1L).takeIf { it >= 0 } else null
        } catch (_: Exception) {
            null
        }
    }
}
