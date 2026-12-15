package com.copilot.amaze.link

import android.content.res.AssetManager
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/**
 * Loads and validates the ESP32 firmware image optionally bundled inside
 * `assets/firmware/` (populated by CI release builds).
 */
object BundledFirmware {
    const val ASSET_DIR = "firmware"
    const val MANIFEST_ASSET = "$ASSET_DIR/manifest.json"
    const val BINARY_ASSET = "$ASSET_DIR/copilot.bin"
    const val DEFAULT_OFFSET = 0x10000
    const val MIN_APP_SIZE = 64 * 1024
    const val MAX_APP_SIZE = 0x300000 // huge_app.csv app0 partition size (3 MB)

    data class Info(
        val fw: String,
        val build: String,
        val size: Int,
        val sha256: String,
        val offset: Int = DEFAULT_OFFSET,
        val commit: String? = null
    )

    /** Returns an error message if [bytes] is not a valid ESP32 app image, or null if valid. */
    fun validateImage(bytes: ByteArray): String? = when {
        bytes.size < MIN_APP_SIZE -> "Firmware file is too small (${bytes.size} bytes; expected at least 64 KB)"
        bytes.size > MAX_APP_SIZE -> "Firmware file is too large (${bytes.size / 1024} KB; max ${MAX_APP_SIZE / 1024} KB)"
        bytes.size % 4 != 0 -> "Firmware file size (${bytes.size} bytes) is not 4-byte aligned"
        bytes[0] != 0xE9.toByte() -> "Not a valid ESP32 .bin image (expected 0xE9 header)"
        else -> null
    }

    /** Parses `assets/firmware/manifest.json` if bundled into the APK, else returns null. */
    fun loadInfo(assets: AssetManager): Info? = try {
        val text = assets.open(MANIFEST_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        parseManifest(text)
    } catch (_: Exception) {
        null
    }

    internal fun parseManifest(jsonText: String): Info? = try {
        val o = JSONObject(jsonText)
        val fw = o.optString("fw", "").trim()
        val build = o.optString("build", "").trim()
        val size = o.optInt("size", -1)
        val sha = o.optString("sha256", "").trim().lowercase(Locale.US)
        val offset = o.optInt("offset", DEFAULT_OFFSET)
        val commit = o.optString("commit", "").trim().ifEmpty { null }
        if (fw.isEmpty() || build.isEmpty() || size !in MIN_APP_SIZE..MAX_APP_SIZE || !sha.matches(SHA256_RE) || offset <= 0 || offset % 0x1000 != 0) {
            null
        } else {
            Info(fw = fw, build = build, size = size, sha256 = sha, offset = offset, commit = commit)
        }
    } catch (_: Exception) {
        null
    }

    /** Loads and verifies `assets/firmware/copilot.bin` against `manifest.json`. */
    fun loadBinary(assets: AssetManager): Result<Pair<Info, ByteArray>> = runCatching {
        val info = loadInfo(assets) ?: error("No bundled ESP32 firmware is packaged in this APK")
        val bytes = assets.open(BINARY_ASSET).use { it.readBytes() }
        if (bytes.size != info.size) {
            error("Bundled firmware size mismatch (${bytes.size} vs ${info.size} bytes)")
        }
        validateImage(bytes)?.let { error(it) }
        val actualSha = sha256Hex(bytes)
        if (actualSha != info.sha256) {
            error("Bundled firmware SHA-256 mismatch")
        }
        info to bytes
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
    }

    private val SHA256_RE = Regex("^[0-9a-f]{64}$")
}
