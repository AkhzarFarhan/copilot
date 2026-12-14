package com.copilot.amaze.carlink

import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Pairing on the head unit: "Pair a phone" opens a window with a 6-digit code;
 * the phone sends the code; the driver then taps Allow or Deny on the head unit.
 * Three wrong codes lock pairing for 60 s. Pure, thread-safe.
 */
class PairingGate(
    private val clock: () -> Long,
    private val newCode: () -> String = ::randomCode
) {
    enum class Check { OK, WRONG, LOCKED, CLOSED }

    /** A phone that typed the right code and is waiting for Allow or Deny. */
    class Request(val phoneName: String, val at: Long) {
        internal val latch = CountDownLatch(1)
        @Volatile internal var allowed = false
    }

    @Volatile var code: String? = null; private set
    private var openUntil = 0L
    private var wrong = 0
    private var lockedUntil = 0L
    @Volatile var pending: Request? = null; private set

    val isOpen: Boolean get() = code != null && clock() < openUntil

    /** Seconds left in the window, 0 when closed. */
    val secondsLeft: Int get() = if (code == null) 0 else ((openUntil - clock()) / 1000).toInt().coerceAtLeast(0)

    @Synchronized fun open(windowMs: Long = WINDOW_MS): String {
        val c = newCode()
        code = c
        openUntil = clock() + windowMs
        wrong = 0
        return c
    }

    @Synchronized fun close() {
        code = null
        openUntil = 0
        pending?.let { it.allowed = false; it.latch.countDown() }
        pending = null
    }

    /** Seconds until a locked gate accepts codes again (0 when not locked). */
    @Synchronized fun lockLeftS(): Int = ((lockedUntil - clock() + 999) / 1000).toInt().coerceAtLeast(0)

    @Synchronized fun check(given: String?): Check {
        val now = clock()
        if (now < lockedUntil) return Check.LOCKED
        val c = code
        if (c == null || now >= openUntil) return Check.CLOSED
        val digits = given?.filter { it.isDigit() } ?: ""
        if (digits == c) {
            wrong = 0
            return Check.OK
        }
        wrong++
        if (wrong >= MAX_WRONG) {
            wrong = 0
            lockedUntil = now + LOCK_MS
            return Check.LOCKED
        }
        return Check.WRONG
    }

    /**
     * Blocks the connection's thread until the driver taps Allow or Deny, or
     * [timeoutMs] passes (Deny).
     */
    fun await(phoneName: String, timeoutMs: Long = DECIDE_MS): Boolean {
        val r = Request(phoneName, clock())
        synchronized(this) {
            pending?.let { it.allowed = false; it.latch.countDown() }
            pending = r
        }
        val decided = r.latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        synchronized(this) {
            if (pending === r) pending = null
            if (decided && r.allowed) {
                code = null
                openUntil = 0
            }
        }
        return decided && r.allowed
    }

    /** From the head unit's Allow / Deny buttons. */
    fun decide(r: Request, allow: Boolean) {
        r.allowed = allow
        r.latch.countDown()
    }

    companion object {
        const val WINDOW_MS = 120_000L
        const val DECIDE_MS = 60_000L
        const val LOCK_MS = 60_000L
        const val MAX_WRONG = 3
        private val rnd = SecureRandom()

        fun randomCode(): String = String.format(java.util.Locale.US, "%06d", rnd.nextInt(1_000_000))
    }
}
