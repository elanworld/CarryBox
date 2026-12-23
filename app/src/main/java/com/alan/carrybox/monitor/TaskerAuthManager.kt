package com.alan.carrybox.monitor

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Manages authentication for Tasker query interfaces.
 *
 * Deny-by-default: Tasker interfaces will reject requests unless the user explicitly enables
 * Tasker query access in CarryBox, generates/configures a local key (never hardcoded in source),
 * and supplies the matching key in the Tasker action.
 */
object TaskerAuthManager {

    private const val PREFS_NAME = "carrybox_monitor_prefs"
    private const val KEY_TASKER_QUERY_ENABLED = "tasker_query_enabled"
    private const val KEY_LENGTH_BYTES = 24

    fun isTaskerQueryEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_TASKER_QUERY_ENABLED, false)
    }

    fun setTaskerQueryEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_TASKER_QUERY_ENABLED, enabled).apply()
    }

    fun hasAccessKey(context: Context): Boolean {
        return SecretStore.hasSecret(context, SecretStore.KEY_TASKER_ACCESS_KEY)
    }

    fun getAccessKey(context: Context): String? {
        return SecretStore.getSecret(context, SecretStore.KEY_TASKER_ACCESS_KEY)
    }

    fun generateAndSaveNewAccessKey(context: Context): String {
        val key = generateRandomHexKey(KEY_LENGTH_BYTES)
        SecretStore.putSecret(context, SecretStore.KEY_TASKER_ACCESS_KEY, key)
        return key
    }

    fun clearAccessKey(context: Context) {
        SecretStore.clearSecret(context, SecretStore.KEY_TASKER_ACCESS_KEY)
        setTaskerQueryEnabled(context, false)
    }

    /**
     * Verifies both that Tasker query access is explicitly enabled and that the provided key
     * matches the locally stored key using constant-time comparison.
     */
    fun verifyRequest(context: Context, providedKey: String?): Boolean {
        if (!isTaskerQueryEnabled(context)) return false
        val expectedKey = getAccessKey(context)
        return verifyKeyConstantTime(expectedKey, providedKey)
    }

    /**
     * Pure constant-time key verification helper (unit-testable on JVM).
     */
    fun verifyKeyConstantTime(expectedKey: String?, providedKey: String?): Boolean {
        if (expectedKey.isNullOrBlank() || providedKey.isNullOrBlank()) return false
        val expectedBytes = expectedKey.trim().toByteArray(Charsets.UTF_8)
        val providedBytes = providedKey.trim().toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(expectedBytes, providedBytes)
    }

    /**
     * Generates a cryptographically strong random hex key (pure JVM compatible).
     */
    fun generateRandomHexKey(numBytes: Int = KEY_LENGTH_BYTES): String {
        val safeBytes = numBytes.coerceAtLeast(16)
        val bytes = ByteArray(safeBytes)
        SecureRandom().nextBytes(bytes)
        val hexChars = "0123456789abcdef"
        val sb = StringBuilder(safeBytes * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(hexChars[v ushr 4])
            sb.append(hexChars[v and 0x0F])
        }
        return sb.toString()
    }
}
