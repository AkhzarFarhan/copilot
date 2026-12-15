package com.copilot.amaze.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineSplitterTest {
    private fun split(vararg chunks: String, max: Int = 1024): Pair<List<String>, Long> {
        val out = ArrayList<String>()
        val s = LineSplitter(max) { b, n -> out += String(b, 0, n, Charsets.UTF_8) }
        for (c in chunks) {
            val bytes = c.toByteArray()
            s.feed(bytes, 0, bytes.size)
        }
        return out to s.oversize
    }

    @Test fun splitsAcrossChunksAndStripsCr() {
        val (lines, _) = split("{\"k\":\"T\"", ",\"t\":1}\r", "\nI,5,1,2,3,4,5,6\r\n\r\n", "{\"k\":\"O\"}\n")
        assertEquals(listOf("{\"k\":\"T\",\"t\":1}", "I,5,1,2,3,4,5,6", "{\"k\":\"O\"}"), lines)
    }

    @Test fun dropsOversizeLinesAndRecovers() {
        val (lines, over) = split("x".repeat(40) + "\nok\n", max = 16)
        assertEquals(listOf("ok"), lines)
        assertEquals(1L, over)
    }

    @Test fun keepsPartialLineUntilNewline() {
        val (lines, _) = split("abc")
        assertTrue(lines.isEmpty())
    }
}

class ParserTest {
    private class Sink : ParserSink {
        val events = ArrayList<AlertEvent>()
        val boots = ArrayList<BootInfo>()
        val infos = ArrayList<Pair<BootInfo, Boolean>>()
        var configs = 0
        var espTimes = ArrayList<Long>()
        val traces = ArrayList<Pair<JSONObject, Boolean>>()
        override fun onEspTrace(o: JSONObject, again: Boolean) { traces += o to again }
        override fun onEvent(e: AlertEvent) { events += e }
        override fun onBoot(b: BootInfo) { boots += b }
        override fun onBootInfo(b: BootInfo, again: Boolean) { infos += b to again }
        override fun onConfig() { configs++ }
        override fun onEspTime(espT: Long) { espTimes += espT }
    }

    private val state = CarState()
    private val sink = Sink()
    private val p = Parser(state, sink)

    private fun h(line: String, now: Long = 1_000) = p.handle(line, now, 0)

    @Test fun traceLinesGoToTheSink() {
        assertEquals("D", h("""{"k":"D","type":"TRC","t":5,"n":7,"c":"BT","m":"'OBDII' 00:1D:A5:68:98:8B -60"}"""))
        assertEquals("D", h("""{"k":"D","type":"TRC","again":true,"t":5,"n":7,"c":"BT","m":"x"}"""))
        assertEquals(2, sink.traces.size)
        assertEquals("BT", sink.traces[0].first.getString("c"))
        assertEquals(false, sink.traces[0].second)
        assertEquals(true, sink.traces[1].second)
    }

    @Test fun telemetryIsACompleteSnapshot() {
        h("""{"k":"T","t":10600,"gear":3,"spd":39.9,"grade":1.2,"fx":0.041,"vdot":0.35,"lph":1.84,"kml":21.7,"cut":false,"brake_idx":0,"trip_km":4.12,"trip_l":0.231,"trip_rs":24,"cut_km":0.3,"idle_s":120,"clutch_kj":18,"obd_hz":7.4,"bt":true}""")
        var t = state.telemetry(1_000)!!
        assertEquals(1.2, t.grade!!, 1e-9)
        assertEquals(0.3, t.cutKm!!, 1e-9)
        assertEquals(120.0, t.idleS!!, 1e-9)
        h("""{"k":"T","t":10800,"gear":3,"spd":40,"bt":true}""", 1_200)
        t = state.telemetry(1_200)!!
        assertNull(t.grade)
        assertNull(t.fx)
        assertEquals(40.0, t.spd!!, 1e-9)
        assertNull("T older than 3 s is unknown", state.telemetry(4_300))
    }

    @Test fun obdFieldsKeepTheirOwnAges() {
        h("""{"k":"O","t":1,"rpm":1840,"spd":38,"ect":88}""", 0)
        h("""{"k":"O","t":2,"stft":5.0}""", 100)
        h("""{"k":"O","t":3,"ltft":3.0}""", 200)
        assertEquals(1840.0, state.obd(Obd.RPM, 1_500)!!, 0.0)
        assertNull(state.obd(Obd.RPM, 2_500))
        assertEquals(88.0, state.obd(Obd.ECT, 4_000)!!, 0.0)
        val snap = state.snapshot(500, AppSide())
        assertEquals("STFT and LTFT arrive on separate lines and are summed", 8.0, snap.trimTotal!!, 1e-9)
    }

    @Test fun elmLostAndBtFalseClearObd() {
        h("""{"k":"O","t":1,"rpm":900}""", 0)
        h("""{"k":"D","t":2,"elm":"lost"}""", 10)
        assertNull(state.obd(Obd.RPM, 20))
        h("""{"k":"O","t":3,"rpm":900}""", 30)
        h("""{"k":"T","t":4,"bt":false}""", 40)
        assertNull(state.obd(Obd.RPM, 50))
    }

    @Test fun eventsCarryExtras() {
        h("""{"k":"E","t":5,"event":"LUG_DOWNSHIFT","prio":2,"msg":"Downshift to second","chime":"double_marimba","gear":3,"rec_gear":2}""")
        h("""{"k":"E","t":6,"event":"ROAD","prio":3,"type":"BREAKER","t_hit":5900,"peak_g":0.42,"spd":28,"roll_dps":4,"scrape":true,"audio":false}""")
        h("""{"k":"E","t":7,"event":"CRANK","prio":3,"vmin":9.8,"ms":650,"audio":false}""")
        assertEquals(3, sink.events.size)
        assertEquals(2, sink.events[0].extras!!.int("rec_gear"))
        assertFalse(sink.events[1].audio)
        assertEquals(5900L, sink.events[1].extras!!.long("t_hit"))
        val snap = state.snapshot(1_000, AppSide())
        assertEquals(9.8, snap.cranks.single().vmin!!, 1e-9)
        assertEquals(3, snap.alerts.size)
    }

    @Test fun againLinesRefreshWithoutNewBoot() {
        h("""{"k":"D","type":"BOOT","t":100,"fw":"copilot-1.0","build":"Dec 15 2026 09:00:00","boots":12,"rst":1,"rst_name":"POWERON","trip_restored":false}""")
        h("""{"again":true,"k":"D","type":"BOOT","t":100,"fw":"copilot-1.0","build":"Dec 15 2026 09:00:00","boots":12,"rst":1,"rst_name":"POWERON","trip_restored":false}""")
        assertEquals(1, sink.boots.size)
        assertEquals(2, sink.infos.size)
        assertEquals("Dec 15 2026 09:00:00", sink.boots.single().build)
        assertTrue(sink.infos[1].second)
        h("""{"again":true,"k":"S","type":"DTC","t":1,"stored":["P0302"],"pending":[],"ok":true}""")
        assertEquals(listOf("P0302"), state.snapshot(1_000, AppSide()).dtc!!.stored)
    }

    @Test fun configLifetimeDiscoveryProbesAndOversize() {
        h("""{"k":"D","type":"CONFIG","t":1,"price":102.5,"imu_out":0,"thr":{"road_thr":0.18}}""")
        h("""{"k":"D","type":"LIFETIME","t":1,"eng_h":120.5,"idle_h":31,"cold_starts":210,"short_trips":44,"total_km":18420,"clutch_kj_life":6200}""")
        h("""{"k":"D","type":"DISCOVERY","t":1,"proto":"ISO 15765-4","suffix":true}""")
        h("""{"k":"D","type":"DS18B20","t":1,"probes":[{"idx":0,"rom":"28FF","c":31.5,"role":"vent"},{"idx":1,"rom":"28AA"}]}""")
        h("""{"k":"D","type":"OVERSIZE","what":"CONFIG","len":812}""")
        val s = state.snapshot(1_000, AppSide())
        assertEquals(1, sink.configs)
        assertEquals(102.5, s.price, 0.0)
        assertEquals(0, state.imuOut())
        assertEquals(0.18, s.cfgThr("road_thr")!!, 0.0)
        assertEquals(18420.0, s.lifetime!!.num("total_km")!!, 0.0)
        assertEquals(2, s.probes.size)
        assertNull(s.probes[1].celsius)
        assertEquals("vent", s.probes[0].role)
        assertEquals(1L, s.oversizeCount)
        assertEquals("CONFIG", s.oversize!!.what)
    }

    @Test fun summaries() {
        h("""{"k":"S","type":"MISFIRE","t":1,"cyl":[{"n":1,"ewma":2,"cur":1},{"n":2,"ewma":9,"cur":30}]}""")
        h("""{"k":"S","type":"TRIM","t":1,"idle":3.1,"idle_n":40,"cruise":-1.5,"cruise_n":90}""")
        h("""{"k":"S","type":"FREEZE_FRAME","t":1,"dtc":"P0302","rpm":2100}""")
        val s = state.snapshot(1_000, AppSide())
        assertEquals(30.0, s.misfire[1].cur!!, 0.0)
        assertEquals(-1.5, s.trims.single().cruise!!, 0.0)
        assertEquals("P0302", s.freeze!!.str("dtc"))
    }

    @Test fun malformedAndUnknownNeverThrow() {
        assertNull(h("{not json"))
        assertEquals(1L, p.errors)
        assertEquals("Z", h("""{"k":"Z","t":1,"x":1}"""))
        assertEquals("E", h("""{"k":"E","t":1}"""))
        assertEquals("D", h("""{"k":"D","type":"NEW_THING"}"""))
        assertTrue(sink.events.isEmpty())
        assertNotNull(sink.espTimes.firstOrNull())
    }

    @Test fun snapshotStaleness() {
        h("""{"k":"T","t":1,"spd":50,"fx":0.1,"bt":true,"obd_hz":7.0}""", 0)
        val live = state.snapshot(1_000, AppSide())
        assertTrue(live.espConnected)
        assertTrue(live.obdConnected)
        assertEquals(CarState.IMU_OK, live.imuState)
        val mid = state.snapshot(5_000, AppSide())
        assertTrue("5 s DIAG interval keeps espConnected true", mid.espConnected)
        assertFalse(mid.obdConnected)
        assertNull(mid.t)
        assertEquals(CarState.IMU_UNKNOWN, mid.imuState)
        val stale = state.snapshot(9_000, AppSide())
        assertFalse(stale.espConnected)
    }
}
