package com.copilot.amaze

import com.copilot.amaze.proto.Parser
import com.copilot.amaze.state.CarState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParserTest {
    @Test
    fun parsesTelemetryLifetimeOversizeAndAgainBoot() {
        val state = CarState()
        val parser = Parser(state)
        parser.handle("""{"k":"D","type":"BOOT","t":10,"boots":7,"rst_name":"POWERON"}""", 1000)
        parser.handle("""{"k":"D","type":"BOOT","again":true,"t":10,"boots":99,"rst_name":"PANIC"}""", 1100)
        parser.handle("""{"k":"T","t":100,"gear":3,"spd":42.0,"cut_km":1.25,"idle_s":33}""", 1200)
        parser.handle("""{"k":"T","t":200,"gear":4}""", 1300)
        parser.handle("""{"k":"D","type":"LIFETIME","eng_h":12.5,"total_km":1000.0}""", 1400)
        parser.handle("""{"k":"D","type":"OVERSIZE","what":"CONFIG","len":900}""", 1500)
        val snap = state.snapshot(1500)
        assertEquals(7L, snap.boots)
        assertEquals("POWERON", snap.resetReason)
        assertEquals(4, snap.gear)
        assertNull(snap.speedCorrected)
        assertEquals(1L, snap.oversizeLines)
        assertEquals(1000.0, snap.lifetime?.optDouble("total_km") ?: -1.0, 0.001)
    }

    @Test
    fun malformedAndUnknownLinesDoNotCrash() {
        val state = CarState()
        val parser = Parser(state)
        parser.handle("not json", 1000)
        parser.handle("""{"k":"Z","future":true}""", 1100)
        assertEquals(1L, parser.parseErrors)
        assertTrue(state.snapshot(1100).esp32Connected)
    }

    @Test
    fun fuelTrimTotalIsShortPlusLongTermFromSeparateLines() {
        val state = CarState()
        val parser = Parser(state)
        parser.handle("""{"k":"O","t":100,"stft":3.1}""", 1000)
        parser.handle("""{"k":"O","t":200,"ltft":-1.6}""", 1100)
        assertEquals(1.5, state.snapshot(1100).trims ?: -99.0, 0.001)
        parser.handle("""{"k":"O","t":300,"stft":2.0}""", 1200)
        assertEquals(0.4, state.snapshot(1200).trims ?: -99.0, 0.001)
    }
}
