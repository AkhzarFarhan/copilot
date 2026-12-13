package com.copilot.amaze.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Procedural chimes (plan 7.2), rendered once into static AudioTracks.
 * Every note has its own 5 ms attack, exponential decay and 8 ms release,
 * so repeated notes (alert_urgent, radar_beep) stay equally loud.
 */
class ChimeSynth(private val attributes: AudioAttributes, private val gain: Float) {

    private class Note(val hz: Double, val ms: Int, val tauMs: Double, val amp: Double, val overtone: Double = 2.0, val overAmp: Double = 0.3)

    private val tracks = HashMap<String, AudioTrack>()
    private val lengths = HashMap<String, Long>()

    fun prepare(): Boolean {
        for ((name, notes) in RECIPES) {
            try {
                val pcm = render(notes)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(pcm.size * 2)
                    .build()
                if (track.state == AudioTrack.STATE_NO_STATIC_DATA || track.state == AudioTrack.STATE_INITIALIZED) {
                    track.write(pcm, 0, pcm.size)
                    tracks[name] = track
                    lengths[name] = pcm.size * 1000L / RATE
                } else {
                    track.release()
                }
            } catch (_: Exception) {
            }
        }
        return tracks.size == RECIPES.size
    }

    fun ready(): Boolean = tracks.size == RECIPES.size

    /** Length in ms of a chime (unknown names play soft_bell). */
    fun lengthMs(name: String?): Long = lengths[resolve(name)] ?: 0L

    fun play(name: String?) {
        val t = tracks[resolve(name)] ?: return
        try {
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
            t.reloadStaticData()
            t.play()
        } catch (_: Exception) {
        }
    }

    fun stop() {
        for (t in tracks.values) try { if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop() } catch (_: Exception) { }
    }

    fun release() {
        for (t in tracks.values) try { t.release() } catch (_: Exception) { }
        tracks.clear()
    }

    private fun resolve(name: String?) = if (name != null && RECIPES.containsKey(name)) name else "soft_bell"

    private fun render(notes: List<Note>): ShortArray {
        val total = notes.sumOf { it.ms * RATE / 1000 }
        val pcm = ShortArray(total)
        var i = 0
        for (n in notes) {
            val count = n.ms * RATE / 1000
            val attack = 0.005 * RATE
            val release = 0.008 * RATE
            for (j in 0 until count) {
                if (n.hz <= 0) { pcm[i++] = 0; continue }
                val t = j.toDouble() / RATE
                val env = min(1.0, j / attack) * min(1.0, (count - j) / release) * exp(-t * 1000.0 / n.tauMs)
                val w = 2 * PI * n.hz * t
                val s = (sin(w) + n.overAmp * sin(w * n.overtone)) / (1 + n.overAmp)
                val v = s * env * n.amp * gain
                pcm[i++] = (v.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
            }
        }
        return pcm
    }

    companion object {
        private const val RATE = 22_050

        private fun rest(ms: Int) = Note(0.0, ms, 1.0, 0.0)

        private val RECIPES: Map<String, List<Note>> = mapOf(
            "alert_urgent" to (1..4).flatMap { listOf(Note(1000.0, 150, 400.0, 0.9), Note(1400.0, 150, 400.0, 0.9)) },
            "radar_beep" to (1..6).flatMap { listOf(Note(1600.0, 80, 400.0, 0.8), rest(70)) },
            "double_marimba" to listOf(Note(784.0, 180, 90.0, 0.8), rest(50), Note(523.0, 220, 90.0, 0.8)),
            "soft_bell" to listOf(Note(880.0, 700, 250.0, 0.6, overtone = 1.5, overAmp = 0.4)),
            "gentle" to listOf(Note(660.0, 350, 150.0, 0.5)),
            "redline_beep" to (1..2).flatMap { listOf(Note(2000.0, 60, 400.0, 0.7), rest(40)) }
        )

        val NAMES: List<String> get() = RECIPES.keys.toList()
    }
}
