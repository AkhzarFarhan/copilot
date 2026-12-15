package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkDoctorTest {
    private var wall = 1_765_699_200_000L
    private val console = Console()
    private val doc = LinkDoctor(console) { wall }
    private fun codes() = console.entries().map { it.code }

    /** Ticks once a second from [from] to [to] (elapsed ms), [line] saying when the last line came. */
    private fun run(from: Long, to: Long, obd: Boolean = false, hb: Boolean = false, espProblem: Long? = null, junk: (Long) -> Long = { 0 }, json: (Long) -> Long = { 0 }, line: (Long) -> Long?) {
        var t = from
        while (t <= to) {
            doc.tick(t, true, line(t), junk(t), json(t), obd, espProblem, hb)
            t += 1_000
        }
    }

    @Test fun everyCodeHasATextAndSource() {
        for ((code, t) in LinkDoctor.TEXTS) {
            assertTrue(code, t.msg.isNotBlank())
            assertTrue(code, t.src in setOf("USB", "ESP32", "OBD", "APP"))
            assertTrue(code, t.lvl in setOf('E', 'W', 'I'))
            if (t.lvl != 'I') assertTrue("$code needs a hint", !t.hint.isNullOrBlank())
        }
        assertEquals("OBD", LinkDoctor.espSource("elm_lost_bt"))
        assertEquals("OBD", LinkDoctor.espSource("ecu_no_reply"))
        assertEquals("USB", LinkDoctor.espSource("app_lost"))
        assertEquals("ESP32", LinkDoctor.espSource("boot_brownout"))
    }

    @Test fun silentEsp32AfterOpen() {
        doc.onOpened(10_000)
        run(10_000, 24_000) { null }
        assertEquals(listOf("esp_silent"), codes())
        // Lines start: recovered
        run(25_000, 26_000) { it }
        assertEquals(listOf("esp_silent", "esp_ok"), codes())
    }

    @Test fun stoppedAfterTalking() {
        doc.onOpened(0)
        run(0, 5_000) { it }
        run(6_000, 19_000) { 5_000 }
        assertEquals(listOf("esp_stopped"), codes())
        assertEquals('E', console.entries().single().lvl)
    }

    @Test fun linesFromBeforeTheOpenDoNotCount() {
        doc.onOpened(100_000)
        run(100_000, 114_000) { 50_000 }
        assertEquals(listOf("esp_silent"), codes())
    }

    @Test fun unreadableDataIsLoggedOncePerOpen() {
        doc.onOpened(0)
        run(0, 30_000, junk = { it / 100 }) { it }
        assertEquals(listOf("esp_garbage"), codes())
        doc.onClosed()
        doc.onOpened(40_000)
        // JSON comes along with the junk: fine
        run(40_000, 60_000, junk = { it / 100 }, json = { it / 100 }) { it }
        assertEquals(listOf("esp_garbage"), codes())
    }

    @Test fun noEngineDataAfterAMinute() {
        doc.onOpened(0)
        run(0, 59_000) { it }
        assertTrue(codes().isEmpty())
        run(60_000, 70_000) { it }
        assertEquals(listOf("obd_none"), codes())
        run(71_000, 72_000, obd = true) { it }
        assertEquals(listOf("obd_none", "obd_ok"), codes())
    }

    @Test fun noEngineDataIsNotRepeatedWhenTheEsp32AlreadyExplainedIt() {
        doc.onOpened(0)
        run(0, 120_000, espProblem = wall - 60_000) { it }
        assertTrue(codes().isEmpty())
    }

    @Test fun noEngineDataTriggersWithFiveSecondDiagCadence() {
        doc.onOpened(0)
        run(0, 62_000) { t -> (t / 5_000L) * 5_000L }
        assertEquals(listOf("obd_none"), codes())
    }

    @Test fun pausedHeartbeats() {
        doc.onOpened(0)
        run(0, 9_000, obd = true, hb = true) { it }
        assertTrue(codes().isEmpty())
        run(10_000, 12_000, obd = true, hb = true) { it }
        assertEquals(listOf("app_hb_paused"), codes())
        run(13_000, 14_000, obd = true) { it }
        assertEquals(listOf("app_hb_paused", "app_hb_ok"), codes())
    }

    @Test fun closedLinkIsQuiet() {
        repeat(100) { doc.tick(it * 1_000L, false, null, 0, 0, false, null, true) }
        assertTrue(codes().isEmpty())
    }

    @Test fun bootLoop() {
        doc.onBoot(0, "copilot-1.1", "BROWNOUT", 10)
        doc.onBoot(60_000, "copilot-1.1", "BROWNOUT", 11)
        assertEquals(listOf("esp_start", "esp_start"), codes())
        doc.onBoot(120_000, "copilot-1.1", "BROWNOUT", 12)
        assertEquals(listOf("esp_start", "esp_start", "esp_start", "esp_boot_loop"), codes())
        assertEquals("copilot-1.1, reset BROWNOUT, boot 10", console.entries().first().detail)
        // Starts spread out are fine
        doc.onBoot(1_000_000, null, null, null)
        doc.onBoot(2_000_000, null, null, null)
        doc.onBoot(3_000_000, null, null, null)
        assertEquals(1, codes().count { it == "esp_boot_loop" })
    }

    @Test fun oldFirmwareIsPointedOutOnce() {
        doc.onFirmware("copilot-1.0")
        doc.onFirmware("copilot-1.0")
        assertEquals(listOf("esp_old_fw"), codes())
        val c2 = Console()
        LinkDoctor(c2) { wall }.apply { onFirmware(null); onFirmware("copilot-1.1"); onFirmware("copilot-1.0") }
        assertTrue(c2.entries().isEmpty())
    }

    @Test fun usbStatesAreLoggedOnChange() {
        doc.onUsb("usb_no_device", null)
        doc.onUsb("usb_no_device", null)
        doc.onUsb("usb_open", "10C4:EA60 CP2102")
        doc.onUsb("usb_io_failed", "IOException")
        doc.onUsb("usb_io_failed", "IOException")   // folded by the console
        doc.onUsb("usb_no_device", null)
        assertEquals(listOf("usb_no_device", "usb_open", "usb_io_failed", "usb_no_device"), codes())
        assertEquals(2, console.entries()[2].count)
    }

    @Test fun unknownCodesStillLog() {
        doc.log("something_new", "x", 'W')
        val e = console.entries().single()
        assertEquals('W', e.lvl)
        assertEquals("something_new", e.msg)
    }
}
