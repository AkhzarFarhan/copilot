package com.copilot.amaze.core

import com.copilot.amaze.core.LinkChain.State
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkChainTest {
    private val now = 1_000_000L
    private val chip = "1A86:55D4 USB Single Serial"

    /** Everything working: each test breaks one link. */
    private fun ok() = LinkChain.Input(
        now = now, usbDevices = listOf(chip), serialDevice = chip, permission = true,
        linkState = LinkState.OPEN, linkText = "open", openSinceMs = now - 120_000, driver = "CdcAcmSerialDriver",
        portSetup = "921600 8N1", lastOpenError = null, bytesIn = 200_000, lastByteMs = now - 100,
        jsonLines = 2_000, junkLines = 1, parseErrors = 0, junkSample = null,
        boot = BootInfo("copilot-1.2", 34, "POWERON", false, now - 110_000),
        diag = diag(), diagRxMs = now - 2_000, heartbeatsSent = 100, heartbeatBlocked = null,
        elm = "connected", discovery = JSONObject().put("elm_ver", "ELM327 v1.5").put("proto", "ISO 15765-4").put("pids", JSONArray(listOf(12, 13))),
        obdConnected = true, teleAgeMs = 300, elmName = "OBDII"
    )

    private fun diag(vararg kv: Pair<String, Any?>): JSONObject {
        val o = JSONObject().put("obd_phase", "run").put("up_s", 120).put("heap", 90_000).put("app_alive", true)
            .put("cmds_rx", 100).put("bt_scan", 4).put("elm_seen", "OBDII 00:1D:A5:68:98:8B").put("elm_try", 0)
            .put("elm_pin", "1234").put("obd_hz", 7.5)
        for ((k, v) in kv) o.put(k, v ?: JSONObject.NULL)
        return o
    }

    private fun stops(i: LinkChain.Input): String? = LinkChain.firstFailure(LinkChain.evaluate(i))?.name

    private fun stage(i: LinkChain.Input, name: String) = LinkChain.evaluate(i).single { it.name == name }

    @Test fun allWorking() {
        val st = LinkChain.evaluate(ok())
        assertTrue(st.joinToString("\n"), st.all { it.state == State.OK })
        assertTrue(LinkChain.render(st).contains("Everything works end to end."))
    }

    @Test fun nothingAttached() {
        assertEquals("USB device", stops(ok().copy(usbDevices = emptyList(), serialDevice = null, openSinceMs = null)))
    }

    @Test fun deviceWithoutDriver() {
        val st = stage(ok().copy(usbDevices = listOf("1234:5678 Webcam"), serialDevice = null, openSinceMs = null), "USB device")
        assertEquals(State.FAIL, st.state)
        assertTrue(st.evidence.contains("1234:5678"))
    }

    @Test fun permissionPending() {
        val i = ok().copy(permission = false, linkState = LinkState.PERMISSION_PENDING, openSinceMs = null)
        assertEquals("USB permission", stops(i))
    }

    @Test fun openFailedShowsTheError() {
        val i = ok().copy(openSinceMs = null, linkState = LinkState.ERROR, lastOpenError = "Expected 0x0 byte, but get 0x9 [init #1]")
        assertEquals("USB port", stops(i))
        assertTrue(stage(i, "USB port").evidence.contains("0x9"))
    }

    @Test fun noBytesAfterOpen() {
        assertEquals("Bytes from ESP32", stops(ok().copy(bytesIn = 0, lastByteMs = null, jsonLines = 0, boot = null, diag = null)))
    }

    @Test fun bytesStopped() {
        assertEquals("Bytes from ESP32", stops(ok().copy(lastByteMs = now - 30_000)))
    }

    @Test fun junkOnlyIsABaudMismatch() {
        val i = ok().copy(jsonLines = 0, junkLines = 40, junkSample = "\\xF8\\x00", boot = null, diag = null)
        assertEquals("Readable lines", stops(i))
        assertTrue(LinkChain.render(LinkChain.evaluate(i)).contains("921600"))
    }

    @Test fun oldFirmwareIsAWarningAndBluetoothUnknown() {
        val i = ok().copy(boot = BootInfo("copilot-1.0", 33, "POWERON", false, now), diag = JSONObject().put("heap", 1),
            elm = "connecting", discovery = null, obdConnected = false, teleAgeMs = null)
        val st = LinkChain.evaluate(i)
        assertEquals(State.WARN, st.single { it.name == "ESP32 firmware" }.state)
        assertEquals(State.UNKNOWN, st.single { it.name == "ESP32 Bluetooth" }.state)
        assertNull(LinkChain.firstFailure(st))
        assertTrue(LinkChain.render(st).contains("copilot-1.2"))
    }

    @Test fun brownoutIsAWarning() {
        val st = stage(ok().copy(boot = BootInfo("copilot-1.2", 40, "BROWNOUT", false, now)), "ESP32 firmware")
        assertEquals(State.WARN, st.state)
    }

    @Test fun heartbeatsHeldBack() {
        val st = stage(ok().copy(heartbeatBlocked = "sound not ready"), "App → ESP32")
        assertEquals(State.WARN, st.state)
        assertTrue(st.evidence.contains("sound not ready"))
    }

    @Test fun esp32DoesNotHearTheApp() {
        assertEquals("App → ESP32", stops(ok().copy(diag = diag("app_alive" to false, "cmds_rx" to 0))))
    }

    @Test fun bluetoothDidNotStart() {
        val i = notConnected(diag("obd_phase" to "bt_start", "up_s" to 60, "bt_scan" to -1, "elm_seen" to null))
        assertEquals("ESP32 Bluetooth", stops(i))
    }

    private fun notConnected(d: JSONObject, elm: String = "connecting") =
        ok().copy(diag = d, elm = elm, discovery = null, obdConnected = false, teleAgeMs = null)

    @Test fun scanSawNothing() {
        val i = notConnected(diag("obd_phase" to "backoff", "bt_scan" to 0, "elm_seen" to null, "elm_err" to "elm_scan_empty"), "connect_failed")
        assertEquals("OBD scanner found", stops(i))
        assertTrue(stage(i, "OBD scanner found").hint!!.contains("Classic"))
    }

    @Test fun scanSawOthersButNoScanner() {
        val i = notConnected(diag("obd_phase" to "backoff", "bt_scan" to 5, "elm_seen" to null, "elm_err" to "elm_not_found"), "connect_failed")
        assertEquals("OBD scanner found", stops(i))
        assertTrue(stage(i, "OBD scanner found").evidence.contains("5 device"))
    }

    @Test fun noSearchYetIsUnknown() {
        val i = notConnected(diag("obd_phase" to "bt_start", "up_s" to 3, "bt_scan" to -1, "elm_seen" to null))
        assertEquals(State.UNKNOWN, stage(i, "OBD scanner found").state)
        assertNull(stops(i))
    }

    @Test fun scannerRefusedThePin() {
        val i = notConnected(diag("obd_phase" to "backoff", "elm_err" to "elm_auth_failed", "elm_try" to 3), "connect_failed")
        assertEquals("Bluetooth link", stops(i))
        assertTrue(stage(i, "Bluetooth link").evidence.contains("PIN"))
    }

    @Test fun connectFailed() {
        val i = notConnected(diag("obd_phase" to "backoff", "elm_err" to "elm_connect_failed", "elm_try" to 4), "connect_failed")
        assertEquals("Bluetooth link", stops(i))
        assertTrue(stage(i, "Bluetooth link").evidence.contains("4 tries"))
    }

    @Test fun connectingIsAWarningNotAFailure() {
        val i = notConnected(diag("obd_phase" to "connect"))
        assertEquals(State.WARN, stage(i, "Bluetooth link").state)
        assertNull(stops(i))
    }

    @Test fun elmSilentOnAt() {
        val i = notConnected(diag("obd_phase" to "backoff", "elm_err" to "elm_no_at", "elm_reply" to "?"), "lost")
        assertEquals("ELM327 answers", stops(i))
    }

    @Test fun ecuDoesNotAnswer() {
        val i = ok().copy(diag = diag("obd_phase" to "init", "elm_err" to "ecu_no_reply", "elm_reply" to "UNABLE TO CONNECT"),
            elm = "ecu_no_reply", obdConnected = false, teleAgeMs = null, discovery = JSONObject().put("elm_ver", "ELM327 v1.5"))
        assertEquals("Car ECU answers", stops(i))
        assertTrue(stage(i, "Car ECU answers").evidence.contains("UNABLE TO CONNECT"))
    }

    @Test fun dataStopped() {
        assertEquals("Engine data", stops(ok().copy(teleAgeMs = 30_000)))
    }

    @Test fun discoveryCountsBitsInHexPidBitmaps() {
        val i = ok().copy(
            boot = BootInfo("copilot-1.2", 34, "POWERON", false, now - 110_000, build = "2026-12-15 07:00 UTC"),
            discovery = JSONObject().put("elm_ver", "ELM327 v1.5").put("proto", "ISO 15765-4")
                .put("pids", JSONArray(listOf("BE3FA813", "80000000", "00000000")))
        )
        assertTrue(stage(i, "ESP32 firmware").evidence.contains("2026-12-15 07:00 UTC"))
        assertTrue(stage(i, "Car ECU answers").evidence.contains("19 PIDs"))
    }

    @Test fun renderMarksWhereItStopsWithAHint() {
        val text = LinkChain.render(LinkChain.evaluate(ok().copy(usbDevices = emptyList(), serialDevice = null, openSinceMs = null)))
        assertTrue(text, text.lines().first().contains("✗") && text.lines().first().contains("← stops here"))
        assertTrue(text.contains("→ USB device: "))
    }
}
