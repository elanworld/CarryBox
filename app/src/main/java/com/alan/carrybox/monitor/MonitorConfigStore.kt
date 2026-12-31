package com.alan.carrybox.monitor

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File

/**
 * Persists user-controlled monitoring and push configuration in local JSON file storage
 * with automatic hot-reload and backward-compatible migration from legacy SharedPreferences.
 *
 * File path priority:
 * 1. /sdcard/CarryBox/config.json (when MANAGE_EXTERNAL_STORAGE is granted and directory is writable)
 * 2. context.getExternalFilesDir(null)/config.json (/sdcard/Android/data/com.alan.carrybox/files/config.json)
 * 3. SharedPreferences fallback only when all external paths are unavailable.
 */
object MonitorConfigStore {

    private const val PREFS_NAME = "carrybox_monitor_prefs"
    private const val PUBLIC_DIR_NAME = "CarryBox"
    private const val CONFIG_FILE_NAME = "config.json"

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
    private const val KEY_PUSH_TOKEN_FILE = "push_auth_token_file"
    private const val KEY_PUSH_INTERVAL_SEC = "push_interval_seconds"
    private const val KEY_PUSH_BATCH_SIZE = "push_batch_size"
    private const val KEY_PUSH_ALLOW_HTTP = "push_allow_insecure_http"

    private const val KEY_PREVIEW_LIMIT = "preview_recent_limit"
    const val DEFAULT_PREVIEW_LIMIT = CarryBoxConfigDocument.DEFAULT_PREVIEW_LIMIT

    @Volatile
    private var engineInstance: MonitorConfigFileEngine? = null

    private fun getEngine(context: Context): MonitorConfigFileEngine {
        val existing = engineInstance
        if (existing != null) return existing
        return synchronized(this) {
            engineInstance ?: buildAndroidEngine(context.applicationContext).also {
                engineInstance = it
            }
        }
    }

    private fun buildAndroidEngine(appContext: Context): MonitorConfigFileEngine {
        val fallbackStore = object : MonitorConfigFileEngine.FallbackConfigStore {
            override fun load(): CarryBoxConfigDocument {
                return readFromSharedPreferences(appContext) ?: CarryBoxConfigDocument().sanitized()
            }

            override fun save(document: CarryBoxConfigDocument) {
                writeToSharedPreferences(appContext, document)
            }
        }

        return MonitorConfigFileEngine(
            fileProvider = { resolveWritableConfigFile(appContext) },
            legacyReader = { readFromSharedPreferences(appContext) },
            fallbackStore = fallbackStore
        )
    }

    /**
     * Resolves the highest-priority writable config.json path:
     * 1. /sdcard/CarryBox/config.json when all-files permission is granted & writable
     * 2. context.getExternalFilesDir(null)/config.json
     * 3. null (triggers SharedPreferences fallback)
     */
    fun resolveWritableConfigFile(context: Context): File? {
        val appContext = context.applicationContext

        if (canUsePublicExternalStorage()) {
            try {
                val publicDir = File(Environment.getExternalStorageDirectory(), PUBLIC_DIR_NAME)
                if (ensureDirReadableWritable(publicDir)) {
                    return File(publicDir, CONFIG_FILE_NAME)
                }
            } catch (_: Exception) {
                // Fall through to app-specific external files directory
            }
        }

        try {
            val externalFilesDir = appContext.getExternalFilesDir(null)
            if (externalFilesDir != null && ensureDirReadableWritable(externalFilesDir)) {
                return File(externalFilesDir, CONFIG_FILE_NAME)
            }
        } catch (_: Exception) {
            // Fall through to SharedPreferences fallback
        }

        return null
    }

    fun getActiveConfigFilePath(context: Context): String {
        return getEngine(context).getActiveConfigPathDescription()
    }

    fun loadConfigDocument(context: Context, forceDiskRead: Boolean = false): CarryBoxConfigDocument {
        return getEngine(context).load(forceDiskRead = forceDiskRead)
    }

    /**
     * Forces hot reload from disk (bypassing mtime cache) and returns the active config document.
     */
    fun reloadFromDisk(context: Context): CarryBoxConfigDocument {
        val engine = getEngine(context)
        engine.invalidateCache()
        return engine.load(forceDiskRead = true)
    }

    fun injectConfig(
        context: Context,
        configJson: String? = null,
        configFilePath: String? = null,
        mode: ConfigInjectMode = ConfigInjectMode.MERGE,
        overrideAuthToken: String? = null,
        overrideAuthTokenFile: String? = null,
        overrideEndpointUrl: String? = null,
        overridePushEnabled: Boolean? = null,
        overrideMonitoringEnabled: Boolean? = null,
        overrideAllowInsecureHttp: Boolean? = null
    ): ConfigInjectionResult {
        return getEngine(context).inject(
            configJson = configJson,
            configFilePath = configFilePath,
            mode = mode,
            overrideAuthToken = overrideAuthToken,
            overrideAuthTokenFile = overrideAuthTokenFile,
            overrideEndpointUrl = overrideEndpointUrl,
            overridePushEnabled = overridePushEnabled,
            overrideMonitoringEnabled = overrideMonitoringEnabled,
            overrideAllowInsecureHttp = overrideAllowInsecureHttp
        )
    }

    fun getMonitorConfig(context: Context): MonitorConfig {
        return getEngine(context).load().monitor
    }

    fun saveMonitorConfig(context: Context, config: MonitorConfig) {
        val safe = config.sanitized()
        getEngine(context).update { current ->
            current.copy(monitor = safe)
        }
    }

    fun setMonitoringEnabled(context: Context, enabled: Boolean) {
        getEngine(context).update { current ->
            current.copy(monitor = current.monitor.copy(monitoringEnabled = enabled))
        }
    }

    fun getPushConfig(context: Context): PushConfig {
        return getEngine(context).load().push.toPushConfig()
    }

    fun savePushConfig(context: Context, config: PushConfig) {
        val safe = config.sanitized()
        getEngine(context).update { current ->
            current.copy(
                push = PushConfigDocument.fromPushConfig(safe, current.push.authToken)
            )
        }
    }

    /**
     * Returns the effective push auth token (prioritizing authTokenFile if configured and readable).
     */
    fun getPushToken(context: Context): String? {
        return getEngine(context).resolveEffectivePushToken()
    }

    /**
     * Returns the inline authToken stored directly in config.json (for settings UI editing).
     */
    fun getInlinePushToken(context: Context): String {
        return getEngine(context).load().push.authToken
    }

    fun savePushToken(context: Context, token: String?) {
        val clean = token?.trim().orEmpty()
        getEngine(context).update { current ->
            current.copy(push = current.push.copy(authToken = clean))
        }
    }

    fun hasPushToken(context: Context): Boolean {
        return !getPushToken(context).isNullOrEmpty()
    }

    fun clearPushToken(context: Context) {
        getEngine(context).update { current ->
            current.copy(
                push = current.push.copy(
                    authToken = "",
                    authTokenFile = ""
                )
            )
        }
    }

    fun getPreviewLimit(context: Context): Int {
        return getEngine(context).load().previewLimit
    }

    fun setPreviewLimit(context: Context, limit: Int) {
        val safeLimit = limit.coerceIn(1, 200)
        getEngine(context).update { current ->
            current.copy(previewLimit = safeLimit)
        }
    }

    private fun canUsePublicExternalStorage(): Boolean {
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
            return false
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    private fun ensureDirReadableWritable(dir: File): Boolean {
        if (!dir.exists() && !dir.mkdirs()) {
            return false
        }
        if (!dir.isDirectory || !dir.canRead() || !dir.canWrite()) {
            return false
        }
        // Probe actual writeability (canWrite() can be optimistic on scoped storage)
        val probe = File(dir, ".carrybox_write_probe")
        return try {
            if (probe.createNewFile() || probe.exists()) {
                probe.delete()
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun readFromSharedPreferences(context: Context): CarryBoxConfigDocument? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hasAnyLegacyKey = prefs.contains(KEY_MONITORING_ENABLED) ||
            prefs.contains(KEY_THROTTLE_MS) ||
            prefs.contains(KEY_DEDUPE_WINDOW_MS) ||
            prefs.contains(KEY_MAX_RECORDS) ||
            prefs.contains(KEY_RETENTION_DAYS) ||
            prefs.contains(KEY_FILTER_EMPTY_TITLE) ||
            prefs.contains(KEY_PUSH_ENABLED) ||
            prefs.contains(KEY_PUSH_URL) ||
            prefs.contains(KEY_PUSH_HEADER_NAME) ||
            prefs.contains(KEY_PUSH_HEADER_PREFIX) ||
            prefs.contains(KEY_PUSH_TOKEN) ||
            prefs.contains(KEY_PUSH_TOKEN_FILE) ||
            prefs.contains(KEY_PUSH_INTERVAL_SEC) ||
            prefs.contains(KEY_PUSH_BATCH_SIZE) ||
            prefs.contains(KEY_PUSH_ALLOW_HTTP) ||
            prefs.contains(KEY_PREVIEW_LIMIT)

        if (!hasAnyLegacyKey) return null

        val monitor = MonitorConfig(
            monitoringEnabled = prefs.getBoolean(KEY_MONITORING_ENABLED, false),
            throttleMs = prefs.getLong(KEY_THROTTLE_MS, MonitorConfig.DEFAULT_THROTTLE_MS),
            dedupeWindowMs = prefs.getLong(KEY_DEDUPE_WINDOW_MS, MonitorConfig.DEFAULT_DEDUPE_WINDOW_MS),
            maxRecords = prefs.getInt(KEY_MAX_RECORDS, MonitorConfig.DEFAULT_MAX_RECORDS),
            retentionDays = prefs.getInt(KEY_RETENTION_DAYS, MonitorConfig.DEFAULT_RETENTION_DAYS),
            filterEmptyTitle = prefs.getBoolean(KEY_FILTER_EMPTY_TITLE, true)
        ).sanitized()

        val push = PushConfigDocument(
            enabled = prefs.getBoolean(KEY_PUSH_ENABLED, false),
            endpointUrl = prefs.getString(KEY_PUSH_URL, "") ?: "",
            authHeaderName = prefs.getString(KEY_PUSH_HEADER_NAME, PushConfig.DEFAULT_AUTH_HEADER_NAME)
                ?: "",
            authHeaderPrefix = prefs.getString(KEY_PUSH_HEADER_PREFIX, PushConfig.DEFAULT_AUTH_HEADER_PREFIX)
                ?: "",
            authToken = prefs.getString(KEY_PUSH_TOKEN, "") ?: "",
            authTokenFile = prefs.getString(KEY_PUSH_TOKEN_FILE, "") ?: "",
            intervalSeconds = prefs.getInt(KEY_PUSH_INTERVAL_SEC, PushConfig.DEFAULT_INTERVAL_SECONDS),
            batchSize = prefs.getInt(KEY_PUSH_BATCH_SIZE, PushConfig.DEFAULT_BATCH_SIZE),
            allowInsecureHttp = prefs.getBoolean(KEY_PUSH_ALLOW_HTTP, false)
        ).sanitized()

        val previewLimit = prefs.getInt(KEY_PREVIEW_LIMIT, DEFAULT_PREVIEW_LIMIT).coerceIn(1, 200)
        return CarryBoxConfigDocument(
            schemaVersion = CarryBoxConfigDocument.CURRENT_SCHEMA_VERSION,
            monitor = monitor,
            push = push,
            previewLimit = previewLimit
        ).sanitized()
    }

    private fun writeToSharedPreferences(context: Context, doc: CarryBoxConfigDocument) {
        val safe = doc.sanitized()
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putBoolean(KEY_MONITORING_ENABLED, safe.monitor.monitoringEnabled)
            .putLong(KEY_THROTTLE_MS, safe.monitor.throttleMs)
            .putLong(KEY_DEDUPE_WINDOW_MS, safe.monitor.dedupeWindowMs)
            .putInt(KEY_MAX_RECORDS, safe.monitor.maxRecords)
            .putInt(KEY_RETENTION_DAYS, safe.monitor.retentionDays)
            .putBoolean(KEY_FILTER_EMPTY_TITLE, safe.monitor.filterEmptyTitle)
            .putBoolean(KEY_PUSH_ENABLED, safe.push.enabled)
            .putString(KEY_PUSH_URL, safe.push.endpointUrl)
            .putString(KEY_PUSH_HEADER_NAME, safe.push.authHeaderName)
            .putString(KEY_PUSH_HEADER_PREFIX, safe.push.authHeaderPrefix)
            .putString(KEY_PUSH_TOKEN_FILE, safe.push.authTokenFile)
            .putInt(KEY_PUSH_INTERVAL_SEC, safe.push.intervalSeconds)
            .putInt(KEY_PUSH_BATCH_SIZE, safe.push.batchSize)
            .putBoolean(KEY_PUSH_ALLOW_HTTP, safe.push.allowInsecureHttp)
            .putInt(KEY_PREVIEW_LIMIT, safe.previewLimit)

        if (safe.push.authToken.isEmpty()) {
            editor.remove(KEY_PUSH_TOKEN)
        } else {
            editor.putString(KEY_PUSH_TOKEN, safe.push.authToken)
        }
        editor.apply()
    }
}
