package com.copilot.amaze

import com.copilot.amaze.proto.Parser
import com.copilot.amaze.state.AlertSnapshot
import com.copilot.amaze.state.CarState
import com.copilot.amaze.state.FocusMode
import com.copilot.amaze.state.FocusModeSelector
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Feeds the bundled debug sample (plan §11.2) through the same parser, state and
 * Focus selector the service uses, with the ESP32 clock as "now".
 */
class SampleDriveTest {
    private fun sampleFile(): File {
        val candidates = listOf(
            "src/debug/assets/sample_drive.jsonl",
            "app/src/debug/assets/sample_drive.jsonl",
            "android/app/src/debug/assets/sample_drive.jsonl"
        )
        return candidates.map(::File).firstOrNull { it.isFile }
            ?: error("sample_drive.jsonl not found from ${File(".").absolutePath}")
    }

    private class Run {
        val modes = mutableListOf<Pair<Long, FocusMode>>()
        val alerts = mutableListOf<AlertSnapshot>()
        val checks = mutableMapOf<String, Any?>()
        var durationMs = 0L
        var telemetryRows = 0
        var imuRows = 0
        var gpsRows = 0
    }

    private fun replay(): Run {
        val run = Run()
        val state = CarState()
        val selector = FocusModeSelector()
        val parser = Parser(state, onEvent = { alert ->
            run.alerts += alert
            if (alert.id in setOf("COOLANT_OVERHEAT", "FAN_NOT_RUNNING", "OVERHEAT_HIGHWAY")) {
                selector.noteOverheatEvent(alert.receivedElapsedMs)
            }
        })
        var firstT = -1L
        var lastT = 0L
        sampleFile().forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val t: Long
            if (line.startsWith("I,")) {
                t = line.split(',')[1].toLong()
                state.noteImuLine(t)
                run.imuRows++
            } else {
                val obj = JSONObject(line)
                t = obj.getLong("t")
                when (obj.optString("k")) {
                    "G" -> { state.noteAnyLine(t); run.gpsRows++ }
                    else -> parser.handle(line, t)
                }
                if (obj.optString("k") == "T") {
                    run.telemetryRows++
                    if (firstT < 0) firstT = t
                }
            }
            lastT = maxOf(lastT, t)
            if (t >= 1000 && t % 200 == 0L) {
                val snap = state.snapshot(t)
                val mode = selector.update(snap, t)
                if (run.modes.lastOrNull()?.second != mode) run.modes += t to mode
                // Sample a few moments for the stale-path checks.
                when (t) {
                    100_000L -> run.checks["cruiseImuFresh"] = snap.imuFresh
                    236_000L -> { run.checks["staleGrade"] = snap.grade; run.checks["staleImuFresh"] = snap.imuFresh; run.checks["staleSpeed"] = snap.speedCorrected }
                    258_000L -> { run.checks["elmObd"] = snap.obdConnected; run.checks["elmCoolant"] = snap.coolant; run.checks["elmSpeed"] = snap.speedCorrected; run.checks["elmEsp"] = snap.esp32Connected }
                    264_000L -> { run.checks["backObd"] = snap.obdConnected; run.checks["backSpeed"] = snap.speedCorrected }
                }
            }
        }
        run.durationMs = lastT - firstT
        return run
    }

    @Test
    fun sampleIsAboutFiveMinutesAtFiveHertz() {
        val run = replay()
        assertTrue("duration ${run.durationMs}", run.durationMs in 270_000L..400_000L)
        val hz = run.telemetryRows / (run.durationMs / 1000.0)
        assertTrue("T rate $hz", hz in 4.5..5.2)
        assertTrue(run.imuRows > 1000)
        assertTrue(run.gpsRows > 250)
    }

    @Test
    fun sampleWalksThroughTheFocusModesInOrder() {
        val order = replay().modes.map { it.second }
        // Efficiency is the resting mode between the others (for example the few
        // seconds between the climb clearing and the descent starting).
        assertEquals(FocusMode.EFFICIENCY, order.first())
        assertEquals(FocusMode.EFFICIENCY, order.last())
        assertEquals(
            listOf(FocusMode.CLIMB, FocusMode.DESCENT, FocusMode.IDLE, FocusMode.COOLANT),
            order.filter { it != FocusMode.EFFICIENCY }
        )
    }

    @Test
    fun sampleRaisesEveryEventThePlanAsksFor() {
        val ids = replay().alerts.map { it.id }
        for (id in listOf("DTC_PENDING", "LUG_DOWNSHIFT", "BRAKE_HOT_60", "FAN_NOT_RUNNING", "ROAD")) {
            assertTrue("missing $id in $ids", id in ids)
        }
        val road = replay().alerts.first { it.id == "ROAD" }
        assertEquals("BREAKER", road.extras?.optString("type"))
        assertFalse(road.audio)
        assertTrue(road.extras?.has("t_hit") == true)
    }

    @Test
    fun sampleCoversTheStalePaths() {
        val c = replay().checks
        assertEquals(true, c["cruiseImuFresh"])
        // 10 s without IMU: grade is gone, but the car is still moving.
        assertNull(c["staleGrade"])
        assertEquals(false, c["staleImuFresh"])
        assertNotNull(c["staleSpeed"])
        // ELM lost: OBD and telemetry go stale while the ESP32 link stays up.
        assertEquals(false, c["elmObd"])
        assertNull(c["elmCoolant"])
        assertNull(c["elmSpeed"])
        assertEquals(true, c["elmEsp"])
        // ELM back: telemetry returns.
        assertEquals(true, c["backObd"])
        assertNotNull(c["backSpeed"])
    }
}
