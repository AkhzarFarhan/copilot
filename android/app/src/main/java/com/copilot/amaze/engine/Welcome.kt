package com.copilot.amaze.engine

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.copilot.amaze.audio.AlertPlayer
import java.io.File
import java.io.FileOutputStream

/**
 * Welcome sound at key-on (ACC, the first key position).
 *
 * The chosen audio file is copied into the app's own storage, so it keeps
 * working after reboots and needs no storage permission.
 *
 * Key-on is recognised three ways, whichever comes first:
 *  - the head unit booted (cold start at ACC),
 *  - the head unit's screen came on after being off for 2 minutes (units that sleep at ACC off),
 *  - the ESP32 connected and reports less than 90 s of uptime (it is powered by the head
 *    unit's USB port, so its clock restarts at every ACC on).
 * It plays at most once every 5 minutes.
 */
class Welcome(private val app: Context, private val prefs: Prefs, private val player: AlertPlayer) {
    val file: File get() = File(app.filesDir, "welcome_sound")

    val hasFile: Boolean get() = file.exists() && file.length() > 0

    val name: String? get() = if (hasFile) prefs.getString("welcome_name") else null

    var enabled: Boolean
        get() = prefs.getLong("welcome_on") != 0L
        set(v) = prefs.putLong("welcome_on", if (v) 1 else 0)

    private var playedAt = Long.MIN_VALUE / 2

    fun onKeyOn() {
        if (!enabled || !hasFile) return
        val mono = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        val last = prefs.getLong("welcome_last") ?: 0L
        // The second check is for a restarted app; the first also holds when the head unit's clock is set meanwhile.
        if (mono - playedAt < AGAIN_MS || now - last in 0 until AGAIN_MS) return
        playedAt = mono
        prefs.putLong("welcome_last", now)
        player.playFile(file, MAX_MS)
    }

    fun test() {
        if (hasFile) player.playFile(file, MAX_MS)
    }

    /** Copies the picked file (max 20 MB). Runs on the caller's thread: call off the main thread. */
    fun import(uri: Uri, displayName: String?): Boolean = try {
        val tmp = File(app.filesDir, "welcome_sound.tmp")
        var total = 0L
        app.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > 20L * 1024 * 1024) throw IllegalStateException("too big")
                    out.write(buf, 0, n)
                }
                out.fd.sync()       // or a power cut could leave an empty file under the right name
            }
        } ?: throw IllegalStateException("no stream")
        if (total == 0L || !tmp.renameTo(file)) throw IllegalStateException("empty")
        prefs.putString("welcome_name", displayName ?: "Welcome sound")
        enabled = true
        true
    } catch (_: Exception) {
        File(app.filesDir, "welcome_sound.tmp").delete()
        false
    }

    fun remove() {
        file.delete()
        prefs.putString("welcome_name", null)
        enabled = false
    }

    companion object {
        /** Long files are cut after 20 s. */
        const val MAX_MS = 20_000L
        private const val AGAIN_MS = 5 * 60_000L
    }
}
