package com.copilot.amaze.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SelfCheckTest {
    private val drive = File("src/main/assets/demo_drive.jsonl").readLines().filter { it.startsWith("{") }
    private val wall0 = 1_798_365_600_000L

    /** Plays the demo drive as the engine does, several times over, one drive after the other. */
    private inner class Car(val check: SelfCheck = SelfCheck()) : ParserSink {
        val state = CarState()
        val parser = Parser(state, this)
        var now = 1_000L
        var gps = true
        var speech: Boolean? = true
        val time get() = TrustedClock.Reading(wall0 + now, TimeSource.GPS)

        override fun onTelemetry(t: Telemetry) = check.onTelemetry(t, now, time, gps, speech) { state.obd(it, now) }
        override fun onEvent(e: AlertEvent) = check.onEvent(e.id, time)
        override fun onSummary(type: String, o: JSONObject) = check.onSummary(type, o, time)
        override fun onBootInfo(b: BootInfo, again: Boolean) = check.onFirmware(b.fw)

        fun drive(times: Int, change: (JSONObject) -> JSONObject? = { it }): Car {
            repeat(times) {
                val start = now
                for (line in drive) {
                    val o = JSONObject(line)
                    now = maxOf(now, start + (o.long("t") ?: 0))
                    change(o)?.let { parser.handle(it.toString(), now, wall0 + now) }
                }
                now += 60_000
            }
            return this
        }

        fun report() = check.report { "day ${(it - wall0) / 60_000}" }
    }

    /** What the ESP32 of firmware 1.2 sends when the throttle never reads under 13 %. */
    private fun restsAt13(o: JSONObject): JSONObject? {
        o.num("thr")?.let { if (o.optString("k") == "O") o.put("thr", 13 + it * 0.87) }
        when (o.optString("k")) {
            "T" -> o.put("cut", false).put("brake_idx", 0)
            "E" -> if (o.optString("event") in setOf("BRAKE_HOT_60", "BRAKE_HOT_80", "USE_LOWER_GEAR", "HILL_ROLLBACK")) return null
            "S" -> if (o.optString("type") == "TRIM") o.remove("idle")
        }
        return o
    }

    @Test fun aThrottleThatRestsAt13PercentIsFoundOutByItself() {
        val r = Car().drive(8, ::restsAt13).report()
        assertEquals(listOf("brake_heat", "rollback", "lower_gear", "cut", "idle_trim"), r.silent.map { it.id })
        assertEquals("It waits for a throttle under 2 %, but the lowest on the road was 13 %.", r.silent[0].note)
        assertEquals("It waits for a throttle under 5 %, but with your foot off it reads 13 %.", r.silent[1].note)
        assertEquals(13.0, r.rest!!.typical, 0.5)
    }

    @Test fun aThrottleThatClosesLeavesNothingToReport() {
        val r = Car().drive(8).report()
        assertEquals(emptyList<String>(), r.silent.map { it.id })
        assertEquals(0.0, r.rest!!.typical, 0.0)
        val state = r.items.associate { it.id to it.state }
        assertEquals(SelfCheck.State.WORKED, state["cut"])
        assertEquals(SelfCheck.State.WORKED, state["brake_heat"])
        assertEquals(SelfCheck.State.READY, state["rollback"])
    }

    @Test fun nothingIsCalledBrokenOnTheFirstDrive() {
        val c = Car()
        assertNull(c.report().rest)
        assertTrue(c.report().render().contains("not known yet"))
        c.drive(1, ::restsAt13)
        val r = c.report()
        assertEquals(emptyList<String>(), r.silent.map { it.id })
        assertTrue(r.items.first { it.id == "cut" }.note, r.items.first { it.id == "cut" }.note.startsWith("Too early to say, it needs "))
    }

    /** One telemetry line of a car that stands, warm and idling, or drives along. */
    private fun Car.line(thr: Double, spd: Double = 0.0, rpm: Double = 750.0, step: Long = 200) {
        now += step
        parser.handle(JSONObject().put("k", "O").put("rpm", rpm).put("thr", thr).put("ect", 88).put("lod", 30).put("stft", 1).put("ltft", 1).toString(), now, 0)
        parser.handle(JSONObject().put("k", "T").put("bt", true).put("spd", spd).put("gear", 4).put("fx", 0.01).put("grade", 0.2).put("cut", false).put("brake_idx", 0).toString(), now, 0)
    }

    @Test fun theRestingThrottleIsMeasuredWithTheFootOff() {
        val c = Car()
        repeat(200) { c.line(12.9) }                                 // 40 s with the AC off
        assertNull(c.check.rest())
        repeat(150) { c.line(14.1) }                                 // 30 s with the AC on
        repeat(100) { c.line(30.0, rpm = 2500.0) }                   // revving on the spot
        repeat(10) { c.line(20.0) }                                  // letting go
        val rest = c.check.rest()!!
        assertEquals(12.5, rest.typical, 0.0)
        assertEquals(12.5, rest.low, 0.0)
        assertEquals(14.0, rest.high, 0.0)
        assertEquals("12.5 % (12.5 % to 14 %, over 2 minutes)", rest.toString())
    }

    @Test fun aStrayZeroDoesNotHideABlindRule() {
        val c = Car()
        repeat(4_000) { i -> c.line(if (i % 500 == 499) 0.0 else 13.3, spd = 40.0, rpm = 1900.0) }     // 13 min
        assertEquals("It waits for a throttle under 1 %, but the lowest on the road was 13.3 %.", c.report().silent.first { it.id == "cut" }.note)
    }

    @Test fun aThrottleThatClosesWithoutAFuelCutIsSaidDifferently() {
        val c = Car()
        repeat(400) { c.line(0.4, spd = 40.0, rpm = 1900.0) }        // 80 s
        assertEquals(listOf("The throttle does close, but the engine computer never reports a fuel cut."), c.report().silent.map { it.note })
    }

    @Test fun aSensorThatStopsIsNoticed() {
        val c = Car()
        repeat(3_000) { c.line(20.0, spd = 50.0, rpm = 2000.0) }     // 10 min with GPS
        fun gps() = c.report().items.first { it.id == "road_ahead" }
        assertEquals(SelfCheck.State.READY, gps().state)
        c.gps = false
        repeat(8_000) { c.line(20.0, spd = 50.0, rpm = 2000.0) }     // 27 min without
        assertEquals(SelfCheck.State.READY, gps().state)
        repeat(2_000) { c.line(20.0, spd = 50.0, rpm = 2000.0) }
        assertEquals(SelfCheck.State.SILENT, gps().state)
        assertEquals("Stopped working, last seen day 10. There is no GPS position.", gps().note)
        c.gps = true
        repeat(10) { c.line(20.0, spd = 50.0, rpm = 2000.0) }
        assertEquals(SelfCheck.State.READY, gps().state)
    }

    @Test fun aHeadUnitWithoutAVoiceIsListed() {
        val c = Car().apply { speech = false }
        repeat(1_600) { c.line(13.3) }
        assertEquals("Neither the built-in voice nor text-to-speech works on this head unit, so alerts only beep.", c.report().silent.first { it.id == "speech" }.note)
    }

    @Test fun itSurvivesARestartAndStartsAgainWithNewFirmware() {
        val c = Car().drive(8, ::restsAt13)
        assertTrue(c.check.dirty)
        val saved = c.check.toJson()
        assertTrue(!c.check.dirty)
        assertTrue("a small file: ${saved.length}", saved.length < 4_000)
        val again = Car(SelfCheck().apply { load(saved) })
        again.now = c.now
        assertEquals(c.report(), again.report())

        again.check.onFirmware("copilot-1.0")                        // the same: nothing changes
        assertEquals(5, again.report().silent.size)
        again.check.onFirmware("copilot-1.3")
        val fresh = again.report()
        assertEquals(0, fresh.silent.size)
        assertEquals(0.0, fresh.km, 0.0)
        assertNull(fresh.rest)
        assertEquals("copilot-1.3", fresh.firmware)

        for (bad in listOf(null, "", "{", "{\"v\":99}")) assertEquals(0, SelfCheck().apply { load(bad) }.report { "" }.silent.size)
    }
}
