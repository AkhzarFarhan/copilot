package com.copilot.amaze

import com.copilot.amaze.audio.ChimeSynth
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ChimeSynthTest {
    private fun peak(pcm: ShortArray, fromFraction: Double, toFraction: Double): Int {
        val a = (pcm.size * fromFraction).toInt()
        val b = (pcm.size * toFraction).toInt()
        var max = 0
        for (i in a until b) max = maxOf(max, abs(pcm[i].toInt()))
        return max
    }

    @Test
    fun urgentChimeKeepsItsLevelToTheEnd() {
        val pcm = ChimeSynth.renderPcm("alert_urgent")
        val first = peak(pcm, 0.0, 0.125)
        val last = peak(pcm, 0.875, 1.0)
        assertTrue("first=$first", first > 20_000)
        // Was ~7 % before: the decay ran over the whole 1.2 s pattern.
        assertTrue("last=$last first=$first", last >= first * 0.85)
    }

    @Test
    fun radarBeepsStayLoud() {
        val pcm = ChimeSynth.renderPcm("radar_beep")
        assertTrue(peak(pcm, 0.83, 1.0) >= peak(pcm, 0.0, 0.17) * 0.85)
    }

    @Test
    fun bellStillRingsDown() {
        val pcm = ChimeSynth.renderPcm("soft_bell")
        assertTrue(peak(pcm, 0.8, 1.0) < peak(pcm, 0.0, 0.2) / 3)
    }
}
