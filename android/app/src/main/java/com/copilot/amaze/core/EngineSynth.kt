package com.copilot.amaze.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Procedural engine sound that follows RPM and throttle ("active sound design").
 *
 * Model: a crankshaft angle advances with RPM; at each cylinder's firing angle
 * an exhaust pulse (a fast-decaying click plus a noise burst) excites a few
 * fixed exhaust resonances (band-pass filters) and a low "body" filter. Fixed
 * resonances with a rising firing frequency give the real "boom" bands as the
 * revs climb. Throttle adds pulse strength and soft-clip growl; lifting off at
 * high revs gives the overrun burble with occasional crackles.
 *
 * Pure Kotlin, one thread only. [render] fills 16-bit mono PCM.
 */
class EngineSynth(private val rate: Int = 22_050, seed: Long = 7) {

    class Resonance(val hz: Double, val q: Double, val gain: Double)

    class Profile(
        val key: String,
        val title: String,
        val cylinders: Int,
        /** Relative strength of each firing slot (bank / exhaust-length differences). */
        val amps: DoubleArray,
        /** Small timing offset per slot in crank degrees (uneven exhaust paths). */
        val offsets: DoubleArray,
        val resonances: List<Resonance>,
        val bodyHz: Double,
        val body: Double,
        val noise: Double,
        val drive: Double,
        val pulseMs: Double,
        val level: Double
    )

    private class BandPass(rate: Int, hz: Double, q: Double) {
        private val b0: Double; private val b2: Double; private val a1: Double; private val a2: Double
        private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

        init {
            val w = 2 * PI * hz / rate
            val alpha = sin(w) / (2 * q)
            val a0 = 1 + alpha
            b0 = alpha / a0; b2 = -alpha / a0
            a1 = -2 * cos(w) / a0; a2 = (1 - alpha) / a0
        }

        fun step(x: Double): Double {
            val y = b0 * x + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }

    private class LowPass(rate: Int, hz: Double) {
        private val k = 1 - exp(-2 * PI * hz / rate)
        private var y = 0.0
        fun step(x: Double): Double { y += k * (x - y); return y }
    }

    var profile: Profile = V8
        set(v) { field = v; build() }

    private lateinit var res: List<BandPass>
    private lateinit var body: LowPass
    private lateinit var intake: BandPass
    private var pulseDecay = 0.0
    private var noiseDecay = 0.0

    private var crank = 0.0
    private var rpm = 0.0
    private var load = 0.0
    private var env = 0.0
    private var pulse = 0.0
    private var burst = 0.0
    private var dc = 0.0
    private var rnd = seed xor 0x5DEECE66DL

    init { build() }

    private fun build() {
        val p = profile
        res = p.resonances.map { BandPass(rate, it.hz, it.q) }
        body = LowPass(rate, p.bodyHz)
        intake = BandPass(rate, 1200.0, 1.2)
        pulseDecay = exp(-1.0 / (p.pulseMs / 1000 * rate))
        noiseDecay = exp(-1.0 / (0.6 * p.pulseMs / 1000 * rate))
    }

    private fun white(): Double {
        rnd = rnd * 6364136223846793005L + 1442695040888963407L
        return ((rnd ushr 11).toDouble() / (1L shl 53)) * 2 - 1
    }

    /**
     * Renders [n] samples into [out].
     * [targetRpm] null = engine off / data lost (fades out). [throttle] 0..1.
     * [volume] 0..1 overall level.
     */
    fun render(out: ShortArray, n: Int, targetRpm: Double?, throttle: Double, volume: Double) {
        val p = profile
        val follow = 1 - exp(-1.0 / (0.09 * rate))          // RPM glides, 90 ms
        val loadFollow = 1 - exp(-1.0 / (0.06 * rate))
        val envFollow = 1 - exp(-1.0 / (0.25 * rate))
        val on = targetRpm != null && targetRpm > 300
        val goalRpm = if (on) targetRpm!!.coerceIn(500.0, 8_000.0) else rpm
        val goalLoad = throttle.coerceIn(0.0, 1.0)
        val slot = 720.0 / p.cylinders
        val overrunHigh = goalLoad < 0.03
        for (i in 0 until n) {
            rpm += (goalRpm - rpm) * follow
            load += (goalLoad - load) * loadFollow
            env += ((if (on) 1.0 else 0.0) - env) * envFollow
            val prev = crank
            crank += rpm / 60.0 * 360.0 / rate
            if (crank >= 720.0) crank -= 720.0
            // Firing events crossed this sample
            for (c in 0 until p.cylinders) {
                val a = (c * slot + p.offsets[c]).let { if (it < 0) it + 720 else it }
                val crossed = if (crank >= prev) a > prev && a <= crank else a > prev || a <= crank
                if (!crossed) continue
                var e = p.amps[c] * (0.45 + 0.75 * load)
                if (overrunHigh && rpm > 2_200) {
                    e *= 0.55
                    if (white() > 0.93) burst += 1.6               // overrun crackle
                }
                pulse += e
                burst += e * p.noise
            }
            val src = pulse + burst * white()
            pulse *= pulseDecay
            burst *= noiseDecay
            var y = body.step(src) * p.body
            for (k in res.indices) y += res[k].step(src) * p.resonances[k].gain
            y += intake.step(white()) * 0.05 * load * (rpm / 6_000.0)
            // Growl: drive the soft clipper harder with throttle
            val d = p.drive * (0.6 + 0.8 * load)
            y = tanh(y * d) / tanh(d)
            dc += (y - dc) * 0.002                                     // remove DC drift
            // Loudness follows load and revs (about 10 dB from idle to full throttle at high rpm)
            val dyn = (0.42 + 0.58 * load) * (0.6 + 0.4 * (rpm / 6_000.0).coerceAtMost(1.0))
            val s = (y - dc) * p.level * volume * env * dyn * 1.6
            out[i] = (s.coerceIn(-1.0, 1.0) * 32_000).toInt().toShort()
        }
    }

    val currentRpm: Double get() = rpm
    val audible: Boolean get() = env > 0.01

    companion object {
        private fun d(vararg v: Double) = v

        /** Cross-plane V8: even 90° firing, but uneven per bank → the classic burble. */
        val V8 = Profile(
            "v8", "V8 grand tourer", 8,
            amps = d(1.0, 0.68, 1.0, 0.95, 0.7, 1.0, 0.72, 0.66),
            offsets = d(0.0, 5.0, -3.0, 2.0, 6.0, -4.0, 3.0, 7.0),
            resonances = listOf(Resonance(95.0, 2.2, 1.0), Resonance(290.0, 3.0, 0.55), Resonance(820.0, 4.0, 0.22)),
            bodyHz = 140.0, body = 1.1, noise = 0.18, drive = 1.9, pulseMs = 1.6, level = 0.98
        )

        /** Flat-6: even 120° firing, bright metallic rasp. */
        val FLAT6 = Profile(
            "flat6", "Flat-6 sports car", 6,
            amps = d(1.0, 0.94, 0.98, 0.92, 1.0, 0.95),
            offsets = d(0.0, 1.5, -1.0, 1.0, -1.5, 0.5),
            resonances = listOf(Resonance(190.0, 2.4, 0.8), Resonance(560.0, 3.2, 0.75), Resonance(1650.0, 4.5, 0.4)),
            bodyHz = 200.0, body = 1.4, noise = 0.28, drive = 2.2, pulseMs = 1.1, level = 0.5
        )

        /** V12: 60° firing, smooth with a high-rpm scream. */
        val V12 = Profile(
            "v12", "V12 supercar", 12,
            amps = d(1.0, 0.97, 0.99, 0.96, 1.0, 0.97, 0.99, 0.96, 1.0, 0.97, 0.99, 0.96),
            offsets = DoubleArray(12),
            resonances = listOf(Resonance(280.0, 2.0, 0.7), Resonance(900.0, 3.0, 0.6), Resonance(2500.0, 4.5, 0.38)),
            bodyHz = 260.0, body = 0.45, noise = 0.12, drive = 1.7, pulseMs = 0.8, level = 1.05
        )

        val PROFILES = listOf(V8, FLAT6, V12)

        fun of(key: String?) = PROFILES.firstOrNull { it.key == key } ?: V8
    }
}
