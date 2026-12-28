package com.copilot.amaze.audio

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import com.copilot.amaze.core.VoiceLines
import java.io.File
import java.io.FileOutputStream

/**
 * The sound files of the fixed sentences: the owner's own ones in `files/voice/`, and the built-in
 * ones in `assets/voice/`. Neither needs a text-to-speech app or the internet.
 */
class VoiceClips(private val app: Context) {
    private val dir get() = File(app.filesDir, "voice")

    /** Keys of the sentences that have a file of the owner. */
    @Volatile var own: Set<String> = scan()
        private set

    private fun scan(): Set<String> = dir.list().orEmpty().filter { VoiceLines.line(it) != null && file(it).length() > 0 }.toSet()

    private fun file(key: String) = File(dir, key)

    /** Ways to say [key], best first; each points a player at its sound. */
    fun sources(key: String): List<(MediaPlayer) -> Unit> = buildList {
        if (key in own) add { mp -> mp.setDataSource(file(key).absolutePath) }
        if (builtIn(key)) add { mp ->
            app.assets.openFd("$ASSETS/$key.ogg").use { mp.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
        }
    }

    private val inside: Set<String> by lazy {
        try { app.assets.list(ASSETS).orEmpty().map { it.substringBeforeLast('.') }.toSet() } catch (_: Exception) { emptySet() }
    }

    fun builtIn(key: String) = key in inside

    /**
     * Copies a picked file for [key]. Refused when it is over 5 MB, longer than [MAX_MS] or not a
     * sound this head unit can play. Call off the main thread. Returns what is wrong, or null.
     */
    fun import(uri: Uri, key: String): String? {
        val tmp = File(app.filesDir, "voice.tmp")
        try {
            dir.mkdirs()
            var total = 0L
            app.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) return "too big (max 5 MB)"
                        out.write(buf, 0, n)
                    }
                    out.fd.sync()       // or a power cut could leave an empty file under the right name
                }
            } ?: return "could not be read"
            if (total == 0L) return "empty"
            val ms = lengthMs(tmp) ?: return "not a sound this head unit can play"
            if (ms > MAX_MS) return "too long (max ${MAX_MS / 1000} s)"
            if (!tmp.renameTo(file(key))) return "could not be saved"
            own = own + key
            return null
        } catch (_: Exception) {
            return "could not be read"
        } finally {
            tmp.delete()
        }
    }

    private fun lengthMs(f: File): Long? {
        val mp = MediaPlayer()
        return try {
            mp.setDataSource(f.absolutePath)
            mp.prepare()
            mp.duration.toLong()
        } catch (_: Exception) {
            null
        } finally {
            mp.release()
        }
    }

    fun remove(key: String) {
        file(key).delete()
        own = own - key
    }

    companion object {
        const val ASSETS = "voice"
        /** The longest built-in sentence takes 6 s. */
        const val MAX_MS = 12_000L
        private const val MAX_BYTES = 5L * 1024 * 1024
    }
}
