package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.TimeZone

class TraceTest {
    private var wall = 1_765_699_200_000L

    @Test fun keepsTheNewestCapEntries() {
        val t = Trace(cap = 3) { wall++ }
        for (i in 1..5) t.add("USB", "e$i")
        assertEquals(listOf("e3", "e4", "e5"), t.entries().map { it.text })
        assertEquals(listOf(3L, 4L, 5L), t.entries().map { it.seq })
        assertEquals(listOf("e4", "e5"), t.last(2).map { it.text })
        assertEquals(5L, t.version)
        t.clear()
        assertEquals(0, t.size())
    }

    @Test fun cleanEscapesControlCharactersAndCutsLongText() {
        assertEquals("plain", Trace.clean("plain"))
        assertEquals("a\\r\\nb\\t\\x01", Trace.clean("a\r\nb\t\u0001"))
        val long = "x".repeat(700)
        assertTrue(Trace.clean(long).endsWith("…(700)"))
        assertEquals(600 + "…(700)".length, Trace.clean(long).length)
    }

    @Test fun hexDumpsTheFirstBytes() {
        val b = byteArrayOf(0x7B, 0x22, 0x00, 0xFF.toByte())
        assertEquals("7B 22 00 FF", Trace.hex(b, 4))
        assertEquals("7B 22 …(4)", Trace.hex(b, 4, max = 2))
    }

    @Test fun renderIsOneLinePerEntry() {
        val t = Trace { 1_765_699_200_123L }
        t.add("USB", "open")
        t.add("ESP.BT", "found")
        val text = Trace.render(t.entries(), TimeZone.getTimeZone("UTC"))
        assertEquals("08:00:00.123 USB      open\n08:00:00.123 ESP.BT   found\n", text)
    }

    @Test fun writesRotatesAndReadsBackTheFile() {
        val dir = Files.createTempDirectory("trace").toFile()
        try {
            val t = Trace(rotateBytes = 200) { wall }
            t.add("LIFE", "before init")
            t.init(dir)
            t.add("USB", "a".repeat(150))
            t.flush()
            assertTrue(File(dir, Trace.FILE).readText().contains("before init"))
            t.add("USB", "second")
            t.flush() // the file is over 200 bytes now: rotated first
            assertTrue(File(dir, Trace.OLD_FILE).exists())
            val all = t.fileText()
            assertTrue(all.indexOf("before init") < all.indexOf("second"))
            t.clear()
            assertFalse(File(dir, Trace.FILE).exists())
            assertFalse(File(dir, Trace.OLD_FILE).exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
