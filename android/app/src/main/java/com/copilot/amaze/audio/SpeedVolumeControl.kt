package com.copilot.amaze.audio

import android.content.Context
import android.media.AudioManager
import com.copilot.amaze.core.KnobTest
import com.copilot.amaze.core.SpeedVolume
import com.copilot.amaze.core.Trace
import com.copilot.amaze.engine.Prefs

/**
 * Speed volume on Android's music volume, and the knob test that says whether it can work here.
 * Off until the owner switches it on, which needs a passed knob test. Reads the volume once a
 * second, because Android has no public message for a change. Engine thread only, except the flags.
 */
class SpeedVolumeControl(context: Context, private val prefs: Prefs, private val busy: () -> Boolean) {
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val logic = SpeedVolume()
    private var running = false
    private var lastAt = Long.MIN_VALUE / 2
    private var saved: SpeedVolume.Applied? = null

    @Volatile var knob: KnobTest? = null
        private set

    /** The knob test's last result; null: never done. */
    val knobWorks: Boolean? get() = prefs.getLong(PREF_KNOB)?.let { it == 1L }

    val enabled: Boolean get() = prefs.getLong(PREF_ON) == 1L && knobWorks == true

    /** 1 to 3. */
    var strength: Int
        get() = (prefs.getLong(PREF_STRENGTH) ?: 2L).toInt().coerceIn(1, 3)
        set(v) = prefs.putLong(PREF_STRENGTH, v.toLong())

    /** False when the knob test hasn't passed. */
    fun enable(on: Boolean): Boolean {
        if (on && knobWorks != true) return false
        prefs.putLong(PREF_ON, if (on) 1 else 0)
        return true
    }

    private fun level(): Int? = try { am.getStreamVolume(AudioManager.STREAM_MUSIC) } catch (_: Exception) { null }

    fun startKnobTest(now: Long) {
        val l = level()
        knob = if (l == null) null else KnobTest(now, l)
        Trace.log("VOLUME", "knob test starts at $l of ${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}, fixed volume: ${am.isVolumeFixed}")
    }

    /** Five times a second from the engine; [speedKmh] null when unknown. */
    fun tick(now: Long, speedKmh: Double?) {
        knob?.takeIf { it.result == KnobTest.Result.WAITING }?.let { t ->
            val r = t.look(now, level() ?: return)
            if (r == KnobTest.Result.WAITING) return         // the volume is the driver's during the test
            prefs.putLong(PREF_KNOB, if (r == KnobTest.Result.MOVES) 1 else 0)
            Trace.log("VOLUME", "knob test: ${if (r == KnobTest.Result.MOVES) "the volume moved to ${t.to}" else "the volume stood still"}")
        }
        if (now - lastAt < 1_000) return
        lastAt = now
        val on = enabled
        if (!on && !running) return
        val l = level() ?: return
        if (on && !running) {
            running = true
            logic.restore(load(), l)
        }
        val next = if (on) {
            logic.tick(now, speedKmh, l, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), busy(), strength)
        } else {
            if (busy()) return
            running = false
            logic.release(l)
        }
        if (next != null) try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
            Trace.log("VOLUME", "music $l to $next at ${speedKmh?.toInt() ?: "?"} km/h")
        } catch (e: Exception) {
            Trace.log("VOLUME", "Android refused the volume: $e")
        }
        save()
    }

    /** Kept over a restart, or the added steps would stay in the volume for good. */
    private fun save() {
        val a = logic.applied
        if (a == saved) return
        saved = a
        prefs.putString(PREF_APPLIED, a?.let { "${it.level},${it.steps}" })
    }

    private fun load(): SpeedVolume.Applied? {
        val f = prefs.getString(PREF_APPLIED)?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return null
        return if (f.size == 2) SpeedVolume.Applied(f[0], f[1]) else null
    }

    private companion object {
        const val PREF_ON = "speed_volume"
        const val PREF_STRENGTH = "speed_volume_strength"
        const val PREF_KNOB = "volume_knob_works"
        const val PREF_APPLIED = "speed_volume_applied"
    }
}
