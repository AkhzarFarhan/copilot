package com.copilot.amaze.log

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Drive logs (plan 8.1): one `.jsonl` file per ESP32 session in the app's
 * external files folder (no storage permission needed).
 *
 * Any thread may [append] a line (lines are copied into pooled 16 KB chunks
 * under a short lock, so lines never interleave). Only the "log-write" thread
 * touches the file: it opens it on the first chunk, writes, and closes it when
 * asked. If the writer falls behind, whole chunks are dropped and counted;
 * appending never blocks.
 */
class SessionLogger(context: Context, @Volatile var capMb: Int, private val clock: () -> Long) {
    val dir: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }

    private class Msg(val buf: ByteArray?, val len: Int, val close: Boolean = false, val deleteAll: Boolean = false)

    private val queue = ArrayBlockingQueue<Msg>(40)
    private val pool = ArrayDeque<ByteArray>()
    private val lock = Any()
    private var chunk: ByteArray? = null
    private var used = 0
    private var lastFlush = 0L

    @Volatile var dropped = 0L
        private set
    @Volatile var fileOpen = false
        private set
    @Volatile var currentName: String? = null
        private set

    private val writer = Thread({ loop() }, "log-write").apply { isDaemon = true; start() }

    fun append(src: ByteArray, off: Int, len: Int, now: Long) {
        synchronized(lock) {
            if (len + 1 > CHUNK) return
            var c = chunk
            if (c == null || used + len + 1 > CHUNK) {
                flushLocked()
                c = takeChunk()
                chunk = c
            }
            System.arraycopy(src, off, c, used, len)
            used += len
            c[used++] = '\n'.code.toByte()
            if (now - lastFlush >= 2_000) {
                flushLocked()
                lastFlush = now
            }
        }
    }

    fun appendLine(line: String, now: Long) {
        val b = line.toByteArray(Charsets.UTF_8)
        append(b, 0, b.size, now)
    }

    /** Write what is buffered and close the file (the next line opens a new one). */
    fun close() {
        synchronized(lock) { flushLocked() }
        queue.offer(Msg(null, 0, close = true))
    }

    fun deleteAll() {
        synchronized(lock) {
            chunk = null
            used = 0
        }
        queue.offer(Msg(null, 0, close = true, deleteAll = true))
    }

    fun totalBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    fun files(): List<File> = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()

    private fun takeChunk(): ByteArray = pool.removeFirstOrNull() ?: ByteArray(CHUNK)

    private fun flushLocked() {
        val c = chunk ?: return
        if (used == 0) return
        if (queue.offer(Msg(c, used))) {
            chunk = null
        } else {
            dropped++
        }
        used = 0
    }

    private fun loop() {
        var out: BufferedOutputStream? = null
        while (true) {
            val m = try { queue.poll(2, TimeUnit.SECONDS) } catch (_: InterruptedException) { return }
            if (m == null) {
                try { out?.flush() } catch (_: Exception) { }
                continue
            }
            if (m.close) {
                try { out?.close() } catch (_: Exception) { }
                // The oldest files are deleted first, so a wrong head-unit clock must not make a new one look old.
                if (out != null) currentName?.let { File(dir, it).setLastModified(clock()) }
                out = null
                fileOpen = false
                currentName = null
                if (m.deleteAll) dir.listFiles()?.forEach { it.delete() }
                prune()
                continue
            }
            val buf = m.buf ?: continue
            try {
                if (out == null) {
                    val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(clock())) + ".jsonl"
                    out = BufferedOutputStream(FileOutputStream(File(dir, name), true), 64 * 1024)
                    currentName = name
                    fileOpen = true
                }
                out.write(buf, 0, m.len)
            } catch (_: Exception) {
                dropped++
            }
            synchronized(lock) { if (pool.size < 4) pool.addLast(buf) }
        }
    }

    private fun prune() {
        val cap = capMb.toLong() * 1024 * 1024
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= cap) break
            total -= f.length()
            f.delete()
        }
    }

    private companion object {
        const val CHUNK = 16 * 1024
    }
}
