package com.copilot.amaze.carlink

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Paired phones, in `phones.json`. Only a SHA-256 of each token is kept, so the
 * file alone does not let anyone in. Pure (files only), thread-safe.
 */
class PhoneRegistry(
    dir: File,
    private val newToken: () -> String = ::randomToken
) {
    data class Phone(
        val id: String,
        val name: String,
        val tokenSha: String,
        val pairedAt: Long,
        val lastSyncAt: Long?,
        val ackedUpTo: Long
    )

    private val file = File(dir.apply { mkdirs() }, "phones.json")
    private val phones = ArrayList<Phone>()

    init { load() }

    @Synchronized fun all(): List<Phone> = ArrayList(phones)

    @Synchronized fun isEmpty(): Boolean = phones.isEmpty()

    /** Pairs a phone; returns it and the token to send it (shown once, never stored). */
    @Synchronized fun add(name: String, now: Long): Pair<Phone, String> {
        val token = newToken()
        val sha = sha256(token)
        val p = Phone(sha.take(8), name.take(60).ifBlank { "Phone" }, sha, now, null, 0)
        phones.removeAll { it.id == p.id }
        phones += p
        save()
        return p to token
    }

    @Synchronized fun byToken(token: String?): Phone? {
        if (token.isNullOrEmpty()) return null
        val sha = sha256(token).toByteArray()
        return phones.firstOrNull { MessageDigest.isEqual(it.tokenSha.toByteArray(), sha) }
    }

    @Synchronized fun forget(id: String): Boolean {
        val gone = phones.removeAll { it.id == id }
        if (gone) save()
        return gone
    }

    @Synchronized fun noteSync(id: String, now: Long, ackedUpTo: Long? = null) {
        val i = phones.indexOfFirst { it.id == id }
        if (i < 0) return
        val p = phones[i]
        phones[i] = p.copy(lastSyncAt = now, ackedUpTo = maxOf(p.ackedUpTo, ackedUpTo ?: p.ackedUpTo))
        save()
    }

    /** The journal may be trimmed up to here: every paired phone has these records. Null when none is paired. */
    @Synchronized fun minAck(): Long? = phones.minOfOrNull { it.ackedUpTo }

    private fun save() {
        val a = JSONArray()
        for (p in phones) a.put(JSONObject().put("id", p.id).put("name", p.name).put("tokenSha", p.tokenSha)
            .put("pairedAt", p.pairedAt).put("lastSyncAt", p.lastSyncAt ?: JSONObject.NULL).put("ackedUpTo", p.ackedUpTo))
        SyncJournal.writeAtomic(file, a.toString())
    }

    private fun load() {
        try {
            if (!file.exists()) return
            val a = JSONArray(file.readText())
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val sha = o.optString("tokenSha").takeIf { it.length == 64 } ?: continue
                phones += Phone(o.optString("id", sha.take(8)), o.optString("name", "Phone"), sha, o.optLong("pairedAt"),
                    if (o.isNull("lastSyncAt")) null else o.optLong("lastSyncAt"), o.optLong("ackedUpTo"))
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private val rnd = SecureRandom()

        /** 256 random bits, base64url without padding. */
        fun randomToken(): String {
            val b = ByteArray(32)
            rnd.nextBytes(b)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        }

        fun sha256(s: String): String = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)))

        fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
