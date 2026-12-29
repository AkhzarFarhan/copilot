package com.copilot.amaze.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Small files that survive a power cut, which a head unit can suffer at any moment.
 *
 * Writing a temporary file and renaming it is not enough: a disk may store the rename before
 * the data, and after a cut the file has the right name and nothing in it. So [write] forces
 * the data to the disk first and keeps the previous good copy as `<name>.bak`, and [read] uses
 * that copy when the file is missing, empty or damaged.
 */
object SafeFile {
    /** The points where a power cut can interrupt [write], in order (tests stop at each one). */
    enum class Step { WRITTEN, FORCED, BACKED_UP, RENAMED }

    fun interface Check { fun ok(bytes: ByteArray): Boolean }

    /** For any content. */
    val ANY = Check { it.isNotEmpty() }

    /** A save that a power cut spoiled is empty, or has zero bytes where the text should be. */
    val TEXT = Check { it.isNotEmpty() && it.none { b -> b == ZERO } }

    val JSON = Check { TEXT.ok(it) && isJson(String(it, Charsets.UTF_8)) }

    /** Told when a file had to be replaced by its previous copy, or could not be ([recovered] false). */
    @Volatile var onDamage: (name: String, recovered: Boolean) -> Unit = { _, _ -> }

    /** Whether this disk lets the app force a rename too (for the diagnostic report); null before the first save. */
    @Volatile var renamesForced: Boolean? = null
        private set

    /** Replaces [f]. False (and the old content stays) if the disk refused. */
    fun write(f: File, bytes: ByteArray, check: Check = TEXT, step: (Step) -> Unit = {}): Boolean = guarded(f) {
        val tmp = File(f.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            step(Step.WRITTEN)
            out.fd.sync()
        }
        step(Step.FORCED)
        // A damaged file never replaces the good copy.
        if (load(f)?.let { check.ok(it) } == true) {
            rename(f, bak(f))
            step(Step.BACKED_UP)
        }
        rename(tmp, f)
        step(Step.RENAMED)
        forceRenames(f)
    }

    /** An empty text is saved as one line break, so that "nothing" is not mistaken for a spoiled save. */
    fun writeText(f: File, text: String, check: Check = TEXT, step: (Step) -> Unit = {}): Boolean =
        write(f, text.ifEmpty { "\n" }.toByteArray(Charsets.UTF_8), check, step)

    /** The content of [f] or of its previous copy; null when there is neither. */
    fun read(f: File, check: Check = TEXT): ByteArray? {
        val main = load(f)
        if (main != null && check.ok(main)) return main
        val old = load(bak(f))?.takeIf { check.ok(it) }
        // Older versions left files empty on purpose, so an empty text alone is no damage.
        if (old != null || (main != null && (main.isNotEmpty() || check === JSON))) report(f, old != null)
        return old ?: main?.takeIf { check === TEXT }?.withoutZeros()
    }

    fun readText(f: File, check: Check = TEXT): String? = read(f, check)?.toString(Charsets.UTF_8)

    /** Adds one line, forced to the disk. A last line that a power cut tore is closed first. */
    fun append(f: File, line: String): Boolean = guarded(f) {
        val created = !f.exists()
        RandomAccessFile(f, "rw").use { raf ->
            val end = raf.length()
            var torn = false
            if (end > 0) {
                raf.seek(end - 1)
                torn = raf.read() != '\n'.code
            }
            raf.seek(end)
            raf.write(((if (torn) "\n" else "") + line + "\n").toByteArray(Charsets.UTF_8))
            raf.fd.sync()
        }
        if (created) forceRenames(f)
    }

    /**
     * The lines of a file that grows by [append]. Everything readable in it counts, since only
     * its last line can be torn; the previous copy is used when nothing is left of it.
     */
    fun lines(f: File): List<String> {
        val main = load(f)?.withoutZeros()
        val bytes = main ?: load(bak(f))?.withoutZeros()?.also { report(f, true) } ?: return emptyList()
        return bytes.toString(Charsets.UTF_8).lines().filter { it.isNotBlank() }
    }

    // ----------------------------------------------------------------

    private const val ZERO: Byte = 0

    private fun bak(f: File) = File(f.path + ".bak")

    private fun load(f: File): ByteArray? = try { if (f.exists()) f.readBytes() else null } catch (_: IOException) { null }

    private fun ByteArray.withoutZeros(): ByteArray? = filter { it != ZERO }.toByteArray().takeIf { it.isNotEmpty() }

    private fun rename(from: File, to: File) {
        if (!from.renameTo(to)) throw IOException("could not rename ${from.name} to ${to.name}")
    }

    /** Without this the rename itself could still be waiting in memory when the power goes. */
    private fun forceRenames(f: File) {
        val dir = f.absoluteFile.parentFile ?: return
        renamesForced = try {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
            true
        } catch (_: IOException) {
            forceDirAndroid(dir)
        }
    }

    private fun forceDirAndroid(dir: File): Boolean = if (!dir.isDirectory) {
        false
    } else try {
        val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
        try {
            android.system.Os.fsync(fd)
            true
        } finally {
            try { android.system.Os.close(fd) } catch (_: Throwable) { }
        }
    } catch (_: Throwable) {
        false
    }

    private inline fun guarded(f: File, save: () -> Unit): Boolean = try {
        save()
        true
    } catch (e: IOException) {
        Trace.log("FILE", "saving ${f.name} failed: ${e.javaClass.simpleName}: ${e.message?.take(160)}")
        false
    }

    private fun report(f: File, recovered: Boolean) {
        Trace.log("FILE", "${f.name} was damaged; " + if (recovered) "using its previous copy" else "no previous copy")
        onDamage(f.name, recovered)
    }

    private fun isJson(text: String): Boolean = try {
        if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
        true
    } catch (_: org.json.JSONException) {
        false
    }
}
