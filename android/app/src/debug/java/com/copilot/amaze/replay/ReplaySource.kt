package com.copilot.amaze.replay

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import java.io.BufferedReader
import java.io.InputStreamReader
import org.json.JSONObject

/**
 * Debug-only source that plays a recorded .jsonl drive back in real time.
 * Every line goes to [onLine]; the service routes it exactly like a USB line
 * (ESP32 rows to the parser, "I," rows to the IMU counter, G rows to GPS).
 *
 * [source] is either "asset:<name>" (the bundled sample drive) or a content/file URI.
 */
class ReplaySource(
    private val onLine: (String) -> Unit,
    private val onEnd: () -> Unit
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    val isRunning: Boolean get() = running

    fun start(context: Context, source: String, speedMultiplier: Float): Boolean {
        stop()
        val lines = try {
            val input = if (source.startsWith(ASSET_PREFIX)) {
                context.assets.open(source.removePrefix(ASSET_PREFIX))
            } else {
                context.contentResolver.openInputStream(Uri.parse(source))
            } ?: return false
            input.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readLines() }
        } catch (_: Exception) {
            return false
        }
        if (lines.isEmpty()) return false
        running = true
        thread = Thread({
            var previousEspMs: Long? = null
            var previousWallMs = SystemClock.elapsedRealtime()
            for (line in lines) {
                if (!running) break
                if (line.isBlank()) continue
                val espMs = extractEspTime(line)
                if (espMs != null && previousEspMs != null) {
                    val espDelta = (espMs - previousEspMs).coerceIn(0L, 60_000L)
                    val waitMs = (espDelta / speedMultiplier.coerceAtLeast(0.05f)).toLong()
                    val target = previousWallMs + waitMs
                    while (running) {
                        val remaining = target - SystemClock.elapsedRealtime()
                        if (remaining <= 0) break
                        try { Thread.sleep(minOf(remaining, 100L)) } catch (_: InterruptedException) { break }
                    }
                }
                if (espMs != null) {
                    previousEspMs = espMs
                    previousWallMs = SystemClock.elapsedRealtime()
                }
                if (running) onLine(line)
            }
            running = false
            onEnd()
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

    companion object {
        const val ASSET_PREFIX = "asset:"
        const val SAMPLE_DRIVE = "asset:sample_drive.jsonl"
    }
}
