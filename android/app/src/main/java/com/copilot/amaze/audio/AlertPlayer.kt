package com.copilot.amaze.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Plays alerts: chime, then speech, with audio focus (plan 7).
 *
 * Everything runs on one "audio" thread. Each playback gets a generation
 * number; callbacks and timeouts from an older generation are ignored, so a
 * P1 that interrupts a P2 can never be cut short by the P2's leftovers.
 */
class AlertPlayer(private val context: Context) {
    private val thread = HandlerThread("audio").apply { start() }
    private val h = Handler(thread.looper)
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var synth: ChimeSynth? = null
    private var tts: TextToSpeech? = null
    private var focus: AudioFocusRequest? = null
    private var channel = "navigation"

    private class Item(val prio: Int, val chime: String?, val speech: String?)

    private val queue = ArrayDeque<Item>()
    @Volatile private var playing = false
    private var gen = 0

    /** Chimes are ready: the app can sound P1 alerts (gates the heartbeat). */
    /** True while an alert or the welcome sound plays (the engine sound ducks). */
    val busy: Boolean get() = playing || media != null

    @Volatile var ready = false
        private set

    /** null while the speech engine is starting, then true/false. */
    @Volatile var ttsReady: Boolean? = null
        private set

    fun start(channel: String, boostPct: Int) {
        h.post {
            configure(channel, boostPct)
            if (tts == null) initTts()
        }
    }

    /** Rebuild chimes for a new channel or boost. */
    fun reconfigure(channel: String, boostPct: Int) = h.post { configure(channel, boostPct) }

    private fun configure(ch: String, boostPct: Int) {
        channel = ch
        synth?.release()
        val s = ChimeSynth(attrs(speech = false), 0.75f * (1 + boostPct / 100f))
        ready = s.prepare()
        synth = s
        tts?.setAudioAttributes(attrs(speech = true))
    }

    private fun initTts() {
        tts = TextToSpeech(context.applicationContext) { status ->
            h.post {
                val engine = tts
                if (status != TextToSpeech.SUCCESS || engine == null) {
                    ttsReady = false
                    return@post
                }
                var ok = false
                for (loc in listOf(Locale("en", "IN"), Locale.US, Locale.getDefault())) {
                    val r = try { engine.setLanguage(loc) } catch (_: Exception) { TextToSpeech.LANG_NOT_SUPPORTED }
                    if (r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED) { ok = true; break }
                }
                engine.setSpeechRate(1.05f)
                engine.setAudioAttributes(attrs(speech = true))
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { h.post { done(id) } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { h.post { done(id) } }
                    override fun onError(id: String?, code: Int) { h.post { done(id) } }
                    override fun onStop(id: String?, interrupted: Boolean) { h.post { done(id) } }
                })
                ttsReady = ok
            }
        }
    }

    /** P1 ([preempt]) interrupts anything playing; P2/P3 queue (depth 2, oldest P3 dropped). */
    fun play(prio: Int, chime: String?, speech: String?, preempt: Boolean) = h.post {
        val item = Item(prio, chime, speech)
        if (preempt) {
            queue.clear()
            stopNow()
            begin(item)
            return@post
        }
        if (playing) {
            if (queue.size >= 2) {
                val p3 = queue.firstOrNull { it.prio == 3 }
                if (p3 != null) queue.remove(p3) else return@post
            }
            queue.addLast(item)
        } else {
            begin(item)
        }
    }

    /** Plays once nothing else is sounding (e.g. after the welcome sound), giving up after [maxWaitMs]. */
    fun playWhenIdle(prio: Int, chime: String?, speech: String?, maxWaitMs: Long = 30_000) {
        val until = android.os.SystemClock.elapsedRealtime() + maxWaitMs
        val check = object : Runnable {
            override fun run() {
                val late = android.os.SystemClock.elapsedRealtime() > until
                if ((!busy && ttsReady != null) || late) play(prio, chime, speech, preempt = false)
                else h.postDelayed(this, 500)
            }
        }
        h.postDelayed(check, 1_500)
    }

    /** A short beep without focus or speech (REDLINE_BEEP). */
    fun beep(chime: String) = h.post { if (!playing) synth?.play(chime) }

    fun testChimes() = h.post {
        var delay = 0L
        for (name in ChimeSynth.NAMES) {
            h.postDelayed({ synth?.play(name) }, delay)
            delay += (synth?.lengthMs(name) ?: 500) + 400
        }
    }

    fun testVoice() = play(2, "soft_bell", "Co-Pilot voice test", preempt = false)

    fun release() = h.post {
        stopNow()
        synth?.release()
        synth = null
        ready = false
        try { tts?.shutdown() } catch (_: Exception) { }
        tts = null
        thread.quitSafely()
    }

    private fun begin(item: Item) {
        stopMedia()
        val g = ++gen
        playing = true
        requestFocus(item.prio == 1)
        val chimeMs = if (item.chime != null) (synth?.lengthMs(item.chime) ?: 0L) else 0L
        if (item.chime != null) synth?.play(item.chime)
        val speech = item.speech
        if (speech != null && ttsReady == true) {
            h.postDelayed({
                if (g != gen) return@postDelayed
                val params = Bundle()
                params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "g$g")
                val r = try { tts?.speak(speech, TextToSpeech.QUEUE_FLUSH, params, "g$g") } catch (_: Exception) { null }
                if (r != TextToSpeech.SUCCESS) finish(g)
            }, chimeMs + 100)
            h.postDelayed({ finish(g) }, chimeMs + 12_000)      // safety net
        } else {
            h.postDelayed({ finish(g) }, chimeMs + 150)
        }
    }

    private fun done(utteranceId: String?) {
        val g = utteranceId?.removePrefix("g")?.toIntOrNull() ?: return
        finish(g)
    }

    private fun finish(g: Int) {
        if (g != gen || !playing) return
        playing = false
        abandonFocus()
        queue.removeFirstOrNull()?.let { begin(it) }
    }

    @Volatile private var media: android.media.MediaPlayer? = null

    /** Plays an audio file (the welcome sound) with ducking, cut after [maxMs]. An alert interrupts it. */
    fun playFile(file: java.io.File, maxMs: Long) = h.post {
        if (playing) return@post
        stopMedia()
        val mp = android.media.MediaPlayer()
        try {
            mp.setAudioAttributes(attrs(speech = false))
            mp.setDataSource(file.absolutePath)
            mp.prepare()
        } catch (_: Exception) {
            mp.release()
            return@post
        }
        media = mp
        val g = ++gen
        requestFocus(exclusive = false)
        mp.setOnCompletionListener { h.post { if (media === mp) { stopMedia(); if (g == gen) abandonFocus() } } }
        mp.start()
        h.postDelayed({ if (media === mp) { stopMedia(); if (g == gen) abandonFocus() } }, maxMs)
    }

    private fun stopMedia() {
        val mp = media ?: return
        media = null
        try { mp.stop() } catch (_: Exception) { }
        mp.release()
    }

    private fun stopNow() {
        gen++
        playing = false
        stopMedia()
        synth?.stop()
        try { tts?.stop() } catch (_: Exception) { }
    }

    private fun requestFocus(exclusive: Boolean) {
        abandonFocus()
        val req = AudioFocusRequest.Builder(
            if (exclusive) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        ).setAudioAttributes(attrs(speech = true)).setWillPauseWhenDucked(false).build()
        focus = req
        try { am.requestAudioFocus(req) } catch (_: Exception) { }
    }

    private fun abandonFocus() {
        focus?.let { try { am.abandonAudioFocusRequest(it) } catch (_: Exception) { } }
        focus = null
    }

    private fun attrs(speech: Boolean): AudioAttributes = AudioAttributes.Builder()
        .setUsage(
            when (channel) {
                "alarm" -> AudioAttributes.USAGE_ALARM
                "media" -> AudioAttributes.USAGE_MEDIA
                else -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
            }
        )
        .setContentType(if (speech) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
}
