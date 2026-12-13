package com.copilot.amaze.core

/**
 * Splits a byte stream into lines without allocating per line.
 *
 * Lines end with '\n'; a trailing '\r' is stripped. Empty lines are skipped.
 * A line longer than [maxLine] bytes is discarded up to its '\n' and counted
 * in [oversize]. The callback receives the internal buffer: copy what you keep.
 *
 * Single-threaded: call [feed] from one thread only (the USB read thread).
 */
class LineSplitter(
    maxLine: Int = 1024,
    private val onLine: (buf: ByteArray, len: Int) -> Unit
) {
    private val buf = ByteArray(maxLine)
    private var len = 0
    private var skipping = false

    var oversize = 0L
        private set

    fun feed(data: ByteArray, off: Int, count: Int) {
        val end = off + count
        var i = off
        while (i < end) {
            val b = data[i++]
            if (b == NL) {
                if (skipping) {
                    skipping = false
                } else {
                    var n = len
                    if (n > 0 && buf[n - 1] == CR) n--
                    if (n > 0) onLine(buf, n)
                }
                len = 0
                continue
            }
            if (skipping) continue
            if (len == buf.size) {
                oversize++
                skipping = true
                len = 0
                continue
            }
            buf[len++] = b
        }
    }

    fun reset() {
        len = 0
        skipping = false
    }

    private companion object {
        const val NL = '\n'.code.toByte()
        const val CR = '\r'.code.toByte()
    }
}
