package com.alan.carrybox.monitor

import android.content.Context

/**
 * Manages the user toggle for local Tasker query/ack interfaces.
 *
 * Enabled by default without requiring any extra access key or encryption secret;
 * users can still toggle Tasker read/ack access off in CarryBox settings at any time.
 */
object TaskerAuthManager {

    private const val PREFS_NAME = "carrybox_monitor_prefs"
    private const val KEY_TASKER_QUERY_ENABLED = "tasker_query_enabled"

    fun isTaskerQueryEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_TASKER_QUERY_ENABLED, true)
    }

    fun setTaskerQueryEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_TASKER_QUERY_ENABLED, enabled).apply()
    }

    /**
     * Checks whether local Tasker queries/acks are enabled. No access key is required.
     */
    fun verifyRequest(context: Context, @Suppress("UNUSED_PARAMETER") providedKey: String? = null): Boolean {
        return isTaskerQueryEnabled(context)
    }
}
