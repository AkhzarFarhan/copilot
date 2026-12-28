package com.copilot.amaze.core

/** Voice level setting (plan 7.4). */
enum class Voice(val key: String) {
    SAFETY("safety"), DRIVING("driving"), ALL("all");

    companion object {
        fun of(key: String?) = values().firstOrNull { it.key == key } ?: DRIVING
    }
}

/** What to do with one event. Pure; no Android. */
data class AlertDecision(
    val banner: Boolean,
    val sound: Boolean,
    val chime: String?,
    val speech: String?,
    /** P1: interrupt whatever is playing. */
    val preempt: Boolean
)

object AlertPolicy {
    val SILENT = AlertDecision(banner = false, sound = false, chime = null, speech = null, preempt = false)

    /** [text] is the event message, or the app's own phrase (DTC_PENDING, road warnings). */
    fun decide(e: AlertEvent, voice: Voice, text: String?): AlertDecision {
        if (!e.audio) return SILENT
        if (e.id == "REDLINE_BEEP") {
            return AlertDecision(banner = false, sound = true, chime = e.chime ?: "redline_beep", speech = null, preempt = false)
        }
        val sound = when (e.prio) {
            1 -> true
            2 -> voice != Voice.SAFETY
            else -> voice == Voice.ALL
        }
        val chime = e.chime ?: if (e.prio == 1) "alert_urgent" else null
        return AlertDecision(
            banner = !text.isNullOrBlank(),
            sound = sound,
            chime = if (sound) chime else null,
            speech = if (sound) text?.takeIf { it.isNotBlank() } else null,
            preempt = e.prio == 1
        )
    }

    /** "Mute 5 min" on the pill silences warnings and tips, never a P1 safety alert. */
    fun muted(prio: Int, now: Long, muteUntil: Long): Boolean = prio != 1 && now < muteUntil

    /** Spoken/banner text for an event. */
    fun text(e: AlertEvent, dtcPhrase: (String) -> String): String? {
        if (e.id == "DTC_PENDING") {
            val codes = e.extras?.optJSONArray("codes").strings()
            if (codes.isNotEmpty()) {
                return "New engine code " + codes.joinToString(". ") { "$it, ${dtcPhrase(it).lowercaseFirst()}" } + "."
            }
        }
        return e.msg
    }

    private fun String.lowercaseFirst() =
        if (length > 1 && this[0].isUpperCase() && !this[1].isUpperCase()) this[0].lowercaseChar() + substring(1) else this
}

/** Ignores the same event ID repeated within a short window (sound only). */
class Debouncer {
    private val last = HashMap<String, Long>()

    fun allow(id: String, prio: Int, now: Long): Boolean {
        val window = if (prio == 1) 4_000L else 10_000L
        val prev = last[id]
        if (prev != null && now - prev < window) return false
        last[id] = now
        return true
    }
}

/** Holds the one banner on screen; a higher or equal priority replaces it. */
class BannerSlot {
    var current: Banner? = null
        private set

    fun offer(prio: Int, text: String, id: String, now: Long) {
        val cur = active(now)
        if (cur != null && prio > cur.prio) return
        val life = if (prio == 1) 15_000L else 6_000L
        current = Banner(prio, text, id, now, now + life)
    }

    fun active(now: Long): Banner? {
        val b = current ?: return null
        if (now >= b.untilMs) {
            current = null
            return null
        }
        return b
    }

    fun dismiss() {
        current = null
    }
}
