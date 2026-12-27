package com.copilot.amaze.carlink

import com.copilot.amaze.core.SafeFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Paired phones, in `phones.json`. Only a SHA-256 of each token is kept, so the
 * file alone does not let anyone in. Pure (files only), thread-safe; reading never
 * waits for a save (the screen asks several times a second).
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
    @Volatile private var phones: List<Phone> = load()

    fun all(): List<Phone> = phones

    fun isEmpty(): Boolean = phones.isEmpty()

    /** Pairs a phone; returns it and the token to send it (shown once, never stored). */
    @Synchronized fun add(name: String, now: Long): Pair<Phone, String> {
        val token = newToken()
        val sha = sha256(token)
        val p = Phone(sha.take(8), name.take(60).ifBlank { "Phone" }, sha, now, null, 0)
        phones = phones.filter { it.id != p.id } + p
        save()
        return p to token
    }

    fun byToken(token: String?): Phone? {
        if (token.isNullOrEmpty()) return null
        val sha = sha256(token).toByteArray()
        return phones.firstOrNull { MessageDigest.isEqual(it.tokenSha.toByteArray(), sha) }
    }

    @Synchronized fun forget(id: String): Boolean {
        val left = phones.filter { it.id != id }
        if (left.size == phones.size) return false
        phones = left
        save()
        save()     // twice, so the previous copy forgets the phone too
        return true
    }

    @Synchronized fun noteSync(id: String, now: Long, ackedUpTo: Long? = null) {
        if (phones.none { it.id == id }) return
        phones = phones.map { p ->
            if (p.id != id) p else p.copy(lastSyncAt = now, ackedUpTo = maxOf(p.ackedUpTo, ackedUpTo ?: p.ackedUpTo))
        }
        save()
    }

    /** The journal may be trimmed up to here: every paired phone has these records. Null when none is paired. */
    fun minAck(): Long? = phones.minOfOrNull { it.ackedUpTo }

    private fun save() {
        val a = JSONArray()
        for (p in phones) a.put(JSONObject().put("id", p.id).put("name", p.name).put("tokenSha", p.tokenSha)
            .put("pairedAt", p.pairedAt).put("lastSyncAt", p.lastSyncAt ?: JSONObject.NULL).put("ackedUpTo", p.ackedUpTo))
        SafeFile.writeText(file, a.toString(), SafeFile.JSON)
    }

    private fun load(): List<Phone> {
        val a = try { JSONArray(SafeFile.readText(file, SafeFile.JSON) ?: "[]") } catch (_: org.json.JSONException) { JSONArray() }
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val sha = o.optString("tokenSha").takeIf { it.length == 64 } ?: return@mapNotNull null
            Phone(o.optString("id", sha.take(8)), o.optString("name", "Phone"), sha, o.optLong("pairedAt"),
                if (o.isNull("lastSyncAt")) null else o.optLong("lastSyncAt"), o.optLong("ackedUpTo"))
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
