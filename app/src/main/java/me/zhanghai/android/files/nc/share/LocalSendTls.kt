package me.zhanghai.android.files.nc.share

import android.content.Context
import android.os.Build
import me.zhanghai.android.files.nc.tv.TvUi
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class LocalSendIdentity(
    val certificate: X509Certificate,
    val privateKey: PrivateKey,
    val fingerprint: String, // 64-char lowercase SHA-256 hex of certificate.encoded
    val serverSslContext: SSLContext
) {
    val shortCode: String get() = fingerprint.take(8).uppercase(Locale.ROOT)

    fun createClientSslContext(expectedFingerprint: String?): SSLContext =
        LocalSendTls.createClientSslContext(expectedFingerprint)
}

object LocalSendTls {
    private const val RSA_KEY_SIZE = 2048
    private const val CERT_VALIDITY_MILLIS = 10L * 365L * 24L * 60L * 60L * 1000L
    private const val CLOCK_SKEW_MILLIS = 60_000L
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    internal fun createClientSslContext(expectedFingerprint: String?): SSLContext {
        val normalizedExpected = expectedFingerprint?.trim()?.lowercase(Locale.ROOT)
        val expectedBytes = normalizedExpected?.toByteArray(Charsets.US_ASCII)
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client authentication is not supported")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) {
                    throw CertificateException("Empty server certificate chain")
                }
                val leaf = chain[0]
                if (expectedBytes != null) {
                    val actualBytes = fingerprintOf(leaf).toByteArray(Charsets.US_ASCII)
                    if (!MessageDigest.isEqual(actualBytes, expectedBytes)) {
                        throw CertificateException("LocalSend peer certificate fingerprint mismatch")
                    }
                } else {
                    leaf.checkValidity()
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        }
    }

    fun createEphemeralIdentity(): LocalSendIdentity {
        val random = SecureRandom()
        val keyPairGenerator = KeyPairGenerator.getInstance("RSA")
        keyPairGenerator.initialize(RSA_KEY_SIZE, random)
        val keyPair = keyPairGenerator.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - CLOCK_SKEW_MILLIS)
        val notAfter = Date(now + CERT_VALIDITY_MILLIS)
        val serial = BigInteger(128, random).abs().max(BigInteger.ONE)
        val subject = X500Name("CN=LocalSend")

        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            keyPair.public
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)
        val certHolder = certBuilder.build(signer)
        val certificate = JcaX509CertificateConverter().getCertificate(certHolder)

        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())
        keyStore.load(null, null)
        val password = CharArray(0)
        keyStore.setKeyEntry("localsend", keyPair.private, password, arrayOf(certificate))

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, password)

        val serverSslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, random)
        }

        val fingerprint = fingerprintOf(certificate)
        return LocalSendIdentity(
            certificate = certificate,
            privateKey = keyPair.private,
            fingerprint = fingerprint,
            serverSslContext = serverSslContext
        )
    }

    fun fingerprintOf(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    fun createDeviceInfo(
        context: Context,
        alias: String,
        port: Int,
        fingerprint: String
    ): LocalSendDeviceInfo = LocalSendDeviceInfo(
        alias = alias,
        version = LOCALSEND_PROTOCOL_VERSION,
        deviceModel = Build.MODEL?.takeIf { it.isNotBlank() },
        deviceType = if (TvUi.isTv(context)) "desktop" else "mobile",
        fingerprint = fingerprint,
        port = port,
        protocol = "https",
        download = false
    )
}
