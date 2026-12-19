/*
 * nc fork: TOFU (Trust On First Use) pin store for local-network SFTP host keys and self-signed
 * FTPS certificates.
 */

package me.zhanghai.android.files.nc.net

import android.content.Context
import android.content.SharedPreferences
import me.zhanghai.android.files.app.application
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object LanTrustStore {
    private const val PREFS_NAME = "nc_lan_trust"

    private val prefs: SharedPreferences by lazy {
        application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val defaultTrustManager: X509TrustManager? by lazy {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    }

    fun createSshHostKeyVerifier(host: String, port: Int): HostKeyVerifier {
        val prefKey = "sftp:$host:$port"
        return object : HostKeyVerifier {
            override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                val fingerprint = sha256Hex(key.encoded)
                synchronized(this@LanTrustStore) {
                    val stored = prefs.getString(prefKey, null)
                    if (stored == null) {
                        prefs.edit().putString(prefKey, fingerprint).apply()
                        return true
                    }
                    return stored == fingerprint
                }
            }

            override fun findExistingAlgorithms(hostname: String, port: Int): List<String> =
                emptyList()
        }
    }

    fun createFtpTrustManager(host: String, port: Int): X509TrustManager {
        val prefKey = "ftps:$host:$port"
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {
                val defaultTm = defaultTrustManager
                    ?: throw CertificateException("No default X509TrustManager")
                defaultTm.checkClientTrusted(chain, authType)
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) {
                    throw CertificateException("Empty server certificate chain")
                }
                val defaultTm = defaultTrustManager
                if (defaultTm != null) {
                    try {
                        defaultTm.checkServerTrusted(chain, authType)
                        return
                    } catch (_: CertificateException) {
                        // Fall through to TOFU for self-signed LAN certificates.
                    }
                }
                val leaf = chain[0]
                leaf.checkValidity()
                val fingerprint = sha256Hex(leaf.encoded)
                synchronized(this@LanTrustStore) {
                    val stored = prefs.getString(prefKey, null)
                    if (stored == null) {
                        prefs.edit().putString(prefKey, fingerprint).apply()
                    } else if (stored != fingerprint) {
                        throw CertificateException("Server certificate changed for $host:$port")
                    }
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                defaultTrustManager?.acceptedIssuers ?: emptyArray()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
