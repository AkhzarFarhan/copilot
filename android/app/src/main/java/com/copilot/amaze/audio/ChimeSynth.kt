package com.copilot.amaze.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class ChimeSynth(private val attributes: AudioAttributes, private val volumeScale: Float = 1f) {
    private val sampleRate = 22050
    private val tracks = mutableMapOf<String, AudioTrack>()

    fun prepare() {
        for (name in NAMES) {
            val pcm = render(name)
            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(pcm, 0, pcm.size)
            tracks[name] = track
        }
    }

    fun isReady(name: String?): Boolean = tracks.containsKey(resolve(name))

    fun readyCount(): Int = tracks.size

    fun play(name: String?) {
        val track = tracks[resolve(name)] ?: return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
            track.reloadStaticData()
            track.setVolume(volumeScale.coerceIn(0f, 1f))
            track.play()
        }
    }

    fun stop() {
        tracks.values.forEach { runCatching { it.stop() } }
    }

    fun release() {
        tracks.values.forEach { runCatching { it.release() } }
        tracks.clear()
    }

    private fun resolve(name: String?): String = if (name != null && name in NAMES) name else "soft_bell"

    private fun render(name: String): ShortArray = renderPcm(name, sampleRate)

    companion object {
        /**
         * Renders one chime. Repeating patterns (urgent, radar, redline) shape each tone
         * on its own so the last beep is as loud as the first; single tones (bells) keep
         * a natural ring-down. Every tone gets a 5 ms attack and release to avoid clicks.
         */
        fun renderPcm(name: String, sampleRate: Int = 22050): ShortArray {
            val segments = mutableListOf<Pair<Int, Int>>()
            fun add(freq: Int, ms: Int) { segments += freq to ms }
            fun gap(ms: Int) { segments += 0 to ms }
            when (name) {
                "alert_urgent" -> repeat(4) { add(1000, 150); add(1400, 150) }
                "radar_beep" -> repeat(6) { add(1600, 80); gap(70) }
                "double_marimba" -> { add(784, 180); gap(50); add(523, 220) }
                "soft_bell" -> add(880, 700)
                "gentle" -> add(660, 350)
                "redline_beep" -> repeat(2) { add(2000, 60); gap(40) }
                else -> add(880, 700)
            }
            val tauMs = when (name) {
                "alert_urgent" -> 1500.0   // per tone: stays near full level for its 150 ms
                "radar_beep", "redline_beep" -> 600.0
                "double_marimba" -> 90.0
                "soft_bell" -> 250.0
                else -> 180.0
            }
            val edge = sampleRate * 0.005
            val totalSamples = segments.sumOf { (it.second * sampleRate) / 1000 }
            val pcm = ShortArray(totalSamples)
            var index = 0
            for ((freq, ms) in segments) {
                val count = (ms * sampleRate) / 1000
                for (i in 0 until count) {
                    if (index >= pcm.size) break
                    val t = index.toDouble() / sampleRate
                    val attack = minOf(1.0, i / edge)
                    val release = minOf(1.0, (count - i) / edge)
                    val decay = exp(-(i.toDouble() / sampleRate) * 1000.0 / tauMs)
                    val sample = if (freq == 0) 0.0 else {
                        val phase = 2.0 * PI * freq * t
                        val tone = sin(phase) + if (name == "soft_bell") 0.4 * sin(phase * 1.5) else 0.3 * sin(phase * 2.0)
                        tone / 1.3 * attack * release * decay
                    }
                    pcm[index] = (sample.coerceIn(-1.0, 1.0) * Short.MAX_VALUE * 0.9).toInt().toShort()
                    index++
                }
            }
            return pcm
        }


        val NAMES = listOf(
            "alert_urgent", "radar_beep", "double_marimba",
            "soft_bell", "gentle", "redline_beep"
        )
    }
}
