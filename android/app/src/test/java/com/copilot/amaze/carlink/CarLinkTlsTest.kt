package com.copilot.amaze.carlink

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** The real server over real TLS on localhost, as the phone will talk to it. */
class CarLinkTlsTest {
    @get:Rule val tmp = TemporaryFolder()
    private var server: CarLinkServer? = null

    @After fun stop() { server?.stop() }

    private class Client(port: Int) {
        var cert: X509Certificate? = null
        val socket: SSLSocket
        val reader: BufferedReader

        init {
            val pin = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String?) { cert = chain[0] }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(pin), null) }
            socket = ctx.socketFactory.createSocket("127.0.0.1", port) as SSLSocket
            socket.soTimeout = 10_000
            socket.startHandshake()
            reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
        }

        fun send(o: JSONObject) = sendRaw(o.toString())
        fun sendRaw(s: String) { socket.outputStream.write((s + "\n").toByteArray()); socket.outputStream.flush() }
        fun read(): JSONObject = JSONObject(reader.readLine())
    }

    private fun startServer(identity: TlsIdentity): Pair<Int, SyncJournal> {
        val dir = tmp.newFolder()
        val journal = SyncJournal(dir)
        val phones = PhoneRegistry(dir) { "tok-a" }
        phones.add("Pixel", 1)
        journal.put(CarLink.service("oil", 1765660000000, 40730.0))
        val gate = PairingGate({ 0L })
        val backend = object : CarLinkBackend {
            override val huId = "hu-1"
            override val huName = "Amaze Co-Pilot"
            override val version = "test"
            override fun wall() = 42L
            override fun status() = JSONObject().put("esp", false)
            override fun live(): JSONObject? = null
            override fun confirmPairing(phoneName: String) = false
            override fun onPaired(phone: PhoneRegistry.Phone) {}
        }
        val s = CarLinkServer(identity.sslContext(), { send -> CarLinkSession(backend, journal, phones, gate, send) })
        server = s
        val port = s.start(0)
        assertTrue(port > 0)
        return port to journal
    }

    @Test fun helloPullAckOverTlsWithPinnedCertificate() {
        val id = TlsIdentity.create("Amaze Co-Pilot")
        val (port, journal) = startServer(id)
        val c = Client(port)
        val seen = MessageDigest.getInstance("SHA-256").digest(c.cert!!.encoded)
        assertEquals(id.sha256, PhoneRegistry.hex(seen))

        c.send(JSONObject().put("t", "hello").put("id", 1).put("v", 1).put("token", "tok-a"))
        val w = c.read()
        assertEquals("welcome", w.getString("t"))
        assertTrue(w.getBoolean("paired"))
        assertEquals(1, w.getInt("seqHead"))

        c.send(JSONObject().put("t", "pull").put("id", 2).put("after", 0))
        val b = c.read()
        assertEquals("svc:oil:1765660000000", b.getJSONArray("items").getJSONObject(0).getString("rid"))

        c.send(JSONObject().put("t", "ack").put("id", 3).put("upTo", 1))
        assertEquals("ok", c.read().getString("t"))
        assertEquals(0, journal.size())
        c.socket.close()
    }

    @Test fun overlongLineIsRefusedAndClosed() {
        val (port, _) = startServer(TlsIdentity.create("HU"))
        val c = Client(port)
        c.sendRaw("x".repeat(CarLink.MAX_LINE_BYTES + 10))
        assertEquals("too_long", c.read().getString("code"))
        // Then the head unit hangs up (end of stream, or a reset on some stacks).
        val next = try { c.reader.readLine() } catch (_: java.io.IOException) { null }
        assertEquals(null, next)
    }

    @Test fun identityIsMadeOnceAndReloaded() {
        val dir = tmp.newFolder()
        val a = TlsIdentity.loadOrCreate(dir, "HU")
        val b = TlsIdentity.loadOrCreate(dir, "HU")
        assertEquals(a.sha256, b.sha256)
        assertNotNull(b.sslContext())
        assertEquals(64, a.sha256.length)
        b.cert.checkValidity()
        b.cert.verify(b.cert.publicKey)          // really self-signed
    }
}
