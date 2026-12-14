package com.copilot.amaze.core

import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Every step, for the diagnostic report: USB, raw lines, commands, the ESP32's
 * own TRC lines, lifecycle, Car Link. Unlike [Console] (problems in plain
 * words) this is a time-ordered record of what happened, meant to be read when
 * something doesn't work.
 *
 * Process-wide and thread-safe. Keeps the newest [cap] entries in memory and,
 * once [init] has a folder, appends them to `trace.log` there (flushed every
 * 2 s, rotated to `trace.1.log` at [rotateBytes]).
 */
class Trace(private val cap: Int = 5000, private val rotateBytes: Long = 2L * 1024 * 1024, private val clock: () -> Long = System::currentTimeMillis) {

    data class Entry(val seq: Long, val wallMs: Long, val cat: String, val text: String)

    private val ring = ArrayDeque<Entry>()
    private var seq = 0L
    private val pending = StringBuilder()
    @Volatile private var dir: File? = null
    private var writer: java.util.concurrent.ScheduledExecutorService? = null

    /** Bumps on every entry; screens and savers compare it cheaply. */
    @Volatile var version = 0L
        private set

    fun add(cat: String, text: String) {
        val e: Entry
        synchronized(this) {
            e = Entry(++seq, clock(), cat, clean(text))
            ring.addLast(e)
            while (ring.size > cap) ring.removeFirst()
            if (dir != null) pending.append(line(e, fileFormat)).append('\n')
            version++
        }
    }

    @Synchronized fun entries(): List<Entry> = ring.toList()

    @Synchronized fun last(n: Int): List<Entry> = if (ring.size <= n) ring.toList() else ring.toList().takeLast(n)

    @Synchronized fun size(): Int = ring.size

    @Synchronized fun clear() {
        ring.clear()
        version++
        dir?.let { d ->
            pending.setLength(0)
            File(d, FILE).delete()
            File(d, OLD_FILE).delete()
        }
    }

    /** Starts writing to [folder]/trace.log. Safe to call again (no-op). */
    fun init(folder: File) {
        synchronized(this) {
            if (dir != null) return
            folder.mkdirs()
            dir = folder
            ring.forEach { pending.append(line(it, fileFormat)).append('\n') }
            writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "trace-writer").apply { isDaemon = true } }
                .also { it.scheduleWithFixedDelay({ flush() }, 2, 2, TimeUnit.SECONDS) }
        }
    }

    /** Writes what is pending now (also called before a report is saved). */
    fun flush() {
        val d: File
        val text: String
        synchronized(this) {
            d = dir ?: return
            if (pending.isEmpty()) return
            text = pending.toString()
            pending.setLength(0)
        }
        try {
            val f = File(d, FILE)
            if (f.length() > rotateBytes) {
                val old = File(d, OLD_FILE)
                old.delete()
                f.renameTo(old)
            }
            FileOutputStream(File(d, FILE), true).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        } catch (_: Exception) {
        }
    }

    /** The whole saved trace (older file first), for "Save full log". */
    fun fileText(): String {
        flush()
        val d = dir ?: return render(entries())
        return listOf(File(d, OLD_FILE), File(d, FILE)).filter { it.exists() }.joinToString("") {
            try { it.readText() } catch (_: Exception) { "" }
        }
    }

    private val fileFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    companion object {
        const val FILE = "trace.log"
        const val OLD_FILE = "trace.1.log"

        /** The app's one trace. */
        val app = Trace()

        fun log(cat: String, text: String) = app.add(cat, text)

        /** One line per entry: `HH:mm:ss.SSS CAT   text`. */
        fun render(entries: List<Entry>, zone: TimeZone = TimeZone.getDefault()): String {
            val f = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply { timeZone = zone }
            val sb = StringBuilder()
            for (e in entries) sb.append(line(e, f)).append('\n')
            return sb.toString()
        }

        private fun line(e: Entry, f: SimpleDateFormat): String =
            synchronized(f) { f.format(Date(e.wallMs)) } + " " + e.cat.padEnd(8) + " " + e.text

        /** No raw control characters in the log: CR/LF/TAB shown as `\r` `\n` `\t`, others as `\xNN`. Long text cut at 600. */
        fun clean(s: String): String {
            val t = if (s.length > 600) s.take(600) + "…(${s.length})" else s
            if (t.none { it < ' ' || it == '\u007f' }) return t
            val sb = StringBuilder(t.length + 8)
            for (c in t) when {
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' || c == '\u007f' -> sb.append("\\x").append(String.format(Locale.US, "%02X", c.code))
                else -> sb.append(c)
            }
            return sb.toString()
        }

        /** Hex dump of the first [max] bytes: `7B 22 6B …`. */
        fun hex(buf: ByteArray, len: Int, max: Int = 32): String =
            (0 until minOf(len, max)).joinToString(" ") { String.format(Locale.US, "%02X", buf[it]) } + if (len > max) " …($len)" else ""
    }
}
