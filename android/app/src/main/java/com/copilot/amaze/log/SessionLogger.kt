package com.copilot.amaze.log

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Raw session log, one .jsonl file per drive.
 *
 * Threading: lines are packed into 16 KB chunks under [bufferLock] (read thread,
 * plus the service worker for markers and the idle close). Every file operation
 * (open, write, close, prune, delete) runs only on the single "log-write" thread,
 * in queue order. So a drive's last lines are always written before its file is
 * closed, and the next drive's lines always start a new file.
 */
class SessionLogger(
    context: Context,
    private val capBytes: () -> Long = { DEFAULT_CAP_BYTES }
) {
    private val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }

    private sealed class Msg {
        class Data(val bytes: ByteArray) : Msg()
        object Close : Msg()
        object DeleteAll : Msg()
    }

    private val queue = LinkedBlockingQueue<Msg>()
    private val queuedData = AtomicInteger(0)
    private val pending = ConcurrentLinkedQueue<ByteArray>()
    private val bufferLock = Any()

    @Volatile var droppedChunks: Long = 0
        private set

    // Guarded by bufferLock.
    private val current = ByteArray(CHUNK)
    private var currentLength = 0
    private var lastLineMs: Long = 0
    private var fileOpen = false

    // Owned by the log-write thread only.
    private var out: BufferedOutputStream? = null

    private var writer: Thread? = null
    @Volatile private var running = false

    @Volatile var mode: String = "full"

    fun start() {
        if (running && writer?.isAlive == true) return
        running = true
        writer = Thread({
            while (running || queue.isNotEmpty()) {
                val msg = try {
                    queue.poll(500, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                } ?: continue
                when (msg) {
                    is Msg.Data -> { queuedData.decrementAndGet(); writeChunk(msg.bytes) }
                    Msg.Close -> closeFileAndPrune()
                    Msg.DeleteAll -> {
                        closeFileAndPrune()
                        dir.listFiles()?.forEach { runCatching { it.delete() } }
                    }
                }
            }
            closeFileAndPrune()
        }, "log-write").apply { isDaemon = true; start() }
    }

    fun stop() {
        synchronized(bufferLock) {
            drainPendingLocked()
            flushLocked()
            if (fileOpen) { queue.offer(Msg.Close); fileOpen = false }
        }
        running = false
        runCatching { writer?.join(2000L) }
    }

    /** Called from the USB read thread for every line. */
    fun writeLine(bytes: ByteArray, offset: Int, length: Int, nowMs: Long) {
        if (mode == "off") return
        synchronized(bufferLock) {
            lastLineMs = nowMs
            fileOpen = true
            drainPendingLocked()
            if (length + 1 >= current.size) {
                flushLocked()
                val big = ByteArray(length + 1)
                System.arraycopy(bytes, offset, big, 0, length)
                big[length] = '\n'.code.toByte()
                offer(big)
                return
            }
            if (currentLength + length + 1 > current.size) flushLocked()
            System.arraycopy(bytes, offset, current, currentLength, length)
            currentLength += length
            current[currentLength++] = '\n'.code.toByte()
        }
    }

    /** GPS rows and other app-side lines; they go in with the next ESP32 line. */
    fun enqueueMarker(line: ByteArray) {
        pending.add(line.copyOf())
    }

    /** Called by the service worker every couple of seconds. */
    fun closeIfIdle(nowMs: Long) {
        synchronized(bufferLock) {
            if (!fileOpen) return
            if (nowMs - lastLineMs > IDLE_CLOSE_MS) {
                drainPendingLocked()
                flushLocked()
                queue.offer(Msg.Close)
                fileOpen = false
            } else if (currentLength > 0 && nowMs - lastLineMs > 2_000L) {
                // Lines paused: write what we have so a power cut loses little.
                flushLocked()
            }
        }
    }

    fun totalBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    fun deleteAll() {
        synchronized(bufferLock) {
            pending.clear()
            currentLength = 0
            fileOpen = false
            queue.offer(Msg.DeleteAll)
        }
    }

    private fun drainPendingLocked() {
        while (true) {
            val line = pending.poll() ?: break
            if (line.size >= current.size) { flushLocked(); offer(line); continue }
            if (currentLength + line.size > current.size) flushLocked()
            System.arraycopy(line, 0, current, currentLength, line.size)
            currentLength += line.size
        }
    }

    private fun flushLocked() {
        if (currentLength == 0) return
        offer(current.copyOf(currentLength))
        currentLength = 0
    }

    private fun offer(chunk: ByteArray) {
        if (queuedData.get() >= MAX_QUEUED_CHUNKS) {
            droppedChunks++
            return
        }
        queuedData.incrementAndGet()
        queue.offer(Msg.Data(chunk))
    }

    private fun writeChunk(chunk: ByteArray) {
        val stream = out ?: openFile() ?: return
        runCatching {
            stream.write(chunk)
            stream.flush()
        }
    }

    private fun openFile(): BufferedOutputStream? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        var candidate = File(dir, "$stamp.jsonl")
        var n = 1
        while (candidate.exists()) candidate = File(dir, "${stamp}_${n++}.jsonl")
        val stream = runCatching { BufferedOutputStream(FileOutputStream(candidate, true), 65536) }.getOrNull()
        out = stream
        return stream
    }

    private fun closeFileAndPrune() {
        val stream = out ?: return
        runCatching { stream.flush(); stream.close() }
        out = null
        prune()
    }

    private fun prune() {
        val cap = capBytes().coerceAtLeast(MIN_CAP_BYTES)
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (candidate in files) {
            if (total <= cap) break
            total -= candidate.length()
            runCatching { candidate.delete() }
        }
    }

    companion object {
        private const val CHUNK = 16384
        private const val MAX_QUEUED_CHUNKS = 32
        private const val IDLE_CLOSE_MS = 30_000L
        const val DEFAULT_CAP_BYTES = 1024L * 1024L * 1024L
        private const val MIN_CAP_BYTES = 16L * 1024L * 1024L
    }
}
