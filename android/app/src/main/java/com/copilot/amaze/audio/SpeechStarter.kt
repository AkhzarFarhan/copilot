package com.copilot.amaze.audio

/**
 * Gets text-to-speech going (claude_plan.md, 0.8). On some head units Android's default engine never
 * answers, and an engine that was installed later is not the default at all until someone picks it.
 * So the default gets [PATIENCE_MS] to answer, then Google's engine is asked for by name, then any
 * other that is installed. After that speech counts as not working, and [problem] says why. An
 * answer that comes even later still turns it on.
 *
 * Knows nothing of Android, so it can be tested. Not thread-safe: call it, and answer it, on one thread.
 */
class SpeechStarter<T : Any>(
    /** Starts an engine by name (null: Android's default). Its answer, null if all is well, comes after this returned: soon, late or never. */
    private val open: (name: String?, answer: (problem: String?) -> Unit) -> T,
    private val close: (T) -> Unit,
    /** The names of the installed engines. */
    private val installed: () -> List<String>,
    private val later: (ms: Long, action: () -> Unit) -> Unit,
    /** [ready], [engine] or [problem] changed. */
    private val changed: () -> Unit
) {
    private inner class Try(val name: String?) {
        lateinit var handle: T
        var answered = false
        var problem = "no answer"
    }

    /** The engine to speak with, once [ready]. */
    var engine: T? = null
        private set

    /** Its name; null for Android's default. */
    var name: String? = null
        private set

    /** Null while starting. */
    var ready: Boolean? = null
        private set

    /** Why there is no speech, by engine. */
    var problem: String? = null
        private set

    private var round = 0
    private val tries = ArrayList<Try>()
    private val next = ArrayDeque<String?>()

    /** Starts, or starts all over. */
    fun start() {
        stop()
        ready = null
        problem = null
        next.add(null)
        next.addAll(installed().sortedByDescending { it == GOOGLE }.take(MAX_ENGINES))
        changed()
        tryNext()
    }

    fun stop() {
        round++
        tries.forEach { close(it.handle) }
        tries.clear()
        next.clear()
        engine = null
        name = null
        if (ready == true) ready = null
    }

    private fun tryNext() {
        if (next.isEmpty()) {
            ready = false
            problem = if (tries.size == 1 && installed().isEmpty()) "no speech engine is installed"
                else tries.joinToString(", ") { "${it.name ?: "default voice"}: ${it.problem}" }
            changed()
            return
        }
        val r = round
        val t = Try(next.removeFirst())
        tries += t
        t.handle = open(t.name) { p -> if (r == round && !t.answered) answered(t, p) }
        later(PATIENCE_MS) { if (r == round && ready == null && !t.answered) tryNext() }
    }

    private fun answered(t: Try, problem: String?) {
        t.answered = true
        if (problem != null) {
            t.problem = problem
            // An older one that fails late changes nothing: its successor is already being asked.
            if (ready == null && t === tries.last()) tryNext()
            return
        }
        if (ready == true) return
        tries.filter { it !== t }.forEach { close(it.handle) }
        tries.retainAll { it === t }
        engine = t.handle
        name = t.name
        ready = true
        this.problem = null
        changed()
    }

    companion object {
        const val PATIENCE_MS = 5_000L
        const val GOOGLE = "com.google.android.tts"
        private const val MAX_ENGINES = 4
    }
}
