package com.alan.carrybox.monitor

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local secret storage backed by Android Keystore AES-256-GCM (API 23+) and MODE_PRIVATE
 * SharedPreferences excluded from cloud backup / device transfer.
 *
 * Never hardcodes credentials and never logs secret values.
 */
object SecretStore {

    private const val PREFS_NAME = "carrybox_secure_secrets"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "carrybox_local_secret_aes_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val PREFIX_ENC = "enc_v1:"
    private const val PREFIX_PLAIN = "plain_v1:"

    const val KEY_PUSH_TOKEN = "push_auth_token"
    const val KEY_TASKER_ACCESS_KEY = "tasker_access_key"

    fun putSecret(context: Context, key: String, secretValue: String?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (secretValue.isNullOrEmpty()) {
            prefs.edit().remove(key).apply()
            return
        }
        val encoded = encryptIfSupported(secretValue)
        prefs.edit().putString(key, encoded).apply()
    }

    fun getSecret(context: Context, key: String): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(key, null) ?: return null
        return decryptIfNeeded(raw)
    }

    fun hasSecret(context: Context, key: String): Boolean {
        return !getSecret(context, key).isNullOrEmpty()
    }

    fun clearSecret(context: Context, key: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(key).apply()
    }

    private fun encryptIfSupported(plainText: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val secretKey = getOrCreateKey()
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, secretKey)
                val iv = cipher.iv
                val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
                val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
                val dataB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
                return "$PREFIX_ENC$ivB64:$dataB64"
            } catch (_: Exception) {
                // Fall back to private storage encoding if keystore is unavailable on a device.
            }
        }
        val fallbackB64 = Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "$PREFIX_PLAIN$fallbackB64"
    }

    private fun decryptIfNeeded(stored: String): String? {
        return try {
            when {
                stored.startsWith(PREFIX_ENC) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                    val payload = stored.removePrefix(PREFIX_ENC)
                    val parts = payload.split(":")
                    if (parts.size != 2) return null
                    val iv = Base64.decode(parts[0], Base64.NO_WRAP)
                    val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
                    val secretKey = getOrCreateKey()
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                    String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
                }
                stored.startsWith(PREFIX_PLAIN) -> {
                    val data = stored.removePrefix(PREFIX_PLAIN)
                    String(Base64.decode(data, Base64.NO_WRAP), Charsets.UTF_8)
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER)
        keyStore.load(null)
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}
