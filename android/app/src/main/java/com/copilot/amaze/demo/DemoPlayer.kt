package com.copilot.amaze.demo

import android.content.res.AssetManager
import android.os.SystemClock

/**
 * Feeds a recorded or synthetic `.jsonl` drive at real time, honouring the
 * gaps between the lines' `t` values. Used for the in-app demo drive.
 */
class DemoPlayer(
    private val assets: AssetManager,
    private val name: String,
    private val onLine: (String) -> Unit,
    private val onEnd: () -> Unit
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        running = true
        thread = Thread({ play() }, "demo").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
    }

    private fun play() {
        try {
            assets.open(name).bufferedReader().use { reader ->
                var firstT: Long? = null
                val start = SystemClock.elapsedRealtime()
                while (running) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val t = T_RE.find(line)?.groupValues?.get(1)?.toLongOrNull()
                    if (t != null) {
                        val t0 = firstT ?: t.also { firstT = it }
                        val due = start + (t - t0)
                        var wait = due - SystemClock.elapsedRealtime()
                        while (running && wait > 0) {
                            Thread.sleep(minOf(wait, 200))
                            wait = due - SystemClock.elapsedRealtime()
                        }
                    }
                    if (running) onLine(line)
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
        }
        if (running) onEnd()
        running = false
    }

    private companion object {
        val T_RE = Regex("\"t\":(\\d+)")
    }
}
