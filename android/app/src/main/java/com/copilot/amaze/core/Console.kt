package com.copilot.amaze.core

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One console line: a connection problem (or its recovery) in plain words.
 * [lvl] is `E` error, `W` warning or `I` info. [src] says which link it is about:
 * `USB` (head unit ↔ ESP32), `ESP32` (the board itself), `OBD` (ESP32 ↔ scanner ↔ car),
 * `APP` (the head-unit app). ESP32 entries keep the ESP32's own boot number and
 * entry number ([espBoot], [espN]) so a replayed entry is recognised.
 */
data class ConsoleEntry(
    val seq: Long,
    val wallMs: Long,
    val lvl: Char,
    val src: String,
    val code: String,
    val msg: String,
    val hint: String? = null,
    val detail: String? = null,
    val espBoot: Long? = null,
    val espN: Long? = null,
    /** ESP32 entries: ms after that ESP32 boot when it happened. */
    val espT: Long? = null,
    /** Same problem again within 10 minutes: counted, not repeated. */
    val count: Int = 1,
    val lastWallMs: Long = wallMs
) {
    val isProblem: Boolean get() = lvl == 'E' || lvl == 'W'

    fun toJson(): JSONObject = JSONObject()
        .put("seq", seq).put("wall", wallMs).put("lvl", lvl.toString()).put("src", src).put("code", code).put("msg", msg)
        .put("hint", hint ?: JSONObject.NULL).put("detail", detail ?: JSONObject.NULL)
        .put("espBoot", espBoot ?: JSONObject.NULL).put("espN", espN ?: JSONObject.NULL).put("espT", espT ?: JSONObject.NULL)
        .put("count", count).put("lastWall", lastWallMs)

    companion object {
        fun fromJson(o: JSONObject): ConsoleEntry? {
            val code = o.str("code") ?: return null
            val wall = o.long("wall") ?: return null
            return ConsoleEntry(
                seq = o.long("seq") ?: 0, wallMs = wall, lvl = (o.str("lvl") ?: "I")[0], src = o.str("src") ?: "APP",
                code = code, msg = o.str("msg") ?: code, hint = o.str("hint"), detail = o.str("detail"),
                espBoot = o.long("espBoot"), espN = o.long("espN"), espT = o.long("espT"),
                count = o.int("count") ?: 1, lastWallMs = o.long("lastWall") ?: wall
            )
        }
    }
}

/**
 * The head unit's console: the last [cap] entries, newest last. Thread-safe.
 * Replayed ESP32 entries (same boot and number) are dropped; the same app-side
 * problem within 10 minutes bumps [ConsoleEntry.count] instead of adding a line.
 */
class Console(private val cap: Int = 400) {
    private val list = ArrayDeque<ConsoleEntry>()
    private val espSeen = LinkedHashSet<String>()
    private var seq = 0L

    /** Bumps on every change, so screens and the saver can tell cheaply. */
    @Volatile var version = 0L
        private set

    @Synchronized fun add(
        lvl: Char, src: String, code: String, msg: String, hint: String? = null, detail: String? = null,
        wallMs: Long, espBoot: Long? = null, espN: Long? = null, espT: Long? = null
    ): ConsoleEntry? {
        if (espBoot != null && espN != null) {
            if (!espSeen.add("$espBoot:$espN")) return null
            while (espSeen.size > 300) espSeen.remove(espSeen.first())
        } else {
            val last = list.lastOrNull { it.code == code && it.src == src }
            if (last != null && last === list.last() && last.detail == detail && wallMs - last.lastWallMs < REPEAT_WINDOW_MS) {
                val bumped = last.copy(count = last.count + 1, lastWallMs = wallMs)
                list[list.size - 1] = bumped
                version++
                return bumped
            }
        }
        val e = ConsoleEntry(++seq, wallMs, lvl, src, code, msg, hint?.takeIf { it.isNotBlank() },
            detail?.takeIf { it.isNotBlank() }, espBoot, espN, espT)
        list.addLast(e)
        while (list.size > cap) list.removeFirst()
        version++
        return e
    }

    @Synchronized fun entries(): List<ConsoleEntry> = list.toList()

    /** Warnings and errors since [sinceWallMs], newest first. */
    @Synchronized fun problems(sinceWallMs: Long, max: Int = 5): List<ConsoleEntry> =
        list.asReversed().filter { it.isProblem && it.lastWallMs >= sinceWallMs }.take(max)

    @Synchronized fun clear() {
        list.clear()
        version++
    }

    /** One JSON object per line, for the app's files folder. */
    @Synchronized fun save(): String = list.joinToString("\n") { it.toJson().toString() }

    @Synchronized fun load(text: String?) {
        if (text.isNullOrBlank()) return
        list.clear()
        espSeen.clear()
        text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val e = try { ConsoleEntry.fromJson(JSONObject(line)) } catch (_: Exception) { null } ?: return@forEach
            list.addLast(e)
            if (e.espBoot != null && e.espN != null) espSeen.add("${e.espBoot}:${e.espN}")
        }
        while (list.size > cap) list.removeFirst()
        seq = list.maxOfOrNull { it.seq } ?: 0
        version++
    }

    companion object {
        const val REPEAT_WINDOW_MS = 10 * 60_000L

        /**
         * The text that Copy, Share and Send to phone use: [header] lines, a summary,
         * then one block per entry (time, level, source, code, message; then detail and hint).
         */
        fun report(entries: List<ConsoleEntry>, header: List<String>, zone: TimeZone = TimeZone.getDefault()): String {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }
            val time = SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = zone }
            val sb = StringBuilder()
            header.forEach { sb.append(it).append('\n') }
            val e = entries.count { it.lvl == 'E' }
            val w = entries.count { it.lvl == 'W' }
            sb.append("Entries: ").append(entries.size).append(" (").append(e).append(" errors, ").append(w).append(" warnings)\n")
            var lastDay = ""
            for (x in entries) {
                val d = day.format(Date(x.wallMs))
                if (d != lastDay) {
                    sb.append("\n== ").append(d).append(" ==\n")
                    lastDay = d
                }
                sb.append(time.format(Date(x.wallMs))).append("  ").append(x.lvl).append("  ")
                    .append(x.src.padEnd(5)).append(' ').append(x.code).append("  ").append(x.msg)
                if (x.count > 1) sb.append("  (×").append(x.count).append(", last ").append(time.format(Date(x.lastWallMs))).append(')')
                sb.append('\n')
                val ctx = listOfNotNull(
                    x.detail,
                    x.espBoot?.let { b -> "ESP32 boot $b" + (x.espT?.let { t -> ", ${t / 1000}s after start" } ?: "") }
                )
                if (ctx.isNotEmpty()) sb.append(INDENT).append(ctx.joinToString(" · ").replace("\n", "\n$INDENT")).append('\n')
                x.hint?.let { sb.append(INDENT).append("→ ").append(it).append('\n') }
            }
            return sb.toString()
        }

        private const val INDENT = "                  "
    }
}
