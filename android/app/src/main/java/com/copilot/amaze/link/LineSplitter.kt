package com.copilot.amaze.link

/** Splits USB byte chunks into complete CR/LF-terminated lines without per-line allocation. */
class LineSplitter(private val onLine: (ByteArray, Int, Int) -> Unit) {
    private var buffer = ByteArray(1024)
    private var length: Int = 0
    private var discardingOversize: Boolean = false

    var oversizeLines: Long = 0
        private set

    fun feed(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size - offset) {
        var i = offset
        val end = offset + count
        while (i < end) {
            val b = bytes[i]
            if (discardingOversize) {
                if (b == '\n'.code.toByte()) {
                    discardingOversize = false
                    length = 0
                }
                i++
                continue
            }
            if (b == '\n'.code.toByte()) {
                var lineLength = length
                if (lineLength > 0 && buffer[lineLength - 1] == '\r'.code.toByte()) lineLength--
                if (lineLength > 0) onLine(buffer, 0, lineLength)
                length = 0
                i++
                continue
            }
            if (b == '\r'.code.toByte() && i + 1 < end && bytes[i + 1] == '\n'.code.toByte()) {
                i++
                continue
            }
            if (length >= buffer.size) {
                oversizeLines++
                length = 0
                discardingOversize = true
                continue
            }
            buffer[length++] = b
            i++
        }
    }

    fun reset() {
        length = 0
        discardingOversize = false
    }
}
