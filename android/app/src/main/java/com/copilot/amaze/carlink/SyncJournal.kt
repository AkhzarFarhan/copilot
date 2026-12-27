package com.copilot.amaze.carlink

import com.copilot.amaze.core.SafeFile
import org.json.JSONObject
import java.io.File

/**
 * The Car Link outbox: records the phone has not confirmed yet, each with a
 * sequence number that only grows. Pure (files only), thread-safe.
 *
 * - `journal.ndjson` is append-only; a later line with the same `rid` replaces
 *   the earlier one (the phone upserts by `rid` too). A record is on the disk
 *   before the phone can see its number, so a power cut never gives a number twice.
 * - `journal_meta.json` keeps the next sequence number and how far it was trimmed.
 *   Lines of trimmed and replaced records stay until enough of them have gathered.
 * - Above [cap] records, alerts go first, then the oldest records.
 */
class SyncJournal(private val dir: File, private val cap: Int = CarLink.JOURNAL_CAP) {

    data class Item(val seq: Long, val kind: String, val rid: String, val wall: Long, val data: JSONObject) {
        fun toJson(): JSONObject = JSONObject().put("seq", seq).put("kind", kind).put("rid", rid).put("wall", wall).put("data", data)

        companion object {
            fun from(o: JSONObject): Item? {
                val seq = o.optLong("seq", -1).takeIf { it > 0 } ?: return null
                val kind = o.optString("kind").takeIf { it.isNotEmpty() } ?: return null
                val rid = o.optString("rid").takeIf { it.isNotEmpty() } ?: return null
                return Item(seq, kind, rid, o.optLong("wall"), o.optJSONObject("data") ?: JSONObject())
            }
        }
    }

    private val file = File(dir, "journal.ndjson")
    private val metaFile = File(dir, "journal_meta.json")

    /** In sequence order; at most one item per rid. */
    private val items = ArrayList<Item>()
    private var nextSeq = 1L
    private var trimmedUpTo = 0L
    private var fileLines = 0

    init {
        dir.mkdirs()
        load()
    }

    /** The highest sequence number handed out so far (0 when none). */
    @Synchronized fun head(): Long = nextSeq - 1

    @Synchronized fun size(): Int = items.size

    @Synchronized fun contains(rid: String): Boolean = items.any { it.rid == rid }

    @Synchronized fun all(): List<Item> = ArrayList(items)

    /** Adds a record; one already waiting with the same rid is replaced (the new one gets a new number). */
    @Synchronized fun put(e: CarLink.Entry): Item {
        items.removeAll { it.rid == e.rid }
        val item = Item(nextSeq++, e.kind, e.rid, e.wall, e.data)
        items += item
        evict()
        if (crowded()) rewrite() else if (SafeFile.append(file, item.toJson().toString())) fileLines++
        return item
    }

    /** Adds the records whose rid is not waiting already (backfill). Returns how many were added. */
    @Synchronized fun putMissing(entries: List<CarLink.Entry>): Int {
        val have = items.mapTo(HashSet()) { it.rid }
        var n = 0
        for (e in entries) {
            if (!have.add(e.rid)) continue
            val item = Item(nextSeq++, e.kind, e.rid, e.wall, e.data)
            items += item
            n++
        }
        if (n > 0) {
            evict()
            rewrite()
        }
        return n
    }

    /** Up to [max] records after [after], in order. */
    @Synchronized fun after(after: Long, max: Int): List<Item> {
        val out = ArrayList<Item>()
        for (i in items) {
            if (i.seq <= after) continue
            out += i
            if (out.size >= max) break
        }
        return out
    }

    /** Forgets every record up to and including [seq] (all paired phones have them). */
    @Synchronized fun trimUpTo(seq: Long) {
        val s = seq.coerceAtMost(head())
        if (s <= trimmedUpTo) return
        trimmedUpTo = s
        items.removeAll { it.seq <= s }
        if (crowded()) rewrite() else writeMeta()
    }

    /** Empties the journal (the last phone was forgotten). Numbers keep growing. */
    @Synchronized fun clear() {
        items.clear()
        trimmedUpTo = head()
        rewrite()
    }

    // ---------------------------------------------------------------- storage

    private fun evict() {
        var over = items.size - cap
        if (over <= 0) return
        val alerts = items.filter { it.kind == "alert" }.take(over)
        items.removeAll(alerts.toSet())
        over -= alerts.size
        repeat(over) { items.removeAt(0) }
    }

    /** Most lines of the file are of records that are no longer waiting. */
    private fun crowded() = fileLines > 2 * items.size + 50

    /** The numbers first: they must be on the disk before the lines they came from are gone. */
    private fun rewrite() {
        writeMeta()
        SafeFile.writeText(file, items.joinToString("") { it.toJson().toString() + "\n" })
        fileLines = items.size
    }

    private fun writeMeta() {
        SafeFile.writeText(metaFile, JSONObject().put("next", nextSeq).put("trimmed", trimmedUpTo).toString(), SafeFile.JSON)
    }

    private fun load() {
        SafeFile.readText(metaFile, SafeFile.JSON)?.let {
            val m = JSONObject(it)
            nextSeq = m.optLong("next", 1).coerceAtLeast(1)
            trimmedUpTo = m.optLong("trimmed", 0).coerceAtLeast(0)
        }
        val byRid = LinkedHashMap<String, Item>()
        val lines = SafeFile.lines(file)
        for (line in lines) {
            val item = try { Item.from(JSONObject(line)) } catch (_: org.json.JSONException) { null } ?: continue
            val old = byRid[item.rid]
            if (old == null || item.seq > old.seq) {
                byRid.remove(item.rid)
                byRid[item.rid] = item
            }
        }
        byRid.values.filter { it.seq > trimmedUpTo }.sortedBy { it.seq }.forEach { items += it }
        evict()
        // Appended lines carry their own numbers; the meta file is only written now and then.
        nextSeq = maxOf(nextSeq, (byRid.values.maxOfOrNull { it.seq } ?: 0L) + 1, trimmedUpTo + 1)
        fileLines = lines.size
    }
}
