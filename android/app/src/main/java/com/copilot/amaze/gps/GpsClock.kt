package com.copilot.amaze.gps

import java.util.ArrayDeque

/** Aligns Android elapsed-realtime GPS timestamps to the ESP32 millis() clock. */
class GpsClock {
    private data class Sample(val receivedAtMs: Long, val offsetMs: Long)

    private val samples = ArrayDeque<Sample>()

    @Synchronized
    fun noteLine(esp32Ms: Long, androidElapsedMs: Long) {
        samples.addLast(Sample(androidElapsedMs, androidElapsedMs - esp32Ms))
        while (samples.isNotEmpty() && androidElapsedMs - samples.peekFirst().receivedAtMs > 5_000L) samples.removeFirst()
    }

    @Synchronized
    fun reset() { samples.clear() }

    @Synchronized
    fun offsetMs(): Long? = samples.minOfOrNull { it.offsetMs }

    @Synchronized
    fun toEsp32Time(androidElapsedMs: Long): Long? = offsetMs()?.let { androidElapsedMs - it }
}
