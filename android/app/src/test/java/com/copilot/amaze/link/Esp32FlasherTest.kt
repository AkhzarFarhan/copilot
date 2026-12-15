package com.copilot.amaze.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.Inflater

class Esp32FlasherTest {

    @Test
    fun slipEncodeEscapesSpecialBytesAndFrames() {
        val raw = byteArrayOf(0x00, 0xC0.toByte(), 0xDB.toByte(), 0x42, 0xC0.toByte())
        val expected = byteArrayOf(
            0xC0.toByte(),
            0x00,
            0xDB.toByte(), 0xDC.toByte(),
            0xDB.toByte(), 0xDD.toByte(),
            0x42,
            0xDB.toByte(), 0xDC.toByte(),
            0xC0.toByte()
        )
        assertArrayEquals(expected, Esp32Flasher.slipEncode(raw))
    }

    @Test
    fun xorChecksumUses0xEfSeedOverPayloadSlice() {
        val buf = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0x10, 0x20, 0x05)
        // Expected: 0xEF ^ 0x10 ^ 0x20 ^ 0x05 = 0xDA
        assertEquals(0xDA, Esp32Flasher.xorChecksum(buf, offset = 2, len = 3))
    }

    @Test
    fun validateImageChecksBoundsAlignmentAndHeaderMagic() {
        assertNotNull(BundledFirmware.validateImage(ByteArray(1024) { 0xE9.toByte() }))
        assertNotNull(BundledFirmware.validateImage(ByteArray(BundledFirmware.MAX_APP_SIZE + 4) { 0xE9.toByte() }))
        assertNotNull(BundledFirmware.validateImage(ByteArray(70_001) { 0xE9.toByte() }))
        val badMagic = ByteArray(64 * 1024) { 0x00 }
        assertNotNull(BundledFirmware.validateImage(badMagic))

        val good = ByteArray(64 * 1024).apply { this[0] = 0xE9.toByte() }
        assertNull(BundledFirmware.validateImage(good))
    }

    @Test
    fun parseManifestValidatesFieldsAndRejectsBadJson() {
        val sha = BundledFirmware.sha256Hex(byteArrayOf(1, 2, 3))
        val valid = """{"fw":"copilot-1.2","build":"2026-12-15 07:00 UTC","size":1310720,"sha256":"$sha","offset":65536,"commit":"abc1234"}"""
        val info = BundledFirmware.parseManifest(valid)!!
        assertEquals("copilot-1.2", info.fw)
        assertEquals("2026-12-15 07:00 UTC", info.build)
        assertEquals(1_310_720, info.size)
        assertEquals(sha, info.sha256)
        assertEquals(0x10000, info.offset)
        assertEquals("abc1234", info.commit)

        assertNull(BundledFirmware.parseManifest("""{"fw":"copilot-1.2","build":"x","size":10,"sha256":"$sha"}"""))
        assertNull(BundledFirmware.parseManifest("""{"fw":"copilot-1.2","build":"x","size":1310720,"sha256":"not-hex"}"""))
        assertNull(BundledFirmware.parseManifest("not json"))
    }

    @Test
    fun flashFullFlowWithCompressionAndMd5Verify() {
        val image = fakeFirmwareImage(92 * 1024)
        val rom = FakeEsp32Rom(expectedImage = image)
        val progress = ArrayList<Esp32Flasher.Progress>()
        var now = 1_000L

        val res = Esp32Flasher.flash(
            port = rom,
            image = image,
            clock = { now++ },
            sleep = { ms -> now += ms },
            onProgress = { progress += it }
        )

        assertEquals(Esp32Flasher.ESP32_CHIP_MAGIC, res.chipMagic)
        assertEquals(image.size, res.uncompressedBytes)
        assertEquals(460_800, res.baudUsed)
        assertEquals(Esp32Flasher.md5Hex(image), res.md5)
        assertArrayEquals(image, rom.reassembledDecompressed())
        assertTrue(0x12 !in rom.commandsSeen) // never call FLASH_DEFL_END before MD5 on ROM
        assertTrue(rom.commandsSeen.containsAll(listOf(0x08, 0x0A, 0x0D, 0x0B, 0x0F, 0x10, 0x11, 0x13)))
        assertEquals(1.0f, progress.last().fraction, 0.001f)
        // Last reset actions must be hardReset: DTR=false, RTS=true then RTS=false
        val tail = rom.pinEvents.takeLast(3)
        assertEquals(listOf("DTR=false", "RTS=true", "RTS=false"), tail)
    }

    @Test
    fun flashFallsBackTo115200WhenBaudChangeRejected() {
        val image = fakeFirmwareImage(68 * 1024)
        val rom = FakeEsp32Rom(expectedImage = image, rejectBaudChange = true)
        var now = 0L

        val res = Esp32Flasher.flash(
            port = rom,
            image = image,
            clock = { now++ },
            sleep = { ms -> now += ms }
        )

        assertEquals(115_200, res.baudUsed)
        assertArrayEquals(image, rom.reassembledDecompressed())
    }

    @Test
    fun flashRetriesCompressedBlockOnTransientError() {
        val image = fakeFirmwareImage(72 * 1024)
        val rom = FakeEsp32Rom(expectedImage = image, failBlockOnceSeq = 2)
        var now = 0L

        val res = Esp32Flasher.flash(
            port = rom,
            image = image,
            clock = { now++ },
            sleep = { ms -> now += ms }
        )

        assertEquals(Esp32Flasher.md5Hex(image), res.md5)
        assertArrayEquals(image, rom.reassembledDecompressed())
        assertTrue(rom.blockFailuresInjected == 1)
    }

    @Test
    fun flashFailsOnMd5Mismatch() {
        val image = fakeFirmwareImage(64 * 1024)
        val rom = FakeEsp32Rom(expectedImage = image, corruptMd5 = true)
        var now = 0L

        val ex = assertThrows(Esp32Flasher.FlashException::class.java) {
            Esp32Flasher.flash(port = rom, image = image, clock = { now++ }, sleep = { ms -> now += ms })
        }
        assertTrue(ex.message ?: "", (ex.message ?: "").contains("MD5 mismatch"))
    }

    @Test
    fun flashFailsOnWrongChipMagic() {
        val image = fakeFirmwareImage(64 * 1024)
        val rom = FakeEsp32Rom(expectedImage = image, chipMagic = 0x12345678)
        var now = 0L

        val ex = assertThrows(Esp32Flasher.FlashException::class.java) {
            Esp32Flasher.flash(port = rom, image = image, clock = { now++ }, sleep = { ms -> now += ms })
        }
        assertTrue(ex.message ?: "", (ex.message ?: "").contains("Unsupported chip"))
    }

    @Test
    fun flashFailsWhenBootloaderSilent() {
        val image = fakeFirmwareImage(64 * 1024)
        val silentPort = object : Esp32Flasher.SerialPort {
            override fun setParameters(baudRate: Int) {}
            override fun setDTR(value: Boolean) {}
            override fun setRTS(value: Boolean) {}
            override fun purge() {}
            override fun write(data: ByteArray, timeoutMs: Int) {}
            override fun read(buf: ByteArray, timeoutMs: Int): Int = 0
        }
        var now = 0L

        val ex = assertThrows(Esp32Flasher.FlashException::class.java) {
            Esp32Flasher.flash(port = silentPort, image = image, clock = { now += 60L; now }, sleep = { ms -> now += ms })
        }
        assertTrue(ex.message ?: "", (ex.message ?: "").contains("download mode"))
    }

    private fun fakeFirmwareImage(size: Int): ByteArray {
        val rnd = Random(42)
        val bytes = ByteArray(size)
        // Mix compressible runs and pseudo-random bytes so zlib spans multiple 1024-B blocks.
        for (i in 0 until size step 64) {
            if ((i / 64) % 3 == 0) {
                for (j in i until minOf(size, i + 64)) bytes[j] = 0xAA.toByte()
            } else {
                val seg = ByteArray(minOf(64, size - i))
                rnd.nextBytes(seg)
                System.arraycopy(seg, 0, bytes, i, seg.size)
            }
        }
        bytes[0] = 0xE9.toByte()
        return bytes
    }

    /** In-memory ESP32 ROM bootloader speaking the Espressif SLIP serial protocol. */
    private class FakeEsp32Rom(
        private val expectedImage: ByteArray,
        private val chipMagic: Int = Esp32Flasher.ESP32_CHIP_MAGIC,
        private val rejectBaudChange: Boolean = false,
        private val failBlockOnceSeq: Int? = null,
        private val corruptMd5: Boolean = false
    ) : Esp32Flasher.SerialPort {

        val commandsSeen = ArrayList<Int>()
        val pinEvents = ArrayList<String>()
        var blockFailuresInjected = 0

        private var baud = 115_200
        private var dtr = false
        private var rts = false
        private var inBootloader = false

        private val txQueue = ByteArrayOutputStream()
        private var txSnapshot = ByteArray(0)
        private var txPos = 0

        private val compressedBlocks = ByteArrayOutputStream()
        private var expectedSeq = 0
        private var totalBlocks = -1
        private var spiAttached = false
        private var flashSizeSet = 0

        override fun setParameters(baudRate: Int) {
            baud = baudRate
        }

        override fun setDTR(value: Boolean) {
            dtr = value
            pinEvents += "DTR=$value"
        }

        override fun setRTS(value: Boolean) {
            val prevRts = rts
            rts = value
            pinEvents += "RTS=$value"
            // Classic auto-reset releases EN (RTS transitions true -> false) while IO0 is low (DTR=true).
            if (prevRts && !value && dtr) {
                inBootloader = true
            } else if (prevRts && !value && !dtr) {
                inBootloader = false
            }
        }

        override fun purge() {
            txQueue.reset()
            txSnapshot = ByteArray(0)
            txPos = 0
        }

        override fun write(data: ByteArray, timeoutMs: Int) {
            val frames = decodeAllSlipFrames(data)
            for (pkt in frames) {
                require(pkt.size >= 8) { "Short request packet ${pkt.size}" }
                require(pkt[0].toInt() == 0x00) { "Expected dir=0" }
                val cmd = pkt[1].toInt() and 0xFF
                val size = (pkt[2].toInt() and 0xFF) or ((pkt[3].toInt() and 0xFF) shl 8)
                val chk = Esp32Flasher.u32LE(pkt, 4)
                val body = pkt.copyOfRange(8, 8 + size)
                if (!inBootloader) continue
                commandsSeen += cmd
                handleCmd(cmd, chk, body)
            }
        }

        override fun read(buf: ByteArray, timeoutMs: Int): Int {
            if (txPos >= txSnapshot.size) {
                val pending = txQueue.toByteArray()
                if (pending.isEmpty()) return 0
                txQueue.reset()
                txSnapshot = pending
                txPos = 0
            }
            val take = minOf(buf.size, txSnapshot.size - txPos)
            System.arraycopy(txSnapshot, txPos, buf, 0, take)
            txPos += take
            return take
        }

        fun reassembledDecompressed(): ByteArray {
            val deflated = compressedBlocks.toByteArray()
            val inf = Inflater(false)
            try {
                inf.setInput(deflated)
                val out = ByteArrayOutputStream()
                val tmp = ByteArray(4096)
                while (!inf.finished()) {
                    val n = inf.inflate(tmp)
                    if (n > 0) out.write(tmp, 0, n)
                    else if (inf.needsInput()) break
                }
                return out.toByteArray()
            } finally {
                inf.end()
            }
        }

        private fun handleCmd(cmd: Int, chk: Int, body: ByteArray) {
            when (cmd) {
                Esp32Flasher.CMD_SYNC -> {
                    require(baud == 115_200)
                    // Simulate typical ROM boot banner text arriving before first SLIP frame
                    txQueue.write("ets Jul 29 2019 12:21:46\r\nwaiting for download\r\n".toByteArray())
                    // Emit 5 SYNC echoes just like real ESP32 ROM
                    repeat(5) { emitResponse(cmd, 0x20120707) }
                }
                Esp32Flasher.CMD_READ_REG -> {
                    val addr = Esp32Flasher.u32LE(body, 0)
                    val valOut = if (addr == 0x40001000) chipMagic else 0
                    emitResponse(cmd, valOut)
                }
                Esp32Flasher.CMD_SPI_ATTACH -> {
                    require(body.size == 8 && body.all { it == 0.toByte() })
                    spiAttached = true
                    emitResponse(cmd, 0)
                }
                Esp32Flasher.CMD_SPI_SET_PARAMS -> {
                    require(spiAttached && body.size == 24)
                    flashSizeSet = Esp32Flasher.u32LE(body, 4)
                    emitResponse(cmd, 0)
                }
                Esp32Flasher.CMD_CHANGE_BAUDRATE -> {
                    require(body.size == 8 && Esp32Flasher.u32LE(body, 4) == 0)
                    if (rejectBaudChange) {
                        emitResponse(cmd, 0, status = 1, err = 0x05)
                    } else {
                        emitResponse(cmd, 0)
                    }
                }
                Esp32Flasher.CMD_FLASH_DEFL_BEGIN -> {
                    require(spiAttached && flashSizeSet == 4 * 1024 * 1024 && body.size == 16)
                    val eraseSize = Esp32Flasher.u32LE(body, 0)
                    totalBlocks = Esp32Flasher.u32LE(body, 4)
                    val blockSize = Esp32Flasher.u32LE(body, 8)
                    val offset = Esp32Flasher.u32LE(body, 12)
                    require(eraseSize == expectedImage.size)
                    require(blockSize == Esp32Flasher.ROM_FLASH_BLOCK_SIZE)
                    require(offset == BundledFirmware.DEFAULT_OFFSET)
                    compressedBlocks.reset()
                    expectedSeq = 0
                    emitResponse(cmd, 0)
                }
                Esp32Flasher.CMD_FLASH_DEFL_DATA -> {
                    require(body.size >= 16)
                    val chunkLen = Esp32Flasher.u32LE(body, 0)
                    val seq = Esp32Flasher.u32LE(body, 4)
                    require(body.size == 16 + chunkLen)
                    val actualChk = Esp32Flasher.xorChecksum(body, 16, chunkLen)
                    require(chk == actualChk) { "Checksum mismatch seq=$seq expected=$actualChk actual=$chk" }
                    if (failBlockOnceSeq != null && seq == failBlockOnceSeq && blockFailuresInjected == 0) {
                        blockFailuresInjected++
                        emitResponse(cmd, 0, status = 1, err = 0x07)
                        return
                    }
                    require(seq == expectedSeq) { "Unexpected seq=$seq expected=$expectedSeq" }
                    expectedSeq++
                    compressedBlocks.write(body, 16, chunkLen)
                    emitResponse(cmd, 0)
                }
                Esp32Flasher.CMD_SPI_FLASH_MD5 -> {
                    require(expectedSeq == totalBlocks && body.size == 16)
                    val offset = Esp32Flasher.u32LE(body, 0)
                    val size = Esp32Flasher.u32LE(body, 4)
                    require(offset == BundledFirmware.DEFAULT_OFFSET && size == expectedImage.size)
                    val actualBytes = reassembledDecompressed()
                    val md5 = Esp32Flasher.md5Hex(actualBytes)
                    val outMd5 = if (corruptMd5) "0".repeat(32) else md5
                    emitResponse(cmd, 0, payload = outMd5.toByteArray(Charsets.US_ASCII))
                }
                else -> error("Unexpected command 0x${Integer.toHexString(cmd)}")
            }
        }

        private fun emitResponse(
            cmd: Int,
            value: Int,
            payload: ByteArray = ByteArray(0),
            status: Int = 0,
            err: Int = 0
        ) {
            val size = payload.size + 4
            val frame = ByteArray(8 + size)
            frame[0] = 0x01
            frame[1] = (cmd and 0xFF).toByte()
            frame[2] = (size and 0xFF).toByte()
            frame[3] = ((size ushr 8) and 0xFF).toByte()
            System.arraycopy(Esp32Flasher.le32(value), 0, frame, 4, 4)
            System.arraycopy(payload, 0, frame, 8, payload.size)
            frame[8 + payload.size] = status.toByte()
            frame[8 + payload.size + 1] = err.toByte()
            txQueue.write(Esp32Flasher.slipEncode(frame))
        }

        private fun decodeAllSlipFrames(bytes: ByteArray): List<ByteArray> {
            val out = ArrayList<ByteArray>()
            var cur: ByteArrayOutputStream? = null
            var esc = false
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                if (v == 0xC0) {
                    esc = false
                    val c = cur
                    if (c != null && c.size() > 0) {
                        out += c.toByteArray()
                        cur = ByteArrayOutputStream()
                    } else if (cur == null) {
                        cur = ByteArrayOutputStream()
                    }
                    continue
                }
                val c = cur ?: continue
                if (esc) {
                    esc = false
                    when (v) {
                        0xDC -> c.write(0xC0)
                        0xDD -> c.write(0xDB)
                    }
                } else if (v == 0xDB) {
                    esc = true
                } else {
                    c.write(v)
                }
            }
            return out
        }
    }
}
