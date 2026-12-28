package com.copilot.amaze.ui

import com.copilot.amaze.core.AppSide
import com.copilot.amaze.core.CarState
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Parser
import com.copilot.amaze.core.ParserSink
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.drive.Sig
import com.copilot.amaze.ui.drive.Signals
import com.copilot.amaze.ui.drive.Slot
import com.copilot.amaze.ui.drive.Trend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalsTest {
    private val state = CarState()
    private val parser = Parser(state, object : ParserSink {})

    private fun at(now: Long, vararg lines: String): Snapshot {
        for (l in lines) parser.handle(l, now, 1_700_000_000_000L + now)
        return state.snapshot(now, AppSide())
    }

    @Test
    fun trendKeepsTheNewestAndItsLimits() {
        val t = Trend(4)
        assertTrue(t.min.isNaN())
        for (v in listOf(9.0, 1.0, 2.0, 3.0, 4.0)) t.add(v)
        assertEquals(4, t.count)
        assertEquals(listOf(1f, 2f, 3f, 4f), (0 until 4).map { t[it] })
        // The 9 has left the window, so it no longer counts as the highest
        assertEquals(1f, t.min, 0f)
        assertEquals(4f, t.max, 0f)
        t.add(null)
        assertTrue(t[3].isNaN())
        assertEquals(2f, t.min, 0f)
    }

    @Test
    fun trendOfUnknownValuesHasNoLimits() {
        val t = Trend(3)
        repeat(5) { t.add(null) }
        assertTrue(t.min.isNaN() && t.max.isNaN())
    }

    @Test
    fun slotShowsDashesUntilThereIsAValue() {
        val s = Slot(Sig.COOLANT)
        s.update(at(1_000))
        assertFalse(s.known)
        assertEquals(Fmt.DASH, s.text)
        s.update(at(2_000, """{"k":"O","ect":101,"t":2000}"""))
        assertTrue(s.known)
        assertEquals("101", s.text)
        assertEquals(Tone.WARN, s.tone)
        // Too old to trust: dashes again, and no warning left behind
        s.update(at(60_000))
        assertEquals(Fmt.DASH, s.text)
        assertEquals(Tone.NONE, s.tone)
    }

    @Test
    fun oneMinuteIsAHundredAndTwentySamples() {
        val sig = Signals()
        for (i in 0..600) sig.update(at(1_000L + i * 200))
        assertEquals(120, sig[Sig.SPEED].trend.count)
        val fresh = Signals()
        for (i in 0..50) fresh.update(at(500_000L + i * 200))
        assertEquals("10 s of updates", 20.0, fresh[Sig.SPEED].trend.count.toDouble(), 2.0)
    }

    @Test
    fun aPauseLeavesAGapInTheLine() {
        val sig = Signals()
        fun rpm(now: Long) = sig.update(at(now, """{"k":"O","rpm":2000,"t":$now}"""))
        for (i in 0..10) rpm(1_000L + i * 500)
        rpm(16_000)
        val t = sig[Sig.RPM].trend
        assertEquals("15 s on the grid", 31, t.count)
        assertEquals(2000f, t[t.count - 1], 0f)
        assertTrue(t[t.count - 2].isNaN())
        assertEquals(2000f, t[10], 0f)
        // Over a minute away: nothing old is left
        rpm(100_000)
        assertEquals(1, t.count)
    }

    @Test
    fun everySignalHasASaneScale() {
        for (s in Sig.ALL) {
            assertTrue(s.name, s.hi > s.lo)
            assertTrue(s.label, s.label == s.label.uppercase())
            for (z in s.zones) assertTrue(s.name, z.from < z.to)
        }
        assertEquals(Sig.ALL.size, Sig.ALL.map { it.label }.toSet().size)
    }

    @Test
    fun limitsTurnIntoTones() {
        assertEquals(Tone.INFO, Levels.coolant(40.0))
        assertEquals(Tone.NONE, Levels.coolant(92.0))
        assertEquals(Tone.WARN, Levels.coolant(101.0))
        assertEquals(Tone.CRIT, Levels.coolant(104.0))
        assertEquals(Tone.NONE, Levels.coolant(null))
        assertEquals("engine off: 12.3 V is a resting battery", Tone.NONE, Levels.battery(12.3, running = false))
        assertEquals(Tone.WARN, Levels.battery(12.3, running = true))
        assertEquals(Tone.CRIT, Levels.battery(11.8, running = true))
        assertEquals(Tone.WARN, Levels.accel(-0.4))
        assertEquals(Tone.WARN, Levels.trim(-16.0))
    }
}
