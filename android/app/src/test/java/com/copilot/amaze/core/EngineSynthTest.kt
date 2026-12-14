package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

class EngineSynthTest {
    private val rate = 22_050

    /** Idle, full-throttle run to 6,000 rpm, lift-off back down, idle, engine off. */
    private fun script(t: Double): Pair<Double?, Double> = when {
        t < 2.5 -> 780.0 to 0.05
        t < 6.5 -> (780 + (t - 2.5) / 4.0 * 5_220) to 0.9
        t < 9.5 -> (6_000 - (t - 6.5) / 3.0 * 4_200) to 0.0
        t < 11.5 -> 800.0 to 0.05
        else -> null to 0.0
    }

    private fun render(p: EngineSynth.Profile): ShortArray {
        val s = EngineSynth(rate).apply { profile = p }
        val total = (13.0 * rate).toInt()
        val out = ShortArray(total)
        val block = ShortArray(441)
        var i = 0
        while (i < total) {
            val n = minOf(block.size, total - i)
            val (rpm, thr) = script(i.toDouble() / rate)
            s.render(block, n, rpm, thr, 1.0)
            System.arraycopy(block, 0, out, i, n)
            i += n
        }
        return out
    }

    private fun rms(a: ShortArray, from: Double, to: Double): Double {
        var sum = 0.0
        val s = (from * rate).toInt(); val e = (to * rate).toInt()
        for (k in s until e) sum += (a[k] / 32768.0).let { it * it }
        return sqrt(sum / (e - s))
    }

    @Test fun everyProfileFollowsRevsWithoutClippingAndFadesOut() {
        val dir = File(System.getProperty("screenshotDir") ?: "build/screenshots", "engine").apply { mkdirs() }
        for (p in EngineSynth.PROFILES) {
            val pcm = render(p)
            val idle = rms(pcm, 1.0, 2.5)
            val wot = rms(pcm, 5.5, 6.5)
            val off = rms(pcm, 12.6, 13.0)
            val peak = pcm.maxOf { abs(it.toInt()) } / 32768.0
            println("${p.key}: idle %.3f  full throttle %.3f  off %.4f  peak %.2f".format(idle, wot, off, peak))
            assertTrue("${p.key} louder at full throttle", wot > idle * 1.3)
            assertTrue("${p.key} audible at idle", idle > 0.02)
            assertTrue("${p.key} not clipping hard", peak < 0.99)
            assertEquals("${p.key} silent when the engine stops", 0.0, off, 0.003)
            wav(File(dir, "engine_${p.key}.wav"), pcm)
        }
    }

    private fun wav(f: File, pcm: ShortArray) {
        DataOutputStream(FileOutputStream(f)).use { o ->
            fun i32(v: Int) { o.write(v and 255); o.write(v shr 8 and 255); o.write(v shr 16 and 255); o.write(v shr 24 and 255) }
            fun i16(v: Int) { o.write(v and 255); o.write(v shr 8 and 255) }
            o.writeBytes("RIFF"); i32(36 + pcm.size * 2); o.writeBytes("WAVEfmt "); i32(16); i16(1); i16(1)
            i32(rate); i32(rate * 2); i16(2); i16(16); o.writeBytes("data"); i32(pcm.size * 2)
            for (s in pcm) i16(s.toInt())
        }
    }
}
