package com.copilot.amaze.log

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue

class SessionLogger(context: Context) {
    private val dir = File(context.getExternalFilesDir(null), "logs").apply { mkdirs() }
    private val queue = ArrayBlockingQueue<ByteArray>(32)
    private val pending = ConcurrentLinkedQueue<ByteArray>()
    private val pool = ArrayDeque<ByteArray>()

    @Volatile var droppedChunks: Long = 0
        private set

    private var current: ByteArray = ByteArray(16384)
    private var currentLength = 0
    private var out: BufferedOutputStream? = null
    private var file: File? = null
    private var lastLineMs: Long = 0
    private var writer: Thread? = null
    @Volatile private var running = false

    var mode: String = "full"

    fun start() {
        if (running && writer?.isAlive == true) return
        running = true
        writer = Thread({
            while (running || queue.isNotEmpty()) {
                val chunk = try {
                    queue.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                } ?: continue
                writeChunk(chunk)
                synchronized(pool) { if (pool.size < 8) pool.addLast(chunk) }
            }
        }, "log-write").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        flushCurrent()
        writer?.interrupt()
        closeFileAndPrune()
    }

    /** Called only from the read thread, so current-chunk state needs no lock. */
    fun writeLine(bytes: ByteArray, offset: Int, length: Int, nowMs: Long) {
        if (mode == "off") return
        lastLineMs = nowMs
        drainPending()
        if (out == null) openFile()
        if (length + 1 >= current.size) {
            flushCurrent()
            openFileIfNeeded()
            offer(current.copyOf(length + 1).also { System.arraycopy(bytes, offset, it, 0, length); it[length] = '\n'.code.toByte() })
            return
        }
        if (currentLength + length + 1 > current.size) flushCurrent()
        System.arraycopy(bytes, offset, current, currentLength, length)
        currentLength += length
        current[currentLength++] = '\n'.code.toByte()
        if (currentLength == current.size) flushCurrent()
    }

    fun enqueueMarker(line: ByteArray) {
        pending.add(line.copyOf())
    }

    fun closeIfIdle(nowMs: Long) {
        if (out != null && nowMs - lastLineMs > 30_000L) {
            flushCurrent()
            closeFileAndPrune()
        }
    }

    fun totalBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    fun deleteAll() {
        flushCurrent()
        closeFileAndPrune(deleteCurrent = true)
        dir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    private fun drainPending() {
        while (true) {
            val line = pending.poll() ?: break
            if (out == null) openFile()
            if (currentLength + line.size > current.size) flushCurrent()
            System.arraycopy(line, 0, current, currentLength, line.size)
            currentLength += line.size
            if (currentLength == current.size) flushCurrent()
        }
    }

    private fun openFile() {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val candidate = File(dir, "$stamp.jsonl")
        file = candidate
        out = BufferedOutputStream(FileOutputStream(candidate, true), 65536)
    }

    private fun openFileIfNeeded() { if (out == null) openFile() }

    private fun flushCurrent() {
        if (currentLength == 0) return
        val chunk = synchronized(pool) { pool.removeFirstOrNull() } ?: ByteArray(current.size)
        System.arraycopy(current, 0, chunk, 0, currentLength)
        val exact = chunk.copyOf(currentLength)
        offer(exact)
        synchronized(pool) { if (pool.size < 8) pool.addLast(current) }
        currentLength = 0
        current = synchronized(pool) { pool.removeFirstOrNull() } ?: ByteArray(16384)
    }

    private fun offer(chunk: ByteArray) {
        if (!queue.offer(chunk)) droppedChunks++
    }

    private fun writeChunk(chunk: ByteArray) {
        val stream = out ?: openFile().let { out }
        runCatching {
            stream?.write(chunk)
            stream?.flush()
        }
    }

    private fun closeFileAndPrune(deleteCurrent: Boolean = false) {
        runCatching { out?.flush(); out?.close() }
        out = null
        val currentFile = file
        if (deleteCurrent) currentFile?.delete()
        file = null
        prune()
    }

    private fun prune() {
        val capBytes = 1024L * 1024L * 1024L
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (candidate in files) {
            if (total <= capBytes) break
            total -= candidate.length()
            runCatching { candidate.delete() }
        }
    }
}
