package com.copilot.amaze.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import com.copilot.amaze.core.EngineSynth

/**
 * Streams the synthesized engine sound, following live RPM and throttle.
 *
 * Mixes over music (no audio focus taken) and drops to 15 % while an alert
 * plays. The thread and the AudioTrack exist only while the sound is on or a
 * preview plays; otherwise nothing runs.
 */
class EngineSound(
    private val live: () -> Pair<Double?, Double>,
    private val settings: () -> Triple<Boolean, String, Double>,
    private val alertBusy: () -> Boolean
) {
    @Volatile private var thread: Thread? = null
    @Volatile private var previewStart = 0L

    /** Call often (e.g. every tick): starts the thread when needed. */
    @Synchronized fun poke() {
        val (on, _, _) = settings()
        if ((on || previewing()) && thread == null) {
            thread = Thread({ loop() }, "engine-sound").apply { isDaemon = true; start() }
        }
    }

    /** 13 s demo: idle, full-throttle run to 6,000 rpm, lift-off, idle. */
    fun preview() {
        previewStart = SystemClock.elapsedRealtime()
        poke()
    }

    private fun previewing() = SystemClock.elapsedRealtime() - previewStart < 13_000

    private fun previewScript(t: Double): Pair<Double?, Double> = when {
        t < 2.0 -> 780.0 to 0.05
        t < 6.0 -> (780 + (t - 2.0) / 4.0 * 5_220) to 0.9
        t < 9.0 -> (6_000 - (t - 6.0) / 3.0 * 4_200) to 0.0
        t < 11.5 -> 800.0 to 0.05
        else -> null to 0.0
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val rate = 22_050
        val synth = EngineSynth(rate)
        val block = ShortArray(441)                                  // 20 ms
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(min, block.size * 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } catch (_: Exception) {
            synchronized(this) { thread = null }
            return
        }
        var quietSince = 0L
        var duck = 1.0
        try {
            track.play()
            while (true) {
                val (on, key, volume) = settings()
                val pv = previewing()
                if (synth.profile.key != key) synth.profile = EngineSynth.of(key)
                val (rpm, thr) = when {
                    pv -> previewScript((SystemClock.elapsedRealtime() - previewStart) / 1000.0)
                    on -> live()
                    else -> null to 0.0
                }
                duck += ((if (alertBusy()) 0.15 else 1.0) - duck) * 0.2
                synth.render(block, block.size, rpm, thr, volume * duck)
                track.write(block, 0, block.size)                    // blocks: paces the loop
                val now = SystemClock.elapsedRealtime()
                if (synth.audible || pv) quietSince = 0L
                else if (quietSince == 0L) quietSince = now
                else if (now - quietSince > 3_000 && !on && !pv) break
                else if (now - quietSince > 3_000) { track.pause(); Thread.sleep(250); track.play() }
            }
        } catch (_: Exception) {
        } finally {
            try { track.stop() } catch (_: Exception) { }
            track.release()
            synchronized(this) { thread = null }
        }
    }
}
