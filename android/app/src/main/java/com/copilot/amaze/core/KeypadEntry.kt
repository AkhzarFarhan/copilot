package com.copilot.amaze.core

/**
 * What the number keypad holds. A pre-filled value is only a suggestion: the
 * first digit (or the point) replaces it, and backspace edits it in place.
 */
class KeypadEntry(initial: Double?) {
    var text: String = initial?.let { Commands.plain(it) } ?: ""
        private set

    /** True while [text] is still the pre-filled value. */
    var fresh: Boolean = initial != null
        private set

    val value: Double? get() = text.toDoubleOrNull()

    /** A quick value replaces what is there; the next digit starts a new number. */
    fun set(v: Double) {
        text = Commands.plain(v)
        fresh = true
    }

    fun press(key: String) {
        if (key.isEmpty()) return
        if (key == BACKSPACE) {
            text = text.dropLast(1)
        } else {
            if (fresh) text = ""
            when {
                key != "." -> if (text.length < MAX_LENGTH) text += key
                !text.contains('.') -> text = if (text.isEmpty()) "0." else "$text."
            }
        }
        fresh = false
    }

    companion object {
        /** The key's name only: the app draws it as an icon. */
        const val BACKSPACE = "BACKSPACE"
        private const val MAX_LENGTH = 9
    }
}
