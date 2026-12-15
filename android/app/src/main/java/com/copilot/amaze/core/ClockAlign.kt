package com.copilot.amaze.core

/**
 * Maps Android elapsedRealtime to the ESP32's millis() (PROTOCOL 1).
 * USB delay only ever adds time, so the smallest (android - esp) offset seen
 * over the last 10 s is the best estimate. Reset on every real BOOT.
 * Thread-safe.
 */
class ClockAlign(private val windowMs: Long = 10_000) {
    private val rx = LongArray(128)
    private val off = LongArray(128)
    private var head = 0
    private var count = 0

    @Synchronized fun note(espT: Long, androidMs: Long) {
        rx[head] = androidMs
        off[head] = androidMs - espT
        head = (head + 1) % rx.size
        if (count < rx.size) count++
    }

    @Synchronized fun reset() {
        count = 0
        head = 0
    }

    /** Current offset (android - esp), or null when nothing recent was seen. */
    @Synchronized fun offset(nowAndroidMs: Long): Long? {
        var best: Long? = null
        for (i in 0 until count) {
            val idx = (head - 1 - i + rx.size) % rx.size
            if (nowAndroidMs - rx[idx] > windowMs) continue
            val o = off[idx]
            if (best == null || o < best) best = o
        }
        return best
    }

    fun toEsp(androidMs: Long, nowAndroidMs: Long): Long? = offset(nowAndroidMs)?.let { androidMs - it }
}
