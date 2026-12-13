package com.copilot.amaze.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.copilot.amaze.data.AppPrefs
import com.copilot.amaze.data.DtcTable
import com.copilot.amaze.state.AlertSnapshot
import java.util.Locale

private const val UTTERANCE_PREFIX = "copilot-"

class AlertEngine(
    private val context: Context,
    private val prefs: AppPrefs,
    private val onAlert: (AlertSnapshot) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var synthesizer: ChimeSynth? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var starting = false
    // Audio route the chimes were built for; rebuilt when Settings change it.
    private var builtChannel: String? = null
    private var builtBoost: Int? = null

    @Volatile var ready: Boolean = false
        private set

    private data class Queued(val alert: AlertSnapshot, val text: String)
    private val queue = ArrayDeque<Queued>()
    private var playing = false
    private val lastPlayed = mutableMapOf<String, Long>()

    /**
     * Bumped for every alert that starts playing. Delayed steps (speech after the
     * chime, the safety finish timer) and TTS callbacks carry the generation they
     * were made for and do nothing if a newer alert (e.g. a P1) has taken over, so
     * leftovers from the previous alert can't drop focus/ducking mid-P1.
     */
    private var generation = 0

    fun start() {
        if (starting || ready) return
        starting = true
        buildSynth()
        createTts()
        ready = (synthesizer?.readyCount() ?: 0) > 0
    }

    private fun buildSynth() {
        synthesizer?.release()
        val scale = when (prefs.volumeBoostPercent) {
            25, 50 -> 1.0f
            else -> 0.85f
        }
        val synth = ChimeSynth(attributes(), scale)
        synth.prepare()
        synthesizer = synth
        builtChannel = prefs.alertChannel
        builtBoost = prefs.volumeBoostPercent
        tts?.let { engine -> runCatching { engine.setAudioAttributes(attributes(speech = true)) } }
    }

    /** Picks up a changed alert channel or volume boost from Settings before the next sound. */
    private fun refreshRouteIfChanged() {
        if (builtChannel != prefs.alertChannel || builtBoost != prefs.volumeBoostPercent) buildSynth()
    }

    fun stop() {
        generation++
        mainHandler.removeCallbacksAndMessages(null)
        synthesizer?.stop()
        runCatching { tts?.stop() }
        abandonFocus()
        queue.clear()
        playing = false
        ready = false
        starting = false
    }

    fun release() {
        stop()
        synthesizer?.release()
        synthesizer = null
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
    }

    fun isReady(): Boolean = ready && (synthesizer?.readyCount() ?: 0) > 0

    fun handle(alert: AlertSnapshot) {
        onAlert(alert)
        if (!alert.audio) return
        if (alert.id == "REDLINE_BEEP") {
            mainHandler.post { if (!playing) playChime(alert, interrupt = false) }
            return
        }
        val text = spokenText(alert)
        val now = alert.receivedElapsedMs
        val last = lastPlayed[alert.id] ?: Long.MIN_VALUE / 4
        if (now - last < 10_000L) return
        lastPlayed[alert.id] = now
        val shouldSound = when (alert.priority) {
            1 -> true
            2 -> prefs.voiceLevel != "safety"
            else -> prefs.voiceLevel == "all"
        }
        if (!shouldSound) return
        mainHandler.post {
            if (alert.priority == 1) {
                // P1 cuts off whatever is playing or speaking, and drops queued P2/P3.
                queue.clear()
                playNow(Queued(alert, text))
                return@post
            }
            val queued = Queued(alert, text)
            if (queue.size >= 2) {
                val oldestP3 = queue.firstOrNull { it.alert.priority == 3 }
                if (oldestP3 != null) queue.remove(oldestP3) else return@post
            }
            queue.addLast(queued)
            if (!playing) playNext()
        }
    }

    fun testChime(name: String) {
        mainHandler.post {
            refreshRouteIfChanged()
            playChime(name, interrupt = true)
        }
    }

    fun testSpeech() {
        mainHandler.post {
            refreshRouteIfChanged()
            val gen = ++generation
            playing = true
            requestFocus(transient = true)
            speak("Co-Pilot voice test", gen)
            mainHandler.postDelayed({ finishCurrent(gen) }, 6000L)
        }
    }

    private fun playNow(item: Queued) {
        refreshRouteIfChanged()
        val gen = ++generation
        playing = true
        // Stop anything still sounding from the previous alert before taking focus.
        runCatching { tts?.stop() }
        synthesizer?.stop()
        abandonFocus()
        requestFocus(transient = item.alert.priority == 1)
        val chime = item.alert.chime ?: defaultChime(item.alert.priority)
        playChime(chime, interrupt = true)
        val delay = chimeDurationMs(chime)
        if (item.text.isNotBlank()) {
            mainHandler.postDelayed({
                if (gen != generation) return@postDelayed
                if (!speak(item.text, gen)) finishCurrent(gen)
            }, delay)
            // Safety net if the TTS engine never reports done.
            val speechBudget = 4000L + item.text.length * 90L
            mainHandler.postDelayed({ finishCurrent(gen) }, delay + speechBudget)
        } else {
            mainHandler.postDelayed({ finishCurrent(gen) }, delay)
        }
    }

    private fun playNext() {
        val item = queue.removeFirstOrNull() ?: run { playing = false; return }
        playNow(item)
    }

    private fun finishCurrent(gen: Int) {
        if (gen != generation || !playing) return
        playing = false
        abandonFocus()
        playNext()
    }

    private fun playChime(alert: AlertSnapshot, interrupt: Boolean) {
        playChime(alert.chime ?: defaultChime(alert.priority), interrupt)
    }

    private fun playChime(name: String, interrupt: Boolean) {
        val synth = synthesizer ?: return
        if (interrupt) synth.stop()
        synth.play(name)
    }

    private fun defaultChime(priority: Int): String = when (priority) {
        1 -> "alert_urgent"
        2 -> "double_marimba"
        else -> "soft_bell"
    }

    private fun chimeDurationMs(name: String?): Long = when (name) {
        "alert_urgent" -> 1300L
        "radar_beep" -> 950L
        "double_marimba" -> 450L
        "soft_bell" -> 750L
        "gentle" -> 400L
        "redline_beep" -> 250L
        else -> 750L
    }

    private fun spokenText(alert: AlertSnapshot): String {
        if (alert.id == "DTC_PENDING") {
            val codes = alert.extras?.optJSONArray("codes")
            val list = mutableListOf<String>()
            if (codes != null) {
                for (i in 0 until codes.length()) {
                    val code = codes.optString(i)
                    if (code.isNotBlank()) list += DtcTable.spoken(context, code)
                }
            }
            if (list.isNotEmpty()) return "New engine code ${list.joinToString(". ")}."
        }
        return alert.message
    }

    private fun createTts() {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val locales = listOf(Locale("en", "IN"), Locale.US, Locale.getDefault())
                var chosen: Locale? = null
                for (locale in locales) {
                    val result = tts?.setLanguage(locale)
                    if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                        chosen = locale
                        break
                    }
                }
                tts?.setSpeechRate(1.05f)
                // Speech goes out on the same channel as the chimes (Settings › Alert channel),
                // not on media volume.
                runCatching { tts?.setAudioAttributes(attributes(speech = true)) }
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) { onUtteranceEnded(utteranceId) }
                    @Deprecated("deprecated")
                    override fun onError(utteranceId: String?) { onUtteranceEnded(utteranceId) }
                    override fun onError(utteranceId: String?, errorCode: Int) { onUtteranceEnded(utteranceId) }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) { onUtteranceEnded(utteranceId) }
                })
                ttsReady = chosen != null
            }
        }
    }

    private fun onUtteranceEnded(utteranceId: String?) {
        val gen = utteranceId?.removePrefix(UTTERANCE_PREFIX)?.toIntOrNull() ?: return
        mainHandler.post { finishCurrent(gen) }
    }

    /** Speaks [text] for alert generation [gen], replacing any speech in progress. */
    private fun speak(text: String, gen: Int): Boolean {
        if (text.isBlank()) return false
        val engine = tts
        if (engine == null || !ttsReady) return false
        // KEY_PARAM_VOLUME is 0..1; values above 1 are invalid, so speech always uses full
        // stream volume. "Volume boost" raises the chime level instead.
        val params = android.os.Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
        }
        return engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, UTTERANCE_PREFIX + gen) == TextToSpeech.SUCCESS
    }

    private fun requestFocus(transient: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val gain = if (transient) {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        } else {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        }
        focusRequest = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(attributes(speech = true))
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS) {
                    synthesizer?.stop()
                    tts?.stop()
                }
            }
            .build()
        focusRequest?.let { runCatching { audioManager.requestAudioFocus(it) } }
    }

    private fun abandonFocus() {
        focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    private fun attributes(speech: Boolean = false): AudioAttributes {
        val usage = when (prefs.alertChannel) {
            "alarm" -> AudioAttributes.USAGE_ALARM
            "media" -> AudioAttributes.USAGE_MEDIA
            else -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        }
        return AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(
                if (speech) AudioAttributes.CONTENT_TYPE_SPEECH
                else AudioAttributes.CONTENT_TYPE_SONIFICATION
            )
            .build()
    }
}

