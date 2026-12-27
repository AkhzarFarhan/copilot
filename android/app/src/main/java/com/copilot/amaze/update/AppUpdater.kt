package com.copilot.amaze.update

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.copilot.amaze.core.Trace
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Kotlin OTA updater for Amaze Co-Pilot (zero third-party dependencies).
 *
 * Queries the `AkhzarFarhan/copilot` GitHub Releases API, reads `version.json`
 * when attached (for accurate `versionCode` + SHA-256 + bundled ESP32 firmware
 * metadata), downloads and verifies the APK into
 * `cacheDir/updates/copilot-update.apk`, and launches Android's package installer.
 */
class AppUpdater(
    private val cacheDir: File,
    private val currentVersionCode: Int,
    private val currentVersionName: String,
    private val apiUrl: String = DEFAULT_API_URL,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 20_000,
    private val minApkBytes: Long = MIN_APK_BYTES
) {
    data class ReleaseInfo(
        val versionCode: Int?,
        val versionName: String,
        val tag: String,
        val downloadUrl: String,
        val apkName: String,
        val apkSize: Long,
        val sha256: String?,
        val releaseNotes: String,
        val fw: String?,
        val fwBuild: String?
    )

    sealed class State {
        data object Idle : State()
        data object Checking : State()
        data class UpToDate(val currentVersion: String, val checkedAtMs: Long) : State()
        data class Available(val release: ReleaseInfo) : State()
        data class Downloading(
            val release: ReleaseInfo,
            val downloadedBytes: Long,
            val totalBytes: Long,
            val fraction: Float
        ) : State()
        data class ReadyToInstall(val release: ReleaseInfo, val apkFile: File) : State()
        data class Error(val message: String, val release: ReleaseInfo? = null) : State()

        fun summary(): String = when (this) {
            Idle -> "idle"
            Checking -> "checking"
            is UpToDate -> "up to date ($currentVersion)"
            is Available -> "available (${release.versionName})"
            is Downloading -> "downloading ${(fraction.coerceIn(0f, 1f) * 100).toInt()}%"
            is ReadyToInstall -> "ready (${release.versionName})"
            is Error -> "error ($message)"
        }
    }

    private class HttpException(val code: Int, message: String) : IOException(message)

    @Volatile
    var state: State = State.Idle
        private set

    val hasUpdate: Boolean
        get() = state is State.Available || state is State.ReadyToInstall

    val isBusy: Boolean
        get() = state is State.Checking || state is State.Downloading

    private val busy = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    init {
        val part = partFile()
        if (part.exists() && !part.delete()) {
            Trace.log("OTA", "could not clean stale partial download: ${part.absolutePath}")
        }
    }

    private fun targetFile(): File = File(cacheDir, ApkUpdateProvider.RELATIVE_PATH)
    private fun partFile(): File = File(cacheDir, "${ApkUpdateProvider.RELATIVE_PATH}.part")

    /** Asynchronously checks for a newer Copilot release. [answered]: GitHub was reached, whatever it said. */
    fun check(silent: Boolean = false, answered: () -> Unit = {}) {
        if (!busy.compareAndSet(false, true)) return
        Thread({
            try {
                if (checkSync(silent)) answered()
            } finally {
                busy.set(false)
            }
        }, "copilot-ota-check").apply {
            isDaemon = true
            start()
        }
    }

    /** Synchronous update check (also used directly by unit tests). True if it got an answer. */
    internal fun checkSync(silent: Boolean = false): Boolean {
        val previous = state
        if (!silent) state = State.Checking
        Trace.log("OTA", "checking for update (current=$currentVersionName/$currentVersionCode, silent=$silent)")
        try {
            val releaseRaw = readText(apiUrl, accept = "application/vnd.github+json")
            val versionUrl = findAssetUrl(releaseRaw, "version.json")
            val versionRaw = if (versionUrl != null) readTextOrNull(versionUrl) else null
            val release = parseRelease(releaseRaw, versionRaw)
                ?: throw IOException("Latest release does not contain an APK file")

            if (!isNewer(currentVersionCode, currentVersionName, release.versionCode, release.tag, release.versionName)) {
                val stale = targetFile()
                if (stale.exists() && !stale.delete()) {
                    Trace.log("OTA", "failed to delete stale cached APK")
                }
                state = State.UpToDate(currentVersionName, System.currentTimeMillis())
                Trace.log("OTA", "up to date (remote=${release.versionName}/${release.versionCode ?: release.tag})")
                return true
            }

            val cached = targetFile()
            val canReuse = cached.isFile &&
                release.sha256 != null &&
                hasZipMagic(cached, minApkBytes) &&
                (release.apkSize <= 0L || cached.length() == release.apkSize) &&
                sha256Of(cached) == release.sha256

            if (canReuse) {
                state = State.ReadyToInstall(release, cached)
                Trace.log("OTA", "update ${release.versionName} already downloaded and verified")
            } else {
                state = State.Available(release)
                Trace.log("OTA", "update available: ${release.versionName} (${release.tag}, ${release.apkSize} B)")
            }
            return true
        } catch (e: Exception) {
            Trace.log("OTA", "check failed: ${e.message}")
            state = if (silent) previous else State.Error(friendlyError(e))
            return false
        }
    }

    /** Asynchronously downloads [release] to cache, verifies APK magic + SHA-256, and stages install. */
    fun download(release: ReleaseInfo) {
        if (!busy.compareAndSet(false, true)) return
        cancelRequested.set(false)
        Thread({
            try {
                downloadSync(release)
            } finally {
                busy.set(false)
            }
        }, "copilot-ota-dl").apply {
            isDaemon = true
            start()
        }
    }

    /** Cancels an active APK download if one is running. */
    fun cancelDownload() {
        if (state is State.Downloading) {
            cancelRequested.set(true)
            Trace.log("OTA", "download cancellation requested")
        }
    }

    /** Synchronous download (also used directly by unit tests). */
    internal fun downloadSync(release: ReleaseInfo) {
        val part = partFile()
        val target = targetFile()
        part.parentFile?.mkdirs()
        if (part.exists() && !part.delete()) {
            Trace.log("OTA", "could not remove existing temp part file")
        }

        val initialTotal = if (release.apkSize > 0L) release.apkSize else -1L
        state = State.Downloading(release, 0L, initialTotal, 0f)
        Trace.log("OTA", "downloading ${release.apkName} (${release.tag})")

        var conn: HttpURLConnection? = null
        try {
            conn = openFollowingRedirects(release.downloadUrl, accept = "application/octet-stream")
            val headerLen = conn.contentLengthLong
            val totalBytes = when {
                headerLen > 0L -> headerLen
                release.apkSize > 0L -> release.apkSize
                else -> -1L
            }
            if (totalBytes > MAX_APK_BYTES) {
                throw IOException("Update file exceeds ${MAX_APK_BYTES / (1024 * 1024)} MB safety limit")
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastUiMs = Long.MIN_VALUE / 2
            val buf = ByteArray(16 * 1024)

            conn.inputStream.use { inp ->
                FileOutputStream(part).use { out ->
                    while (true) {
                        if (cancelRequested.get()) {
                            throw CancelledException()
                        }
                        val n = inp.read(buf)
                        if (n <= 0) break
                        downloaded += n
                        if (downloaded > MAX_APK_BYTES) {
                            throw IOException("Downloaded APK exceeds ${MAX_APK_BYTES / (1024 * 1024)} MB safety limit")
                        }
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)

                        val now = System.nanoTime() / 1_000_000
                        if (now - lastUiMs >= 150L || downloaded == totalBytes) {
                            lastUiMs = now
                            val frac = if (totalBytes > 0L) (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                            state = State.Downloading(release, downloaded, totalBytes, frac)
                        }
                    }
                    out.fd.sync()
                }
            }

            if (downloaded < minApkBytes) {
                throw IOException("Downloaded file is too small ($downloaded B)")
            }
            if (release.apkSize > 0L && downloaded != release.apkSize) {
                throw IOException("Incomplete download ($downloaded of ${release.apkSize} B)")
            }
            if (!hasZipMagic(part, minApkBytes)) {
                throw IOException("Downloaded file is not a valid APK package")
            }

            val actualSha = toHex(digest.digest())
            if (release.sha256 != null && actualSha != release.sha256) {
                throw IOException("Download verification failed (SHA-256 mismatch)")
            }

            if (target.exists() && !target.delete()) {
                Trace.log("OTA", "could not remove previous cached APK before swap")
            }
            if (!part.renameTo(target)) {
                part.inputStream().use { src ->
                    FileOutputStream(target).use { dst -> src.copyTo(dst) }
                }
                if (!part.delete()) {
                    Trace.log("OTA", "could not remove temp part file after copy")
                }
            }

            state = State.ReadyToInstall(release, target)
            Trace.log("OTA", "download complete and verified ($downloaded B, sha256=${actualSha.take(12)}…)")
        } catch (_: CancelledException) {
            if (part.exists() && !part.delete()) {
                Trace.log("OTA", "could not delete cancelled partial file")
            }
            state = State.Available(release)
            Trace.log("OTA", "download cancelled")
        } catch (e: Exception) {
            if (part.exists() && !part.delete()) {
                Trace.log("OTA", "could not delete failed partial file")
            }
            Trace.log("OTA", "download failed: ${e.message}")
            state = State.Error(friendlyError(e), release)
        } finally {
            conn?.disconnect()
        }
    }

    private class CancelledException : RuntimeException()

    private fun readText(url: String, accept: String): String {
        val conn = openFollowingRedirects(url, accept)
        return try {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun readTextOrNull(url: String): String? = try {
        readText(url, accept = "application/json")
    } catch (e: Exception) {
        Trace.log("OTA", "optional metadata fetch failed ($url): ${e.message}")
        null
    }

    private fun openFollowingRedirects(initialUrl: String, accept: String): HttpURLConnection {
        val initialParsed = URL(initialUrl)
        val allowLoopbackHttp = isLoopbackHost(initialParsed.host)
        val initialHost = initialParsed.host.lowercase(Locale.US)
        var currentUrl = initialParsed

        for (hop in 0..5) {
            val scheme = currentUrl.protocol.lowercase(Locale.US)
            val validScheme = scheme == "https" || (scheme == "http" && allowLoopbackHttp && isLoopbackHost(currentUrl.host))
            if (!validScheme) {
                throw IOException("Blocked non-HTTPS update URL (${currentUrl.protocol})")
            }

            val conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = this@AppUpdater.connectTimeoutMs
                readTimeout = this@AppUpdater.readTimeoutMs
                setRequestProperty("User-Agent", "Copilot-Android/$currentVersionName")
                if (hop == 0 || currentUrl.host.lowercase(Locale.US) == initialHost) {
                    setRequestProperty("Accept", accept)
                }
            }

            val code = conn.responseCode
            if (code in 200..299) {
                return conn
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw HttpException(code, "Redirect missing Location header")
                currentUrl = URL(currentUrl, loc)
                continue
            }

            conn.disconnect()
            throw when (code) {
                404 -> HttpException(code, "No published releases found yet")
                403, 429 -> HttpException(code, "GitHub rate limit reached — try again later")
                else -> HttpException(code, "Update check failed (HTTP $code)")
            }
        }
        throw IOException("Too many redirects while fetching update")
    }

    private fun friendlyError(e: Exception): String = when (e) {
        is HttpException -> e.message ?: "HTTP error ${e.code}"
        is java.net.UnknownHostException -> "No internet connection"
        is java.net.SocketTimeoutException -> "Update server timed out"
        is javax.net.ssl.SSLException -> "Secure connection failed (check device clock)"
        else -> e.message?.takeIf { it.isNotBlank() } ?: "Update failed"
    }

    companion object {
        const val DEFAULT_REPO = "AkhzarFarhan/copilot"
        const val DEFAULT_API_URL = "https://api.github.com/repos/$DEFAULT_REPO/releases/latest"
        const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
        const val MAX_APK_BYTES = 50L * 1024L * 1024L
        const val MIN_APK_BYTES = 100L * 1024L

        private val HEX_REGEX = Regex("^[0-9a-f]{64}$")
        private val TAG_10_REGEX = Regex("^v?1\\.0\\.(\\d+)$")

        private fun isLoopbackHost(host: String?): Boolean {
            val h = host?.lowercase(Locale.US) ?: return false
            return h == "127.0.0.1" || h == "localhost"
        }

        private fun hasZipMagic(file: File, minBytes: Long): Boolean {
            if (!file.isFile || file.length() < minBytes) return false
            val head = ByteArray(4)
            file.inputStream().use { inp ->
                if (inp.read(head) < 4) return false
            }
            return head[0] == 0x50.toByte() &&
                head[1] == 0x4B.toByte() &&
                head[2] == 0x03.toByte() &&
                head[3] == 0x04.toByte()
        }

        private fun sha256Of(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            file.inputStream().use { inp ->
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return toHex(md.digest())
        }

        private fun toHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
            for (b in bytes) append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }

        /** Finds the download URL for a specific release asset by exact filename. */
        internal fun findAssetUrl(releaseJson: String, assetName: String): String? {
            val assets = JSONObject(releaseJson).optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val item = assets.optJSONObject(i) ?: continue
                if (item.optString("name", "").equals(assetName, ignoreCase = true)) {
                    return item.optString("browser_download_url", "").trim().takeIf { it.isNotEmpty() }
                }
            }
            return null
        }

        /** Parses GitHub release JSON plus optional `version.json` metadata into [ReleaseInfo]. */
        internal fun parseRelease(releaseJson: String, versionJson: String?): ReleaseInfo? {
            val rel = JSONObject(releaseJson)
            val tag = rel.optString("tag_name", "").trim()
            val notes = rel.optString("body", "").trim()
            val assets = rel.optJSONArray("assets") ?: return null

            var versionedApk: Triple<String, String, Long>? = null
            var fallbackApk: Triple<String, String, Long>? = null
            for (i in 0 until assets.length()) {
                val item = assets.optJSONObject(i) ?: continue
                val name = item.optString("name", "").trim()
                val url = item.optString("browser_download_url", "").trim()
                val size = item.optLong("size", 0L).coerceAtLeast(0L)
                if (!name.endsWith(".apk", ignoreCase = true) || url.isEmpty()) continue
                if (name.equals("copilot.apk", ignoreCase = true)) {
                    if (fallbackApk == null) fallbackApk = Triple(name, url, size)
                } else {
                    if (versionedApk == null) versionedApk = Triple(name, url, size)
                }
            }

            val chosen = versionedApk ?: fallbackApk ?: return null
            val vj = versionJson?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                try { JSONObject(raw) } catch (_: Exception) { null }
            }

            val versionCode = vj?.optInt("versionCode", -1)?.takeIf { it > 0 }
            val versionName = vj?.optString("versionName", "")?.trim()?.takeIf { it.isNotEmpty() }
                ?: tag.removePrefix("v").ifBlank { chosen.first.removeSuffix(".apk") }
            val sha256 = vj?.optString("sha256", "")?.trim()?.lowercase(Locale.US)?.takeIf { HEX_REGEX.matches(it) }
            val vjSize = vj?.optLong("size", 0L)?.takeIf { it > 0L }
            val fw = vj?.optString("fw", "")?.trim()?.takeIf { it.isNotEmpty() }
            val fwBuild = vj?.optString("fwBuild", "")?.trim()?.takeIf { it.isNotEmpty() }

            return ReleaseInfo(
                versionCode = versionCode,
                versionName = versionName,
                tag = tag,
                downloadUrl = chosen.second,
                apkName = chosen.first,
                apkSize = vjSize ?: chosen.third,
                sha256 = sha256,
                releaseNotes = notes,
                fw = fw,
                fwBuild = fwBuild
            )
        }

        /**
         * Determines whether a remote release is strictly newer than the installed APK.
         * Prefers monotonic `versionCode` (handling Copilot's `2.0.<run>` vs `v1.0.<run>` tag scheme).
         */
        fun isNewer(
            currentVersionCode: Int,
            currentVersionName: String,
            remoteVersionCode: Int?,
            remoteTag: String,
            remoteVersionName: String = ""
        ): Boolean {
            if (remoteVersionCode != null && remoteVersionCode > 0 && currentVersionCode > 0) {
                return remoteVersionCode > currentVersionCode
            }
            val tagMatch = TAG_10_REGEX.matchEntire(remoteTag.trim())
            if (tagMatch != null && currentVersionCode > 0 &&
                (currentVersionName == "2.0" || currentVersionName.startsWith("2.0."))
            ) {
                val build = tagMatch.groupValues[1].toIntOrNull()
                if (build != null) return build > currentVersionCode
            }
            val remoteVer = remoteVersionName.ifBlank { remoteTag }.trim().removePrefix("v")
            val curVer = currentVersionName.trim().removePrefix("v")
            val rParts = remoteVer.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val cParts = curVer.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val len = maxOf(rParts.size, cParts.size)
            for (i in 0 until len) {
                val r = rParts.getOrElse(i) { 0 }
                val c = cParts.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }

        fun canInstallPackages(ctx: Context): Boolean =
            ctx.packageManager.canRequestPackageInstalls()

        fun openInstallPermissionSettings(ctx: Context): Boolean = try {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${ctx.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            true
        } catch (e: Exception) {
            Trace.log("OTA", "could not open install permission settings: ${e.message}")
            false
        }

        fun install(ctx: Context, apkFile: File): String? {
            if (!apkFile.isFile) return "Downloaded APK is missing"
            if (!canInstallPackages(ctx)) return "Allow installing unknown apps for Amaze Co-Pilot first"
            val uri = ApkUpdateProvider.uriFor(ctx)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, ApkUpdateProvider.MIME_APK)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply { clipData = ClipData.newRawUri("update", uri) }
            return try {
                Trace.log("OTA", "launching Android package installer for ${apkFile.name}")
                ctx.startActivity(intent)
                null
            } catch (e: ActivityNotFoundException) {
                Trace.log("OTA", "ACTION_VIEW installer unavailable (${e.javaClass.simpleName}: ${e.message}); trying ACTION_INSTALL_PACKAGE")
                try {
                    @Suppress("DEPRECATION")
                    val fallback = Intent(Intent.ACTION_INSTALL_PACKAGE)
                        .setData(uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                        .apply { clipData = ClipData.newRawUri("update", uri) }
                    ctx.startActivity(fallback)
                    null
                } catch (e2: Exception) {
                    Trace.log("OTA", "failed to launch fallback package installer: ${e2.javaClass.simpleName}: ${e2.message}")
                    "Could not launch Android package installer"
                }
            } catch (e: Exception) {
                Trace.log("OTA", "failed to launch package installer: ${e.javaClass.simpleName}: ${e.message}")
                "Could not launch Android package installer"
            }
        }
    }
}
