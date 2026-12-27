package com.copilot.amaze.core

/** The disk settings of a folder, for the diagnostic report. Pure. */
object MountInfo {
    /**
     * One line about the disk that holds [path], from the text of `/proc/mounts`; null if unknown.
     * With `noauto_da_alloc` or `data=writeback`, a save that isn't forced can come back empty
     * after a power cut.
     */
    fun describe(mounts: String, path: String): String? {
        val m = mounts.lineSequence().map { it.split(' ') }.filter { it.size >= 4 }
            .filter { path == it[1] || path.startsWith(it[1].trimEnd('/') + "/") }
            .maxByOrNull { it[1].length } ?: return null
        val risky = m[3].split(',').any { it == "noauto_da_alloc" || it == "data=writeback" }
        return "${m[1]} is ${m[2]} (${m[3]})" + if (risky) ", unforced saves can come back empty" else ""
    }
}
