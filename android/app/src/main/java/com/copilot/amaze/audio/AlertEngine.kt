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

    @Volatile var ready: Boolean = false
        private set

    private data class Queued(val alert: AlertSnapshot, val text: String)
    private val queue = ArrayDeque<Queued>()
    private var playing = false
    private val lastPlayed = mutableMapOf<String, Long>()

    fun start() {
        if (starting || ready) return
        starting = true
        val scale = when (prefs.volumeBoostPercent) {
            25, 50 -> 1.0f
            else -> 0.85f
        }
        val synth = ChimeSynth(attributes(), scale)
        synth.prepare()
        synthesizer = synth
        createTts()
        ready = synth.readyCount() > 0
    }

    fun stop() {
        mainHandler.removeCallbacksAndMessages(null)
        synthesizer?.stop()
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
            playChime(alert, interrupt = false)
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
        mainHandler.post { playChime(name, interrupt = true) }
    }

    fun testSpeech() {
        mainHandler.post {
            requestFocus(transient = true)
            speak("Co-Pilot voice test", interrupt = true)
        }
    }

    private fun playNow(item: Queued) {
        playing = true
        requestFocus(transient = item.alert.priority == 1)
        synthesizer?.stop()
        playChime(item.alert.chime ?: "soft_bell", interrupt = true)
        val delay = chimeDurationMs(item.alert.chime)
        if (item.text.isNotBlank()) {
            mainHandler.postDelayed({
                speak(item.text, interrupt = false)
                if (!ttsReady) finishCurrent()
            }, delay)
            mainHandler.postDelayed({ finishCurrent() }, delay + 5000L)
        } else {
            mainHandler.postDelayed({ finishCurrent() }, delay)
        }
    }

    private fun playNext() {
        val item = queue.removeFirstOrNull() ?: run { playing = false; return }
        playNow(item)
    }

    private fun finishCurrent() {
        if (!playing) return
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
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) { mainHandler.post { finishCurrent() } }
                    @Deprecated("deprecated")
                    override fun onError(utteranceId: String?) { mainHandler.post { finishCurrent() } }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        mainHandler.post { finishCurrent() }
                    }
                })
                ttsReady = chosen != null
            }
        }
    }

    private fun speak(text: String, interrupt: Boolean) {
        if (text.isBlank()) return
        val engine = tts
        if (engine == null || !ttsReady) {
            if (!interrupt) finishCurrent()
            return
        }
        val mode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val boost = when (prefs.volumeBoostPercent) {
            25 -> 1.25f
            50 -> 1.5f
            else -> 1f
        }
        val params = android.os.Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, boost)
        }
        engine.speak(text, mode, params, "copilot-${System.nanoTime()}")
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

