package com.copilot.amaze.ui

import com.copilot.amaze.engine.Hub
import com.copilot.amaze.web.PhoneServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Starts the phone web server and exercises every endpoint over real sockets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneServerTest {
    private fun req(path: String, cookie: String? = null, post: String? = null): Triple<Int, String, Map<String, List<String>>> {
        val c = URL("http://127.0.0.1:${PhoneServer.PORT}$path").openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        cookie?.let { c.setRequestProperty("Cookie", it) }
        if (post != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.outputStream.use { it.write(post.toByteArray()) }
        }
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        return Triple(code, body, c.headerFields.filterKeys { it != null })
    }

    @Test
    fun endpoints() {
        assumeTrue(System.getProperty("screenshots") == "1")
        Hub.resetForTest()
        val app = RuntimeEnvironment.getApplication()
        val engine = Hub.engine(app)
        engine.testSnapshot = DemoReplay(app).at(268.0)
        val server = PhoneServer(engine)
        server.start()
        val out = File(System.getProperty("screenshotDir"), "web").apply { mkdirs() }
        try {
            val pin = PhoneServer.pin(engine)
            val (c0, login, _) = req("/")
            assertEquals(200, c0); assertTrue(login.contains("Enter the PIN"))
            File(out, "login.html").writeText(login)
            assertEquals(401, req("/api/all").first)
            assertTrue(req("/login", post = "pin=0000x").second.contains("Wrong PIN"))
            val (c1, _, h1) = req("/login", post = "pin=$pin")
            assertEquals(303, c1)
            val cookie = h1["Set-Cookie"]!!.first().substringBefore(';')
            val (c2, page, _) = req("/", cookie)
            assertEquals(200, c2); assertTrue(page.contains("Recent drives"))
            File(out, "index.html").writeText(page)
            val (c3, json, _) = req("/api/all", cookie)
            assertEquals(200, c3)
            File(out, "api.json").writeText(json)
            val o = org.json.JSONObject(json)
            assertTrue(o.getJSONObject("trip").has("km"))
            assertTrue(req("/report.txt", cookie).second.contains("ENGINE CODES"))
            assertTrue(req("/trips.csv", cookie).second.startsWith("start_ms"))
            assertEquals(404, req("/logs/../../secret", cookie).first)
            // 5 wrong PINs lock the login for a minute
            repeat(5) { req("/login", post = "pin=9999x") }
            assertEquals(429, req("/login", post = "pin=$pin").first)
        } finally {
            server.stop()
            engine.testSnapshot = null
        }
    }
}
