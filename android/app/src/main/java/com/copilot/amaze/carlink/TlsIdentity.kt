package com.copilot.amaze.carlink

import com.copilot.amaze.core.SafeFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * The head unit's TLS identity: an EC P-256 key and a self-signed certificate,
 * made once and kept in the app's private files (`tls.key`, `tls.crt`). Phones pin
 * the certificate's SHA-256 at pairing; there is no CA. Pure JVM, so the same code
 * runs in unit tests.
 */
class TlsIdentity private constructor(val key: PrivateKey, val cert: X509Certificate) {

    /** Lower-case hex SHA-256 of the certificate (what phones pin). */
    val sha256: String = PhoneRegistry.hex(MessageDigest.getInstance("SHA-256").digest(cert.encoded))

    fun sslContext(): SSLContext {
        val pass = "carlink".toCharArray()
        val ks = try { KeyStore.getInstance("PKCS12") } catch (_: Exception) { KeyStore.getInstance(KeyStore.getDefaultType()) }
        ks.load(null, null)
        ks.setKeyEntry("hu", key, pass, arrayOf(cert))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, pass)
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
    }

    companion object {
        /** Loads the identity from [dir], making it the first time. */
        fun loadOrCreate(dir: File, commonName: String): TlsIdentity {
            dir.mkdirs()
            val keyFile = File(dir, "tls.key")
            val crtFile = File(dir, "tls.crt")
            try {
                if (keyFile.exists() && crtFile.exists()) {
                    val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                    val cert = CertificateFactory.getInstance("X.509").generateCertificate(crtFile.inputStream()) as X509Certificate
                    return TlsIdentity(key, cert)
                }
            } catch (_: Exception) {
                // Unreadable: make a new one (phones will need to pair again).
            }
            val id = create(commonName)
            SafeFile.write(keyFile, id.key.encoded, SafeFile.ANY)
            SafeFile.write(crtFile, id.cert.encoded, SafeFile.ANY)
            return id
        }

        fun create(commonName: String, now: Long = System.currentTimeMillis()): TlsIdentity {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            val kp = kpg.generateKeyPair()
            val serial = ByteArray(16).also { SecureRandom().nextBytes(it) }
            serial[0] = (serial[0].toInt() and 0x7f).toByte()
            val name = seq(set(seq(oid(OID_CN), utf8(commonName.take(60)))))
            val tbs = seq(
                integer(BigInteger(serial)),
                ALG_ECDSA_SHA256,
                name,
                seq(utcTime(now - 86_400_000L), generalizedTime(NOT_AFTER)),
                name,
                kp.public.encoded            // SubjectPublicKeyInfo, already DER
            )
            val sig = Signature.getInstance("SHA256withECDSA").run {
                initSign(kp.private)
                update(tbs)
                sign()
            }
            val der = seq(tbs, ALG_ECDSA_SHA256, bitString(sig))
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
            return TlsIdentity(kp.private, cert)
        }

        // ---------------------------------------------------------- minimal DER

        private const val OID_CN = "2.5.4.3"
        private const val NOT_AFTER = "20991231235959Z"
        private val ALG_ECDSA_SHA256 = seq(oid("1.2.840.10045.4.3.2"))

        private fun tlv(tag: Int, body: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val n = body.size
            when {
                n < 0x80 -> out.write(n)
                n < 0x100 -> { out.write(0x81); out.write(n) }
                n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xff) }
                else -> { out.write(0x83); out.write(n shr 16); out.write((n shr 8) and 0xff); out.write(n and 0xff) }
            }
            out.write(body)
            return out.toByteArray()
        }

        private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
        private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })
        private fun integer(v: BigInteger) = tlv(0x02, v.toByteArray())
        private fun utf8(s: String) = tlv(0x0c, s.toByteArray(Charsets.UTF_8))
        private fun bitString(b: ByteArray) = tlv(0x03, byteArrayOf(0) + b)

        private fun utcTime(ms: Long) = tlv(0x17, fmt("yyMMddHHmmss'Z'", ms).toByteArray(Charsets.US_ASCII))
        private fun generalizedTime(s: String) = tlv(0x18, s.toByteArray(Charsets.US_ASCII))

        private fun fmt(p: String, ms: Long) = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        private fun oid(dotted: String): ByteArray {
            val parts = dotted.split('.').map { it.toLong() }
            val out = ByteArrayOutputStream()
            out.write((parts[0] * 40 + parts[1]).toInt())
            for (p in parts.drop(2)) {
                var v = p
                val stack = ArrayList<Int>()
                stack += (v and 0x7f).toInt()
                v = v shr 7
                while (v > 0) {
                    stack += ((v and 0x7f) or 0x80).toInt()
                    v = v shr 7
                }
                for (b in stack.reversed()) out.write(b)
            }
            return tlv(0x06, out.toByteArray())
        }
    }
}
