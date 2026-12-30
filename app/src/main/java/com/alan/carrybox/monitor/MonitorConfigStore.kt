package com.alan.carrybox.monitor

import android.content.Context

/**
 * Persists user-controlled monitoring and push configuration in MODE_PRIVATE SharedPreferences.
 *
 * Defaults:
 * - monitoringEnabled = false (requires explicit user opt-in + Accessibility permission)
 * - push.enabled = false (active server push is OFF by default)
 */
object MonitorConfigStore {

    private const val PREFS_NAME = "carrybox_monitor_prefs"

    private const val KEY_MONITORING_ENABLED = "monitoring_enabled"
    private const val KEY_THROTTLE_MS = "monitor_throttle_ms"
    private const val KEY_DEDUPE_WINDOW_MS = "monitor_dedupe_window_ms"
    private const val KEY_MAX_RECORDS = "monitor_max_records"
    private const val KEY_RETENTION_DAYS = "monitor_retention_days"
    private const val KEY_FILTER_EMPTY_TITLE = "monitor_filter_empty_title"

    private const val KEY_PUSH_ENABLED = "push_enabled"
    private const val KEY_PUSH_URL = "push_endpoint_url"
    private const val KEY_PUSH_HEADER_NAME = "push_auth_header_name"
    private const val KEY_PUSH_HEADER_PREFIX = "push_auth_header_prefix"
    private const val KEY_PUSH_TOKEN = "push_auth_token"
    private const val KEY_PUSH_INTERVAL_SEC = "push_interval_seconds"
    private const val KEY_PUSH_BATCH_SIZE = "push_batch_size"
    private const val KEY_PUSH_ALLOW_HTTP = "push_allow_insecure_http"

    fun getMonitorConfig(context: Context): MonitorConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return MonitorConfig(
            monitoringEnabled = prefs.getBoolean(KEY_MONITORING_ENABLED, false),
            throttleMs = prefs.getLong(KEY_THROTTLE_MS, MonitorConfig.DEFAULT_THROTTLE_MS),
            dedupeWindowMs = prefs.getLong(KEY_DEDUPE_WINDOW_MS, MonitorConfig.DEFAULT_DEDUPE_WINDOW_MS),
            maxRecords = prefs.getInt(KEY_MAX_RECORDS, MonitorConfig.DEFAULT_MAX_RECORDS),
            retentionDays = prefs.getInt(KEY_RETENTION_DAYS, MonitorConfig.DEFAULT_RETENTION_DAYS),
            filterEmptyTitle = prefs.getBoolean(KEY_FILTER_EMPTY_TITLE, true)
        ).sanitized()
    }

    fun saveMonitorConfig(context: Context, config: MonitorConfig) {
        val safe = config.sanitized()
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_MONITORING_ENABLED, safe.monitoringEnabled)
            .putLong(KEY_THROTTLE_MS, safe.throttleMs)
            .putLong(KEY_DEDUPE_WINDOW_MS, safe.dedupeWindowMs)
            .putInt(KEY_MAX_RECORDS, safe.maxRecords)
            .putInt(KEY_RETENTION_DAYS, safe.retentionDays)
            .putBoolean(KEY_FILTER_EMPTY_TITLE, safe.filterEmptyTitle)
            .apply()
    }

    fun setMonitoringEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_MONITORING_ENABLED, enabled).apply()
    }

    fun getPushConfig(context: Context): PushConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return PushConfig(
            enabled = prefs.getBoolean(KEY_PUSH_ENABLED, false),
            endpointUrl = prefs.getString(KEY_PUSH_URL, "") ?: "",
            authHeaderName = prefs.getString(KEY_PUSH_HEADER_NAME, PushConfig.DEFAULT_AUTH_HEADER_NAME)
                ?: "",
            authHeaderPrefix = prefs.getString(KEY_PUSH_HEADER_PREFIX, PushConfig.DEFAULT_AUTH_HEADER_PREFIX)
                ?: "",
            intervalSeconds = prefs.getInt(KEY_PUSH_INTERVAL_SEC, PushConfig.DEFAULT_INTERVAL_SECONDS),
            batchSize = prefs.getInt(KEY_PUSH_BATCH_SIZE, PushConfig.DEFAULT_BATCH_SIZE),
            allowInsecureHttp = prefs.getBoolean(KEY_PUSH_ALLOW_HTTP, false)
        ).sanitized()
    }

    fun savePushConfig(context: Context, config: PushConfig) {
        val safe = config.sanitized()
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_PUSH_ENABLED, safe.enabled)
            .putString(KEY_PUSH_URL, safe.endpointUrl)
            .putString(KEY_PUSH_HEADER_NAME, safe.authHeaderName)
            .putString(KEY_PUSH_HEADER_PREFIX, safe.authHeaderPrefix)
            .putInt(KEY_PUSH_INTERVAL_SEC, safe.intervalSeconds)
            .putInt(KEY_PUSH_BATCH_SIZE, safe.batchSize)
            .putBoolean(KEY_PUSH_ALLOW_HTTP, safe.allowInsecureHttp)
            .apply()
    }

    fun getPushToken(context: Context): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_PUSH_TOKEN, null)?.trim()?.ifEmpty { null }
    }

    fun savePushToken(context: Context, token: String?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val clean = token?.trim().orEmpty()
        if (clean.isEmpty()) {
            prefs.edit().remove(KEY_PUSH_TOKEN).apply()
        } else {
            prefs.edit().putString(KEY_PUSH_TOKEN, clean).apply()
        }
    }

    fun hasPushToken(context: Context): Boolean {
        return !getPushToken(context).isNullOrEmpty()
    }

    private const val KEY_PREVIEW_LIMIT = "preview_recent_limit"
    const val DEFAULT_PREVIEW_LIMIT = 10

    fun getPreviewLimit(context: Context): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_PREVIEW_LIMIT, DEFAULT_PREVIEW_LIMIT).coerceIn(1, 200)
    }

    fun setPreviewLimit(context: Context, limit: Int) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_PREVIEW_LIMIT, limit.coerceIn(1, 200)).apply()
    }

    fun clearPushToken(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_PUSH_TOKEN).apply()
    }
}
