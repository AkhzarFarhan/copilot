package com.copilot.amaze.update

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale

class AppUpdaterTest {

    private lateinit var tempDir: File
    private var serverSocket: ServerSocket? = null

    private data class Response(
        val code: Int,
        val reason: String,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0)
    )

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("copilot-ota-test").toFile()
    }

    @After
    fun tearDown() {
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        tempDir.deleteRecursively()
    }

    @Test
    fun isNewerUsesVersionCodeFirst() {
        assertTrue(AppUpdater.isNewer(14, "2.0.14", 15, "v1.0.15", "2.0.15"))
        assertFalse(AppUpdater.isNewer(15, "2.0.15", 15, "v1.0.15", "2.0.15"))
        assertFalse(AppUpdater.isNewer(16, "2.0.16", 15, "v1.0.15", "2.0.15"))
    }

    @Test
    fun isNewerHandlesCopilotTagFallbackWithoutVersionCode() {
        assertTrue(AppUpdater.isNewer(14, "2.0.14", null, "v1.0.15"))
        assertFalse(AppUpdater.isNewer(15, "2.0.15", null, "v1.0.15"))
        assertTrue(AppUpdater.isNewer(2, "2.0", null, "v1.0.14"))
    }

    @Test
    fun isNewerFallsBackToSemverWhenVersionsDiffer() {
        assertTrue(AppUpdater.isNewer(2, "2.0", null, "v2.1.0", "2.1.0"))
        assertFalse(AppUpdater.isNewer(2, "2.0.5", null, "v2.0.4", "2.0.4"))
        assertFalse(AppUpdater.isNewer(2, "2.0.5", null, "v2.0.5", "2.0.5"))
    }

    @Test
    fun parseReleasePrefersVersionedApkAndReadsVersionJson() {
        val sha = sha256Hex("hello".toByteArray())
        val releaseJson = """
            {
              "tag_name": "v1.0.15",
              "body": "OTA support",
              "assets": [
                {"name": "copilot-firmware-1.0.15.bin", "browser_download_url": "https://example.com/fw.bin", "size": 500000},
                {"name": "copilot.apk", "browser_download_url": "https://example.com/copilot.apk", "size": 900000},
                {"name": "copilot-1.0.15.apk", "browser_download_url": "https://example.com/copilot-1.0.15.apk", "size": 900000},
                {"name": "version.json", "browser_download_url": "https://example.com/version.json", "size": 256}
              ]
            }
        """.trimIndent()
        val versionJson = """
            {
              "versionCode": 15,
              "versionName": "2.0.15",
              "tag": "v1.0.15",
              "apk": "copilot-1.0.15.apk",
              "size": 900123,
              "sha256": "$sha",
              "fw": "copilot-1.2",
              "fwBuild": "2026-12-15 08:00 UTC"
            }
        """.trimIndent()

        val info = AppUpdater.parseRelease(releaseJson, versionJson)!!
        assertEquals(15, info.versionCode)
        assertEquals("2.0.15", info.versionName)
        assertEquals("v1.0.15", info.tag)
        assertEquals("copilot-1.0.15.apk", info.apkName)
        assertEquals("https://example.com/copilot-1.0.15.apk", info.downloadUrl)
        assertEquals(900123L, info.apkSize)
        assertEquals(sha, info.sha256)
        assertEquals("copilot-1.2", info.fw)
        assertEquals("2026-12-15 08:00 UTC", info.fwBuild)
        assertEquals("OTA support", info.releaseNotes)
    }

    @Test
    fun parseReleaseWorksWithoutVersionJsonAndRejectsReleasesWithoutApk() {
        val noVersionJson = """
            {
              "tag_name": "v1.0.15",
              "body": "",
              "assets": [
                {"name": "copilot.apk", "browser_download_url": "https://example.com/copilot.apk", "size": 888000}
              ]
            }
        """.trimIndent()
        val info = AppUpdater.parseRelease(noVersionJson, null)!!
        assertNull(info.versionCode)
        assertEquals("1.0.15", info.versionName)
        assertEquals("copilot.apk", info.apkName)
        assertNull(info.sha256)

        val noApk = """
            {
              "tag_name": "v1.0.15",
              "assets": [
                {"name": "copilot-firmware-1.0.15.bin", "browser_download_url": "https://example.com/fw.bin", "size": 500000}
              ]
            }
        """.trimIndent()
        assertNull(AppUpdater.parseRelease(noApk, null))
    }

    @Test
    fun checkAndDownloadFollowsRedirectsVerifiesSha256AndStagesApk() {
        val fakeApk = ByteArray(4096) { 0x42 }.apply {
            this[0] = 0x50; this[1] = 0x4B; this[2] = 0x03; this[3] = 0x04
        }
        val sha = sha256Hex(fakeApk)
        val srv = startServer { baseUrl ->
            mapOf(
                "/releases/latest" to {
                    jsonResponse(
                        200,
                        """
                        {
                          "tag_name": "v1.0.15",
                          "body": "OTA release",
                          "assets": [
                            {"name": "copilot-1.0.15.apk", "browser_download_url": "$baseUrl/download-redirect", "size": ${fakeApk.size}},
                            {"name": "version.json", "browser_download_url": "$baseUrl/version.json", "size": 200}
                          ]
                        }
                        """.trimIndent()
                    )
                },
                "/version.json" to {
                    jsonResponse(
                        200,
                        """
                        {
                          "versionCode": 15,
                          "versionName": "2.0.15",
                          "size": ${fakeApk.size},
                          "sha256": "$sha",
                          "fw": "copilot-1.2"
                        }
                        """.trimIndent()
                    )
                },
                "/download-redirect" to {
                    Response(302, "Found", mapOf("Location" to "$baseUrl/cdn/copilot-1.0.15.apk"))
                },
                "/cdn/copilot-1.0.15.apk" to {
                    Response(200, "OK", mapOf("Content-Type" to "application/vnd.android.package-archive"), fakeApk)
                }
            )
        }

        val updater = AppUpdater(
            cacheDir = tempDir,
            currentVersionCode = 14,
            currentVersionName = "2.0.14",
            apiUrl = "$srv/releases/latest",
            minApkBytes = 1024L
        )
        updater.checkSync(silent = false)
        val avail = updater.state as? AppUpdater.State.Available
        assertNotNull("Expected Available state, got ${updater.state}", avail)
        assertEquals("2.0.15", avail!!.release.versionName)
        assertTrue(updater.hasUpdate)

        updater.downloadSync(avail.release)
        val ready = updater.state as? AppUpdater.State.ReadyToInstall
        assertNotNull("Expected ReadyToInstall state, got ${updater.state}", ready)
        assertTrue(ready!!.apkFile.isFile)
        assertEquals(fakeApk.size.toLong(), ready.apkFile.length())

        // Subsequent check with cached APK intact and matching SHA-256 reuses ReadyToInstall directly.
        val second = AppUpdater(
            cacheDir = tempDir,
            currentVersionCode = 14,
            currentVersionName = "2.0.14",
            apiUrl = "$srv/releases/latest",
            minApkBytes = 1024L
        )
        second.checkSync(silent = false)
        assertTrue("Expected reused ReadyToInstall, got ${second.state}", second.state is AppUpdater.State.ReadyToInstall)
    }

    @Test
    fun downloadRejectsSha256MismatchAndCleansUpTempFile() {
        val fakeApk = ByteArray(4096) { 0x11 }.apply {
            this[0] = 0x50; this[1] = 0x4B; this[2] = 0x03; this[3] = 0x04
        }
        val wrongSha = "0".repeat(64)
        val srv = startServer {
            mapOf(
                "/apk" to {
                    Response(200, "OK", mapOf("Content-Type" to "application/octet-stream"), fakeApk)
                }
            )
        }
        val updater = AppUpdater(
            cacheDir = tempDir,
            currentVersionCode = 14,
            currentVersionName = "2.0.14",
            apiUrl = "$srv/releases/latest",
            minApkBytes = 1024L
        )
        val release = AppUpdater.ReleaseInfo(
            versionCode = 15,
            versionName = "2.0.15",
            tag = "v1.0.15",
            downloadUrl = "$srv/apk",
            apkName = "copilot-1.0.15.apk",
            apkSize = fakeApk.size.toLong(),
            sha256 = wrongSha,
            releaseNotes = "",
            fw = null,
            fwBuild = null
        )
        updater.downloadSync(release)
        val err = updater.state as? AppUpdater.State.Error
        assertNotNull("Expected Error state, got ${updater.state}", err)
        assertTrue(err!!.message.contains("SHA-256"))
        assertEquals(release, err.release)
        assertFalse(File(tempDir, ApkUpdateProvider.RELATIVE_PATH).exists())
        assertFalse(File(tempDir, "${ApkUpdateProvider.RELATIVE_PATH}.part").exists())
    }

    @Test
    fun upToDateCheckCleansStaleCachedApkAndSilentCheckPreservesStateOnError() {
        val stale = File(tempDir, ApkUpdateProvider.RELATIVE_PATH).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        }
        assertTrue(stale.isFile)

        var returnError = false
        val srv = startServer { baseUrl ->
            mapOf(
                "/releases/latest" to {
                    if (returnError) {
                        Response(500, "Internal Server Error")
                    } else {
                        jsonResponse(
                            200,
                            """
                            {
                              "tag_name": "v1.0.15",
                              "assets": [
                                {"name": "copilot-1.0.15.apk", "browser_download_url": "$baseUrl/a.apk", "size": 2048},
                                {"name": "version.json", "browser_download_url": "$baseUrl/version.json", "size": 64}
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                },
                "/version.json" to {
                    jsonResponse(200, """{"versionCode": 15, "versionName": "2.0.15"}""")
                }
            )
        }

        val updater = AppUpdater(
            cacheDir = tempDir,
            currentVersionCode = 15,
            currentVersionName = "2.0.15",
            apiUrl = "$srv/releases/latest",
            minApkBytes = 1024L
        )
        assertTrue("GitHub answered", updater.checkSync(silent = false))
        assertTrue(updater.state is AppUpdater.State.UpToDate)
        assertFalse("Stale APK should be removed when already up to date", stale.exists())

        returnError = true
        assertFalse("no answer, so ask again soon", updater.checkSync(silent = true))
        assertTrue("Silent check must not clobber UpToDate on network error", updater.state is AppUpdater.State.UpToDate)

        updater.checkSync(silent = false)
        assertTrue("Interactive check must surface Error", updater.state is AppUpdater.State.Error)
    }

    @Test
    fun stateSummaryReturnsReadableNonObfuscatedStrings() {
        val rel = AppUpdater.ReleaseInfo(
            versionCode = 17,
            versionName = "2.0.17",
            tag = "v1.0.17",
            downloadUrl = "https://example.com/a.apk",
            apkName = "copilot-1.0.17.apk",
            apkSize = 1_100_000L,
            sha256 = null,
            releaseNotes = "",
            fw = null,
            fwBuild = null
        )
        assertEquals("idle", AppUpdater.State.Idle.summary())
        assertEquals("checking", AppUpdater.State.Checking.summary())
        assertEquals("up to date (2.0.16)", AppUpdater.State.UpToDate("2.0.16", 0L).summary())
        assertEquals("available (2.0.17)", AppUpdater.State.Available(rel).summary())
        assertEquals("downloading 42%", AppUpdater.State.Downloading(rel, 420L, 1000L, 0.42f).summary())
        assertEquals("ready (2.0.17)", AppUpdater.State.ReadyToInstall(rel, tempDir).summary())
        assertEquals("error (network down)", AppUpdater.State.Error("network down").summary())
    }

    private fun startServer(routesBuilder: (String) -> Map<String, () -> Response>): String {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        val baseUrl = "http://127.0.0.1:${ss.localPort}"
        val routes = routesBuilder(baseUrl)
        Thread({
            while (!ss.isClosed) {
                val sock = try {
                    ss.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    continue
                }
                sock.use { s ->
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                    val reqLine = reader.readLine() ?: return@use
                    while (true) {
                        val h = reader.readLine()
                        if (h.isNullOrEmpty()) break
                    }
                    val path = reqLine.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
                    val resp = routes[path]?.invoke() ?: Response(404, "Not Found")
                    val out = s.getOutputStream()
                    val head = buildString {
                        append("HTTP/1.1 ").append(resp.code).append(' ').append(resp.reason).append("\r\n")
                        append("Content-Length: ").append(resp.body.size).append("\r\n")
                        append("Connection: close\r\n")
                        for ((k, v) in resp.headers) {
                            append(k).append(": ").append(v).append("\r\n")
                        }
                        append("\r\n")
                    }
                    out.write(head.toByteArray(Charsets.US_ASCII))
                    if (resp.body.isNotEmpty()) out.write(resp.body)
                    out.flush()
                }
            }
        }, "ota-test-http").apply {
            isDaemon = true
            start()
        }
        return baseUrl
    }

    private fun jsonResponse(code: Int, body: String): Response =
        Response(code, if (code == 200) "OK" else "Error", mapOf("Content-Type" to "application/json"), body.toByteArray(Charsets.UTF_8))

    private fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256").digest(bytes)
        return md.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
    }
}
