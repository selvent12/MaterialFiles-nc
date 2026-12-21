/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where the encrypted values are kept. */
interface SecretStorage {
    fun get(name: String): String?
    /** [value] null removes it. */
    fun set(name: String, value: String?)
}

/** Encrypts tokens with AES-256-GCM. The name is authenticated too, so values cannot be swapped. */
class SecretStore(private val storage: SecretStorage, private val key: () -> SecretKey) {
    fun has(name: String): Boolean = storage.get(name) != null

    /** @return null if there is none, or if it can no longer be decrypted (the key is gone) */
    fun get(name: String): String? {
        val parts = storage.get(name)?.split(':') ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, parts[0].hexToBytes())
            )
            cipher.updateAAD(name.toByteArray())
            String(cipher.doFinal(parts[1].hexToBytes()), Charsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: RuntimeException) {
            // Malformed value, or java.security.ProviderException from a broken keystore.
            null
        }
    }

    @Throws(GeneralSecurityException::class)
    fun set(name: String, value: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The IV is chosen by the cipher, as Android Keystore requires.
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray())
        val encrypted = cipher.doFinal(value.toByteArray())
        storage.set(name, cipher.iv.toHex() + ":" + encrypted.toHex())
    }

    fun remove(name: String) {
        storage.set(name, null)
    }

    companion object {
        const val GLOBAL_TOKEN = "global"

        fun repoToken(repoId: String): String = "repo:$repoId"

        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
    }
}

/**
 * The key never leaves Android Keystore. The preferences are never backed up: the manifest and
 * data_extraction_rules.xml exclude all data of the app.
 */
object KeystoreSecretStore {
    private const val PREFS_NAME = "nc_github_secrets"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "nc_github_tokens"

    fun create(context: Context): SecretStore {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return SecretStore(PreferencesStorage(prefs), ::getOrCreateKey)
    }

    private class PreferencesStorage(private val prefs: SharedPreferences) : SecretStorage {
        override fun get(name: String): String? = prefs.getString(name, null)

        override fun set(name: String, value: String?) {
            prefs.edit().putString(name, value).apply()
        }
    }

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generateKey()
        }
    }
}
