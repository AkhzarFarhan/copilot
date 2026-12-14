package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class ConsoleTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val t0 = 1_765_699_200_000L   // 2025-12-14 08:00:00 UTC

    @Test fun replayedEspEntriesAreDropped() {
        val c = Console()
        assertNotNull(c.add('W', "OBD", "elm_not_found", "Scanner not found", wallMs = t0, espBoot = 7, espN = 1))
        assertNull(c.add('W', "OBD", "elm_not_found", "Scanner not found", wallMs = t0 + 5_000, espBoot = 7, espN = 1))
        assertNotNull(c.add('W', "OBD", "elm_not_found", "Scanner not found", wallMs = t0, espBoot = 8, espN = 1))
        assertEquals(2, c.entries().size)
    }

    @Test fun appRepeatsFoldIntoACount() {
        val c = Console()
        c.add('E', "USB", "usb_io_failed", "broke", detail = "IOException", wallMs = t0)
        val v = c.version
        c.add('E', "USB", "usb_io_failed", "broke", detail = "IOException", wallMs = t0 + 60_000)
        assertTrue(c.version > v)
        val one = c.entries().single()
        assertEquals(2, one.count)
        assertEquals(t0 + 60_000, one.lastWallMs)
        // Another detail, something in between, or 10 minutes later: a new line
        c.add('E', "USB", "usb_io_failed", "broke", detail = "other", wallMs = t0 + 70_000)
        c.add('E', "USB", "usb_io_failed", "broke", detail = "other", wallMs = t0 + 70_000 + Console.REPEAT_WINDOW_MS)
        assertEquals(3, c.entries().size)
    }

    @Test fun keepsTheNewestCapEntries() {
        val c = Console(cap = 5)
        repeat(8) { c.add('I', "APP", "x$it", "m", wallMs = t0 + it) }
        assertEquals(listOf("x3", "x4", "x5", "x6", "x7"), c.entries().map { it.code })
    }

    @Test fun problemsAreNewestFirstAndRecent() {
        val c = Console()
        c.add('W', "USB", "a", "m", wallMs = t0)
        c.add('I', "APP", "b", "m", wallMs = t0 + 1)
        c.add('E', "OBD", "c", "m", wallMs = t0 + 2)
        assertEquals(listOf("c", "a"), c.problems(0).map { it.code })
        assertEquals(listOf("c"), c.problems(t0 + 1).map { it.code })
        assertEquals(listOf("c"), c.problems(0, max = 1).map { it.code })
    }

    @Test fun saveAndLoadRoundTrip() {
        val c = Console()
        c.add('W', "OBD", "ecu_no_reply", "No reply", hint = "Ignition ON?", detail = "NO DATA 12.4V", wallMs = t0, espBoot = 3, espN = 9, espT = 42_000)
        c.add('I', "APP", "app_start", "Started", wallMs = t0 + 1_000)
        val back = Console().apply { load(c.save()) }
        assertEquals(c.entries(), back.entries())
        // The loaded console still knows which ESP32 entries it has
        assertNull(back.add('W', "OBD", "ecu_no_reply", "No reply", wallMs = t0, espBoot = 3, espN = 9))
        // and continues the sequence
        assertEquals(3L, back.add('I', "APP", "x", "m", wallMs = t0 + 2_000)!!.seq)
        // Junk lines are skipped
        val junk = Console().apply { load("not json\n{\"code\":\"a\",\"wall\":1}\n{}") }
        assertEquals(listOf("a"), junk.entries().map { it.code })
    }

    @Test fun clearEmptiesTheConsole() {
        val c = Console()
        c.add('I', "APP", "a", "m", wallMs = t0)
        c.clear()
        assertTrue(c.entries().isEmpty())
    }

    @Test fun reportReadsWell() {
        val c = Console()
        c.add('E', "USB", "usb_io_failed", "The USB link broke.", hint = "Check the cable.", detail = "IOException: gone", wallMs = t0)
        c.add('E', "USB", "usb_io_failed", "The USB link broke.", hint = "Check the cable.", detail = "IOException: gone", wallMs = t0 + 30_000)
        c.add('W', "OBD", "elm_not_found", "Scanner not found.", detail = "name OBDII; try 3, 40s", wallMs = t0 + 60_000, espBoot = 12, espN = 4, espT = 61_500)
        c.add('E', "APP", "app_crash", "The app crashed.", detail = "java.lang.Boom\n\tat a.b(C.kt:1)", wallMs = t0 + 86_400_000)
        val text = Console.report(c.entries(), listOf("Head", "Line 2"), utc)
        val expected = """
            Head
            Line 2
            Entries: 3 (2 errors, 1 warnings)

            == 2025-12-14 ==
            08:00:00  E  USB   usb_io_failed  The USB link broke.  (×2, last 08:00:30)
                              IOException: gone
                              → Check the cable.
            08:01:00  W  OBD   elm_not_found  Scanner not found.
                              name OBDII; try 3, 40s · ESP32 boot 12, 61s after start

            == 2025-12-15 ==
            08:00:00  E  APP   app_crash  The app crashed.
                              java.lang.Boom
                              	at a.b(C.kt:1)

        """.trimIndent()
        assertEquals(expected, text)
        assertFalse(text.contains("null"))
    }
}
