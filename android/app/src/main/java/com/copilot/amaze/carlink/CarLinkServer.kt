package com.copilot.amaze.carlink

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * The Car Link TLS server: one thread accepts, one thread per phone reads,
 * and one ticker pushes live `snap` lines. Pure JVM (java.net + javax.net.ssl).
 */
class CarLinkServer(
    private val ssl: SSLContext,
    private val newSession: (send: (JSONObject) -> Unit) -> CarLinkSession,
    private val monotonic: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private class Conn(val socket: Socket, val out: OutputStream) {
        lateinit var session: CarLinkSession
        fun send(o: JSONObject) {
            val bytes = (o.toString() + "\n").toByteArray(Charsets.UTF_8)
            synchronized(this) {
                try {
                    out.write(bytes)
                    out.flush()
                } catch (_: Exception) {
                    try { socket.close() } catch (_: Exception) { }
                }
            }
        }
    }

    @Volatile private var server: ServerSocket? = null
    private val conns = CopyOnWriteArrayList<Conn>()
    private var ticker: ScheduledExecutorService? = null

    /** The bound port, or 0 when stopped. */
    val port: Int get() = server?.localPort ?: 0
    val running: Boolean get() = server?.isClosed == false
    val connections: Int get() = conns.size
    val authedConnections: Int get() = conns.count { !it.session.closed && it.session.phone != null }
    val liveConnections: Int get() = conns.count { it.session.isLive }

    /** Starts on [wanted] (falls back to any free port when it is taken). Returns the port. */
    @Synchronized fun start(wanted: Int = CarLink.PORT): Int {
        server?.let { if (!it.isClosed) return it.localPort }
        val ss = bind(wanted) ?: bind(0) ?: run {
            com.copilot.amaze.core.Trace.log("CARLINK", "server: could not bind a port")
            return 0
        }
        com.copilot.amaze.core.Trace.log("CARLINK", "server listening on port ${ss.localPort}")
        server = ss
        Thread({ acceptLoop(ss) }, "carlink-accept").apply { isDaemon = true }.start()
        ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "carlink-live").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({
                val now = monotonic()
                for (c in conns) try { c.session.tick(now) } catch (_: Exception) { }
            }, 200, 200, TimeUnit.MILLISECONDS)
        }
        return ss.localPort
    }

    @Synchronized fun stop() {
        if (server != null) com.copilot.amaze.core.Trace.log("CARLINK", "server stopped (${conns.size} connection(s) closed)")
        try { server?.close() } catch (_: Exception) { }
        server = null
        ticker?.shutdownNow()
        ticker = null
        for (c in conns) {
            c.session.close()
            try { c.socket.close() } catch (_: Exception) { }
        }
        conns.clear()
    }

    private fun bind(port: Int): ServerSocket? = try {
        (ssl.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            reuseAddress = true
            bind(InetSocketAddress(port), 8)
            val wantedProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
            if (wantedProtocols.isNotEmpty()) enabledProtocols = wantedProtocols.toTypedArray()
        }
    } catch (_: Exception) {
        null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = try { ss.accept() } catch (_: Exception) { break }
            if (conns.size >= MAX_CONNECTIONS) {
                com.copilot.amaze.core.Trace.log("CARLINK", "refused ${s.inetAddress?.hostAddress}: $MAX_CONNECTIONS connections already")
                try { s.close() } catch (_: Exception) { }
                continue
            }
            Thread({ serve(s) }, "carlink-conn").apply { isDaemon = true }.start()
        }
    }

    private fun serve(s: Socket) {
        var conn: Conn? = null
        val peer = s.inetAddress?.hostAddress ?: "?"
        var why = "phone closed"
        com.copilot.amaze.core.Trace.log("CARLINK", "connection from $peer")
        try {
            s.soTimeout = CarLink.SILENT_DROP_MS
            s.tcpNoDelay = true
            (s as? SSLSocket)?.startHandshake()
            com.copilot.amaze.core.Trace.log("CARLINK", "$peer: TLS ok (${(s as? SSLSocket)?.session?.protocol ?: "plain"})")
            val c = Conn(s, s.getOutputStream())
            c.session = newSession(c::send)
            conn = c
            conns += c
            val input = BufferedInputStream(s.getInputStream())
            while (!c.session.closed) {
                val line = readLine(input) ?: break
                if (line === TOO_LONG) {
                    why = "line too long"
                    c.send(JSONObject().put("t", "err").put("code", "too_long"))
                    break
                }
                if (line.isNotBlank()) c.session.onLine(line.trim())
            }
        } catch (_: SocketTimeoutException) {
            // 45 s without a line (the phone pings every 15 s): drop.
            why = "silent for ${CarLink.SILENT_DROP_MS / 1000} s"
        } catch (e: Exception) {
            why = "${e.javaClass.simpleName}: ${e.message?.take(120)}"
        } finally {
            com.copilot.amaze.core.Trace.log("CARLINK", "$peer closed: $why")
            conn?.let { it.session.close(); conns.remove(it) }
            try { s.close() } catch (_: Exception) { }
        }
    }

    companion object {
        const val MAX_CONNECTIONS = 4
        private val TOO_LONG = String(charArrayOf('\u0000'))

        /** One `\n`-terminated UTF-8 line; null at end of stream; [TOO_LONG] above the cap. */
        internal fun readLine(input: InputStream, cap: Int = CarLink.MAX_LINE_BYTES): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) return buf.toString("UTF-8")
                if (buf.size() >= cap) return TOO_LONG
                buf.write(b)
            }
        }
    }
}
