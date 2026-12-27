package com.copilot.amaze.link

import com.hoho.android.usbserial.driver.UsbSerialPort
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.Deflater

/**
 * Minimal, pure-Kotlin ESP32 ROM bootloader UART flasher (no stub required).
 *
 * Implements the Espressif SLIP serial protocol against the classic ESP32 ROM:
 * DTR/RTS auto-reset -> SYNC -> READ_REG chip check -> SPI_ATTACH ->
 * SPI_SET_PARAMS (4 MB) -> CHANGE_BAUDRATE -> compressed FLASH_DEFL_BEGIN /
 * FLASH_DEFL_DATA at 0x10000 -> SPI_FLASH_MD5 verify -> HardReset.
 *
 * Bootloader (0x1000), partition table (0x8000), and NVS config/trip counters
 * (0x9000) are never touched.
 */
object Esp32Flasher {

    const val INITIAL_BAUD = 115_200
    const val DEFAULT_FLASH_BAUD = 460_800
    const val ROM_FLASH_BLOCK_SIZE = 1024
    const val ESP32_CHIP_MAGIC = 0x00F01D83
    private const val CHIP_DETECT_MAGIC_REG = 0x40001000
    private const val FLASH_SIZE_4MB = 4 * 1024 * 1024

    internal const val CMD_SYNC: Int = 0x08
    internal const val CMD_READ_REG: Int = 0x0A
    internal const val CMD_SPI_SET_PARAMS: Int = 0x0B
    internal const val CMD_SPI_ATTACH: Int = 0x0D
    internal const val CMD_CHANGE_BAUDRATE: Int = 0x0F
    internal const val CMD_FLASH_DEFL_BEGIN: Int = 0x10
    internal const val CMD_FLASH_DEFL_DATA: Int = 0x11
    internal const val CMD_SPI_FLASH_MD5: Int = 0x13

    private const val SLIP_END: Int = 0xC0
    private const val SLIP_ESC: Int = 0xDB
    private const val SLIP_ESC_END: Int = 0xDC
    private const val SLIP_ESC_ESC: Int = 0xDD

    private const val MAX_WRITE_RETRIES = 3

    interface SerialPort {
        fun setParameters(baudRate: Int)
        fun setDTR(value: Boolean)
        fun setRTS(value: Boolean)
        fun purge()
        fun write(data: ByteArray, timeoutMs: Int)
        fun read(buf: ByteArray, timeoutMs: Int): Int
    }

    class UsbSerialAdapter(private val port: UsbSerialPort) : SerialPort {
        override fun setParameters(baudRate: Int) {
            port.setParameters(
                baudRate,
                UsbSerialPort.DATABITS_8,
                UsbSerialPort.STOPBITS_1,
                UsbSerialPort.PARITY_NONE
            )
        }

        override fun setDTR(value: Boolean) {
            port.dtr = value
        }

        override fun setRTS(value: Boolean) {
            port.rts = value
        }

        override fun purge() {
            // CH9102 / CdcAcmSerialDriver throws UnsupportedOperationException on purgeHwBuffers.
            try { port.purgeHwBuffers(true, true) } catch (_: Exception) { }
            val drain = ByteArray(1024)
            var total = 0
            while (total < 64 * 1024) {
                val n = try { port.read(drain, 15) } catch (_: Exception) { 0 }
                if (n <= 0) break
                total += n
            }
        }

        override fun write(data: ByteArray, timeoutMs: Int) {
            var off = 0
            while (off < data.size) {
                val len = minOf(4096, data.size - off)
                val chunk = if (off == 0 && len == data.size) data else data.copyOfRange(off, off + len)
                port.write(chunk, timeoutMs)
                off += len
            }
        }

        override fun read(buf: ByteArray, timeoutMs: Int): Int = port.read(buf, timeoutMs)
    }

    data class Progress(val stage: String, val fraction: Float, val detail: String = "")

    data class FlashResult(
        val chipMagic: Int,
        val uncompressedBytes: Int,
        val compressedBytes: Int,
        val baudUsed: Int,
        val md5: String,
        val elapsedMs: Long
    )

    class FlashException(message: String, cause: Throwable? = null) : Exception(message, cause)

    fun flash(
        port: SerialPort,
        image: ByteArray,
        offset: Int = BundledFirmware.DEFAULT_OFFSET,
        targetBaud: Int = DEFAULT_FLASH_BAUD,
        clock: () -> Long = { System.nanoTime() / 1_000_000 },     // not the time of day: that may be corrected while flashing
        sleep: (Long) -> Unit = Thread::sleep,
        onProgress: (Progress) -> Unit = {},
        log: (String) -> Unit = {}
    ): FlashResult {
        val startedMs = clock()
        BundledFirmware.validateImage(image)?.let { throw FlashException(it) }
        if (offset < 0 || offset % 0x1000 != 0) {
            throw FlashException("Flash offset 0x${Integer.toHexString(offset)} must be 4 KB aligned")
        }

        onProgress(Progress("Preparing firmware", 0.02f, "${image.size / 1024} KB"))
        val compressed = deflateZlib(image)
        val expectedMd5 = md5Hex(image)
        val numBlocks = (compressed.size + ROM_FLASH_BLOCK_SIZE - 1) / ROM_FLASH_BLOCK_SIZE
        log("flash start: raw=${image.size} B, zlib=${compressed.size} B ($numBlocks blocks), offset=0x${Integer.toHexString(offset)}, md5=$expectedMd5")

        val reader = SlipReader(port, clock)

        try {
            port.setParameters(INITIAL_BAUD)
        } catch (e: Exception) {
            throw FlashException("Could not configure USB serial at $INITIAL_BAUD baud: ${e.message}", e)
        }

        // 1. Reset ESP32 into ROM download mode and SYNC
        onProgress(Progress("Entering download mode", 0.05f, "Resetting ESP32"))
        syncWithBootloader(port, reader, clock, sleep, log)

        // 2. Verify target chip is classic ESP32
        onProgress(Progress("Checking ESP32", 0.10f))
        val chipMagic = readReg(port, reader, clock, CHIP_DETECT_MAGIC_REG)
        log("chip magic: 0x${Integer.toHexString(chipMagic)}")
        if (chipMagic != ESP32_CHIP_MAGIC) {
            throw FlashException(
                "Unsupported chip (ID 0x${Integer.toHexString(chipMagic)}; expected ESP32 0x${Integer.toHexString(ESP32_CHIP_MAGIC)})"
            )
        }

        // 3. Attach SPI flash and configure 4 MB geometry (must run on ROM before flash/MD5 commands)
        onProgress(Progress("Configuring flash", 0.12f))
        command(port, reader, clock, CMD_SPI_ATTACH, ByteArray(8), timeoutMs = 1_500)
        val spiParams = le32(0, FLASH_SIZE_4MB, 65_536, 4096, 256, 0xFFFF)
        command(port, reader, clock, CMD_SPI_SET_PARAMS, spiParams, timeoutMs = 1_500)

        // 4. Bump UART baud rate for fast compressed upload (fallback to 115200 on USB adapter error)
        var baudUsed = INITIAL_BAUD
        if (targetBaud != INITIAL_BAUD) {
            onProgress(Progress("Speeding up USB link", 0.14f, "$targetBaud baud"))
            var romSwitched = false
            try {
                // 2nd uint32 MUST be 0 on ROM bootloader
                command(port, reader, clock, CMD_CHANGE_BAUDRATE, le32(targetBaud, 0), timeoutMs = 1_000)
                romSwitched = true
                port.setParameters(targetBaud)
                sleep(50)
                port.purge()
                reader.reset()
                // Confirm high baud link works with a lightweight register read
                readReg(port, reader, clock, CHIP_DETECT_MAGIC_REG)
                baudUsed = targetBaud
                log("baud switched to $baudUsed")
            } catch (e: Exception) {
                log("baud switch to $targetBaud failed (${e.message}); falling back to $INITIAL_BAUD")
                try {
                    port.setParameters(INITIAL_BAUD)
                    sleep(50)
                    port.purge()
                    reader.reset()
                    if (romSwitched) {
                        // ESP32 ROM already switched to targetBaud; reset & re-sync at 115200 so host and ROM match.
                        syncWithBootloader(port, reader, clock, sleep, log)
                        command(port, reader, clock, CMD_SPI_ATTACH, ByteArray(8), timeoutMs = 1_500)
                        command(port, reader, clock, CMD_SPI_SET_PARAMS, spiParams, timeoutMs = 1_500)
                    }
                } catch (re: Exception) {
                    throw FlashException("Failed restoring $INITIAL_BAUD baud after speed-up failure: ${re.message}", re)
                }
            }
        }

        // 5. Erase target sectors & enter compressed write mode (FLASH_DEFL_BEGIN takes 4 uint32s on ESP32 ROM)
        onProgress(Progress("Erasing flash", 0.15f, "${image.size / 1024} KB at 0x${Integer.toHexString(offset)}"))
        val eraseTimeout = maxOf(20_000L, (image.size / 1024L) * 20L)
        command(
            port, reader, clock, CMD_FLASH_DEFL_BEGIN,
            le32(image.size, numBlocks, ROM_FLASH_BLOCK_SIZE, offset),
            timeoutMs = eraseTimeout
        )

        // 6. Stream compressed blocks (exact compressed length; XOR checksum covers chunk bytes only)
        var sentBytes = 0
        for (seq in 0 until numBlocks) {
            val start = seq * ROM_FLASH_BLOCK_SIZE
            val end = minOf(start + ROM_FLASH_BLOCK_SIZE, compressed.size)
            val chunk = compressed.copyOfRange(start, end)
            val blkHeader = le32(chunk.size, seq, 0, 0)
            val packetData = ByteArray(16 + chunk.size)
            System.arraycopy(blkHeader, 0, packetData, 0, 16)
            System.arraycopy(chunk, 0, packetData, 16, chunk.size)
            val chk = xorChecksum(chunk)

            var lastErr: Exception? = null
            var ok = false
            for (attempt in 1..MAX_WRITE_RETRIES) {
                try {
                    command(port, reader, clock, CMD_FLASH_DEFL_DATA, packetData, checksum = chk, timeoutMs = 5_000)
                    ok = true
                    break
                } catch (e: Exception) {
                    lastErr = e
                    log("block $seq/$numBlocks attempt $attempt failed: ${e.message}")
                    if (attempt < MAX_WRITE_RETRIES) {
                        sleep(30)
                        port.purge()
                        reader.reset()
                    }
                }
            }
            if (!ok) {
                throw FlashException("Failed writing block ${seq + 1}/$numBlocks: ${lastErr?.message}", lastErr)
            }

            sentBytes = end
            val pct = (seq + 1) * 100 / numBlocks
            val frac = 0.18f + 0.72f * (seq + 1).toFloat() / numBlocks.toFloat()
            onProgress(Progress("Writing firmware", frac, "$pct% · ${sentBytes / 1024}/${maxOf(1, compressed.size / 1024)} KB"))
        }

        // 7. Verify MD5 on flash BEFORE leaving ROM bootloader (never send FLASH_DEFL_END before MD5 on ROM)
        onProgress(Progress("Verifying flash MD5", 0.93f))
        val md5Timeout = maxOf(10_000L, (image.size / 1024L) * 15L)
        val md5Resp = command(
            port, reader, clock, CMD_SPI_FLASH_MD5,
            le32(offset, image.size, 0, 0),
            timeoutMs = md5Timeout
        )
        val actualMd5 = parseRomMd5(md5Resp.payload)
        log("flash md5: expected=$expectedMd5 actual=$actualMd5")
        if (actualMd5 != expectedMd5) {
            throw FlashException("Flash verification failed: MD5 mismatch (expected $expectedMd5, got $actualMd5)")
        }

        // 8. Hard-reset ESP32 to boot into newly flashed firmware
        onProgress(Progress("Restarting ESP32", 0.98f))
        hardReset(port, sleep)
        val elapsed = maxOf(0L, clock() - startedMs)
        onProgress(Progress("Done", 1.0f, "${elapsed / 1000} s · verified"))
        log("flash complete in ${elapsed} ms")
        return FlashResult(chipMagic, image.size, compressed.size, baudUsed, actualMd5, elapsed)
    }

    /** Pulse EN (RTS) cleanly while IO0 (DTR) stays deasserted so ESP32 boots normally. */
    fun hardReset(port: SerialPort, sleep: (Long) -> Unit = Thread::sleep) {
        port.setDTR(false)
        port.setRTS(true)
        sleep(100)
        port.setRTS(false)
        sleep(50)
    }

    private fun syncWithBootloader(
        port: SerialPort,
        reader: SlipReader,
        clock: () -> Long,
        sleep: (Long) -> Unit,
        log: (String) -> Unit
    ) {
        val syncData = ByteArray(36).apply {
            this[0] = 0x07
            this[1] = 0x07
            this[2] = 0x12
            this[3] = 0x20
            for (i in 4 until 36) this[i] = 0x55
        }
        val resetDelaysMs = longArrayOf(100, 100, 250, 50, 250, 150, 300)
        for ((attempt, delayMs) in resetDelaysMs.withIndex()) {
            // Classic auto-reset sequence: EN=LOW (RTS=true) -> IO0=LOW (DTR=true), EN=HIGH (RTS=false)
            port.setDTR(false)
            port.setRTS(true)
            sleep(delayMs)
            port.setDTR(true)
            port.setRTS(false)
            sleep(50)
            port.setDTR(false)
            sleep(50)

            port.purge()
            reader.reset()

            for (probe in 1..4) {
                try {
                    sendCommand(port, CMD_SYNC, syncData, checksum = 0)
                    readResponse(reader, clock, CMD_SYNC, timeoutMs = 250)
                    // Drain up to 7 trailing SYNC echoes from the ROM bootloader
                    for (extra in 0 until 7) {
                        val f = reader.nextFrame(timeoutMs = 35) ?: break
                        if (f.size < 2 || (f[1].toInt() and 0xFF) != CMD_SYNC) break
                    }
                    log("bootloader synced on reset attempt ${attempt + 1} (delay ${delayMs}ms, probe $probe)")
                    return
                } catch (_: Exception) {
                    // Try next SYNC probe
                }
            }
            log("sync attempt ${attempt + 1} timed out")
        }
        throw FlashException("ESP32 did not enter download mode. Check USB cable or hold BOOT while tapping Update.")
    }

    private fun readReg(port: SerialPort, reader: SlipReader, clock: () -> Long, addr: Int): Int =
        command(port, reader, clock, CMD_READ_REG, le32(addr), timeoutMs = 1_000).value

    private data class Response(val value: Int, val payload: ByteArray)

    private fun command(
        port: SerialPort,
        reader: SlipReader,
        clock: () -> Long,
        cmd: Int,
        data: ByteArray,
        checksum: Int = 0,
        timeoutMs: Long = 3_000
    ): Response {
        sendCommand(port, cmd, data, checksum)
        return readResponse(reader, clock, cmd, timeoutMs)
    }

    private fun sendCommand(port: SerialPort, cmd: Int, data: ByteArray, checksum: Int) {
        val raw = ByteArray(8 + data.size)
        raw[0] = 0x00 // request
        raw[1] = (cmd and 0xFF).toByte()
        raw[2] = (data.size and 0xFF).toByte()
        raw[3] = ((data.size ushr 8) and 0xFF).toByte()
        raw[4] = (checksum and 0xFF).toByte()
        raw[5] = ((checksum ushr 8) and 0xFF).toByte()
        raw[6] = ((checksum ushr 16) and 0xFF).toByte()
        raw[7] = ((checksum ushr 24) and 0xFF).toByte()
        System.arraycopy(data, 0, raw, 8, data.size)
        port.write(slipEncode(raw), 1_000)
    }

    private fun readResponse(
        reader: SlipReader,
        clock: () -> Long,
        expectedCmd: Int,
        timeoutMs: Long
    ): Response {
        val deadline = clock() + timeoutMs
        while (true) {
            val rem = deadline - clock()
            if (rem <= 0) throw FlashException("Timed out waiting for ROM response to 0x${Integer.toHexString(expectedCmd)}")
            val frame = reader.nextFrame(rem)
                ?: throw FlashException("Timed out waiting for ROM response to 0x${Integer.toHexString(expectedCmd)}")
            if (frame.size < 8) continue
            val dir = frame[0].toInt() and 0xFF
            val cmd = frame[1].toInt() and 0xFF
            if (dir != 0x01 || cmd != expectedCmd) continue
            val size = (frame[2].toInt() and 0xFF) or ((frame[3].toInt() and 0xFF) shl 8)
            if (frame.size < 8 + size || size < 4) {
                throw FlashException("Malformed ROM response for 0x${Integer.toHexString(cmd)} (frame=${frame.size}, size=$size)")
            }
            val value = u32LE(frame, 4)
            val statusIdx = 8 + size - 4
            val status = frame[statusIdx].toInt() and 0xFF
            val errCode = frame[statusIdx + 1].toInt() and 0xFF
            if (status != 0) {
                throw FlashException("ESP32 ROM rejected 0x${Integer.toHexString(cmd)} (status=$status, err=0x${Integer.toHexString(errCode)})")
            }
            val payload = frame.copyOfRange(8, statusIdx)
            return Response(value, payload)
        }
    }

    private fun parseRomMd5(payload: ByteArray): String = when {
        payload.size >= 32 -> String(payload, 0, 32, Charsets.US_ASCII).lowercase(Locale.US)
        payload.size == 16 -> payload.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
        else -> throw FlashException("Unexpected SPI_FLASH_MD5 payload length: ${payload.size}")
    }

    internal fun slipEncode(payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 16)
        out.write(SLIP_END)
        for (b in payload) {
            when (val v = b.toInt() and 0xFF) {
                SLIP_END -> {
                    out.write(SLIP_ESC)
                    out.write(SLIP_ESC_END)
                }
                SLIP_ESC -> {
                    out.write(SLIP_ESC)
                    out.write(SLIP_ESC_ESC)
                }
                else -> out.write(v)
            }
        }
        out.write(SLIP_END)
        return out.toByteArray()
    }

    internal fun xorChecksum(data: ByteArray, offset: Int = 0, len: Int = data.size): Int {
        var chk = 0xEF
        for (i in offset until offset + len) {
            chk = chk xor (data[i].toInt() and 0xFF)
        }
        return chk and 0xFF
    }

    internal fun deflateZlib(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, false)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream(maxOf(256, data.size / 2))
            val buf = ByteArray(16 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
                else if (deflater.needsInput()) break
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    internal fun md5Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(data)
        return digest.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
    }

    internal fun le32(vararg values: Int): ByteArray {
        val out = ByteArray(values.size * 4)
        for ((i, v) in values.withIndex()) {
            val base = i * 4
            out[base] = (v and 0xFF).toByte()
            out[base + 1] = ((v ushr 8) and 0xFF).toByte()
            out[base + 2] = ((v ushr 16) and 0xFF).toByte()
            out[base + 3] = ((v ushr 24) and 0xFF).toByte()
        }
        return out
    }

    internal fun u32LE(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)

    /** Buffered SLIP frame reader preserving back-to-back frames delivered in a single USB read. */
    private class SlipReader(
        private val port: SerialPort,
        private val clock: () -> Long
    ) {
        private val rxBuf = ByteArray(4096)
        private var rxPos = 0
        private var rxLen = 0
        private val frame = ByteArrayOutputStream(256)
        private var inFrame = false
        private var escaped = false

        fun reset() {
            rxPos = 0
            rxLen = 0
            frame.reset()
            inFrame = false
            escaped = false
        }

        fun nextFrame(timeoutMs: Long): ByteArray? {
            val deadline = clock() + timeoutMs
            while (true) {
                while (rxPos < rxLen) {
                    val b = rxBuf[rxPos++].toInt() and 0xFF
                    if (!inFrame) {
                        if (b == SLIP_END) {
                            inFrame = true
                            escaped = false
                            frame.reset()
                        }
                        continue
                    }
                    when {
                        b == SLIP_END -> {
                            escaped = false
                            if (frame.size() > 0) {
                                val out = frame.toByteArray()
                                frame.reset()
                                return out
                            }
                        }
                        escaped -> {
                            escaped = false
                            when (b) {
                                SLIP_ESC_END -> appendByte(SLIP_END)
                                SLIP_ESC_ESC -> appendByte(SLIP_ESC)
                                else -> {
                                    // Invalid SLIP escape: discard corrupted frame
                                    inFrame = false
                                    frame.reset()
                                }
                            }
                        }
                        b == SLIP_ESC -> escaped = true
                        else -> appendByte(b)
                    }
                }
                val rem = deadline - clock()
                if (rem <= 0) return null
                rxPos = 0
                rxLen = try {
                    port.read(rxBuf, minOf(200L, rem).toInt().coerceAtLeast(1))
                } catch (_: Exception) {
                    0
                }
            }
        }

        private fun appendByte(b: Int) {
            if (frame.size() < 4096) frame.write(b)
            else {
                inFrame = false
                escaped = false
                frame.reset()
            }
        }
    }
}
