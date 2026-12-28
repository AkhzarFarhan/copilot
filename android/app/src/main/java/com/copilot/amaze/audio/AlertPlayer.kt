package com.copilot.amaze.audio

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.copilot.amaze.core.Trace
import com.copilot.amaze.core.VoiceLines
import java.util.Locale

/**
 * Plays alerts: chime, then speech, with audio focus (plan 7).
 *
 * A fixed sentence is a sound file: the owner's own one, else the built-in one ([VoiceClips]).
 * Text-to-speech only says what has changing words, and stands in when a file can't be played.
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
    private val voice = SpeechStarter<TextToSpeech>(
        open = ::openVoice,
        close = { try { it.shutdown() } catch (_: Exception) { } },
        installed = ::installedVoices,
        later = { ms, action -> h.postDelayed(action, ms) },
        changed = ::onVoiceChanged
    )
    private val tts: TextToSpeech? get() = voice.engine
    private var focus: AudioFocusRequest? = null
    private var channel = "navigation"

    val clips = VoiceClips(context)

    /** [spare]: the sentence to say when [speech] needs text-to-speech and there is none. */
    private class Item(val prio: Int, val chime: String?, val speech: String?, val spare: String?)

    private val queue = ArrayDeque<Item>()
    @Volatile private var playing = false
    private var gen = 0

    /** True while an alert or the welcome sound plays (the engine sound ducks). */
    val busy: Boolean get() = playing || media != null

    /** Chimes are ready: the app can sound P1 alerts (gates the heartbeat). */
    @Volatile var ready = false
        private set

    /** A voice answered; null while it is asked for. */
    @Volatile private var ttsReady: Boolean? = null
    /** It answered, but its last sentence failed. */
    @Volatile private var ttsFailing = false

    /** Does text-to-speech work? Null while a voice is asked for. */
    val speaks: Boolean? get() = if (ttsFailing) false else ttsReady

    /** The last sound file of a sentence could not be played. */
    @Volatile private var clipsFailing = false

    /** Can the fixed warnings be spoken, by file or by text-to-speech? */
    val warns: Boolean? get() = if (!clipsFailing) true else speaks

    /** The voice in use, or why there is none. */
    @Volatile var voiceText = "not started"
        private set

    fun start(channel: String, boostPct: Int) {
        h.post {
            configure(channel, boostPct)
            if (ttsReady != true) voice.start()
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

    // ---- the voice

    private fun openVoice(name: String?, answer: (String?) -> Unit): TextToSpeech {
        Trace.log("TTS", "asking ${name ?: "the default voice"}")
        val at = SystemClock.elapsedRealtime()
        lateinit var engine: TextToSpeech
        engine = TextToSpeech(context.applicationContext, { status ->
            h.post {
                val problem = if (status == TextToSpeech.SUCCESS) prepare(engine) else "could not start"
                Trace.log("TTS", "${name ?: "the default voice"} answered after ${SystemClock.elapsedRealtime() - at} ms: ${problem ?: "ready"}")
                answer(problem)
            }
        }, name)
        return engine
    }

    /** Sets language, speed and sound channel. Returns what is wrong, or null. */
    private fun prepare(engine: TextToSpeech): String? {
        val language = listOf(Locale("en", "IN"), Locale.US, Locale.getDefault()).firstOrNull { loc ->
            val r = try { engine.setLanguage(loc) } catch (_: Exception) { TextToSpeech.LANG_NOT_SUPPORTED }
            r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        } ?: return "has no English voice"
        Trace.log("TTS", "language $language")
        engine.setSpeechRate(1.05f)
        engine.setAudioAttributes(attrs(speech = true))
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { h.post { spoke(null); done(id) } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { onError(id, TextToSpeech.ERROR) }
            override fun onError(id: String?, code: Int) { h.post { spoke(code); done(id) } }
            override fun onStop(id: String?, interrupted: Boolean) { h.post { done(id) } }
        })
        return null
    }

    private fun installedVoices(): List<String> = try {
        context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.serviceInfo.packageName }.distinct()
    } catch (e: Exception) {
        Trace.log("TTS", "could not list the voices: $e")
        emptyList()
    }

    private fun onVoiceChanged() {
        ttsFailing = false
        voiceText = when (voice.ready) {
            true -> voice.name ?: try { tts?.defaultEngine } catch (_: Exception) { null } ?: "default voice"
            false -> voice.problem ?: "not working"
            null -> "starting"
        }
        ttsReady = voice.ready
        Trace.log("TTS", "speech ${when (voice.ready) { true -> "works"; false -> "is off"; null -> "starts" }}: $voiceText")
    }

    /** A sentence came out, or failed with one of Android's codes. */
    private fun spoke(error: Int?) {
        if (ttsReady != true || (error == null && !ttsFailing)) return
        ttsFailing = error != null
        voiceText = when (error) {
            null -> voice.name ?: "default voice"
            TextToSpeech.ERROR_NOT_INSTALLED_YET -> "its voice data isn't downloaded yet"
            TextToSpeech.ERROR_NETWORK, TextToSpeech.ERROR_NETWORK_TIMEOUT -> "this voice needs the internet"
            else -> "the voice answers, but can't speak (error $error)"
        }
        Trace.log("TTS", if (error == null) "speaks again" else "could not speak: $voiceText")
    }

    /** Asks for a voice again, e.g. at key-on: one may have been installed meanwhile. */
    fun retryVoice() = h.post { if (voice.ready == false) voice.start() }

    private var brokeAt = Long.MIN_VALUE / 2

    /** The engine went away, e.g. because it was updated. */
    private fun voiceBroke() {
        val now = SystemClock.elapsedRealtime()
        if (now - brokeAt < 60_000) return
        brokeAt = now
        Trace.log("TTS", "the voice took no sentence, starting it again")
        voice.start()
    }

    // ---- alerts

    /** P1 ([preempt]) interrupts anything playing; P2/P3 queue (depth 2, oldest P3 dropped). */
    fun play(prio: Int, chime: String?, speech: String?, preempt: Boolean, spare: String? = null) = h.post {
        val item = Item(prio, chime, speech, spare)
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
        val until = SystemClock.elapsedRealtime() + maxWaitMs
        val check = object : Runnable {
            override fun run() {
                val late = SystemClock.elapsedRealtime() > until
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

    /** The voice of the warnings. Also asks for text-to-speech again: one may have been installed meanwhile. */
    fun testVoice() = h.post {
        if (voice.ready == false) voice.start()
        play(2, "soft_bell", VoiceLines.line(VoiceLines.TEST)?.text, preempt = false)
    }

    /** Text-to-speech alone, which reads out new engine codes and the last drive. */
    fun testReader() = h.post {
        if (voice.ready == false) voice.start()
        playWhenIdle(2, null, READER_TEST)
    }

    /** Settings: how one sentence sounds. */
    fun playLine(key: String) = h.post { play(2, null, VoiceLines.line(key)?.text, preempt = false) }

    fun release() = h.post {
        stopNow()
        synth?.release()
        synth = null
        ready = false
        voice.stop()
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
        val key = VoiceLines.keyOf(speech) ?: item.spare?.takeIf { ttsReady != true }
        when {
            key != null -> sayClip(g, clips.sources(key), VoiceLines.line(key)?.text ?: speech, chimeMs + 100)
            speech != null && ttsReady == true -> sayText(g, speech, chimeMs + 100)
            else -> h.postDelayed({ finish(g) }, chimeMs + 150)
        }
    }

    /** Plays the first of [sources] that works, [delayMs] from now; none does: text-to-speech says [text]. */
    private fun sayClip(g: Int, sources: List<(MediaPlayer) -> Unit>, text: String?, delayMs: Long) {
        val mp = open(sources)
        if (mp == null) {
            clipsFailing = true
            Trace.log("VOICE", "no sound file for “$text” could be played")
            if (text != null && ttsReady == true) sayText(g, text, delayMs) else h.postDelayed({ finish(g) }, delayMs)
            return
        }
        clip = mp
        val long = try { mp.duration.toLong() } catch (_: Exception) { 0L }.coerceIn(0, VoiceClips.MAX_MS)
        mp.setOnCompletionListener { h.post { if (clip === mp) { clipsFailing = false; finish(g) } } }
        mp.setOnErrorListener { _, what, extra ->
            h.post { if (clip === mp) { clipsFailing = true; Trace.log("VOICE", "“$text” stopped with error $what/$extra"); finish(g) } }
            true
        }
        h.postDelayed({ if (g == gen && clip === mp) try { mp.start() } catch (_: Exception) { finish(g) } }, delayMs)
        h.postDelayed({ finish(g) }, delayMs + long + 1_000)      // safety net
    }

    private fun open(sources: List<(MediaPlayer) -> Unit>): MediaPlayer? {
        for (source in sources) {
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(attrs(speech = true))
                source(mp)
                mp.prepare()
                return mp
            } catch (e: Exception) {
                Trace.log("VOICE", "a sound file can't be played: $e")
                mp.release()
            }
        }
        return null
    }

    private fun sayText(g: Int, speech: String, delayMs: Long) {
        h.postDelayed({
            if (g != gen) return@postDelayed
            val params = Bundle()
            params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "g$g")
            val r = try { tts?.speak(speech, TextToSpeech.QUEUE_FLUSH, params, "g$g") } catch (_: Exception) { null }
            if (r != TextToSpeech.SUCCESS) {
                finish(g)
                voiceBroke()
            }
        }, delayMs)
        h.postDelayed({ finish(g) }, delayMs + 12_000)      // safety net
    }

    private fun done(utteranceId: String?) {
        val g = utteranceId?.removePrefix("g")?.toIntOrNull() ?: return
        finish(g)
    }

    private fun finish(g: Int) {
        if (g != gen || !playing) return
        playing = false
        stopClip()
        abandonFocus()
        queue.removeFirstOrNull()?.let { begin(it) }
    }

    /** The sentence being played from a file. */
    private var clip: MediaPlayer? = null

    private fun stopClip() {
        val mp = clip ?: return
        clip = null
        try { mp.stop() } catch (_: Exception) { }
        mp.release()
    }

    @Volatile private var media: MediaPlayer? = null

    /** Plays an audio file (the welcome sound) with ducking, cut after [maxMs]. An alert interrupts it. */
    fun playFile(file: java.io.File, maxMs: Long) = h.post {
        if (playing) return@post
        stopMedia()
        val mp = MediaPlayer()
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
        stopClip()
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

    private companion object {
        const val READER_TEST = "New engine code P 0 3 0 2, cylinder 2 misfire."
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
