package com.alan.carrybox.monitor

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Push section serialized inside CarryBox's config.json.
 */
data class PushConfigDocument(
    val enabled: Boolean = false,
    val endpointUrl: String = "",
    val authHeaderName: String = PushConfig.DEFAULT_AUTH_HEADER_NAME,
    val authHeaderPrefix: String = PushConfig.DEFAULT_AUTH_HEADER_PREFIX,
    val authToken: String = "",
    val authTokenFile: String = "",
    val intervalSeconds: Int = PushConfig.DEFAULT_INTERVAL_SECONDS,
    val batchSize: Int = PushConfig.DEFAULT_BATCH_SIZE,
    val allowInsecureHttp: Boolean = false
) {
    fun sanitized(): PushConfigDocument = copy(
        endpointUrl = endpointUrl.trim(),
        authHeaderName = authHeaderName.trim(),
        authHeaderPrefix = authHeaderPrefix,
        authToken = authToken.trim(),
        authTokenFile = authTokenFile.trim(),
        intervalSeconds = intervalSeconds.coerceIn(
            PushConfig.MIN_INTERVAL_SECONDS,
            PushConfig.MAX_INTERVAL_SECONDS
        ),
        batchSize = batchSize.coerceIn(
            PushConfig.MIN_BATCH_SIZE,
            PushConfig.MAX_BATCH_SIZE
        )
    )

    fun toPushConfig(): PushConfig = PushConfig(
        enabled = enabled,
        endpointUrl = endpointUrl,
        authHeaderName = authHeaderName,
        authHeaderPrefix = authHeaderPrefix,
        authTokenFile = authTokenFile,
        intervalSeconds = intervalSeconds,
        batchSize = batchSize,
        allowInsecureHttp = allowInsecureHttp
    ).sanitized()

    companion object {
        fun fromPushConfig(config: PushConfig, authToken: String): PushConfigDocument {
            val safe = config.sanitized()
            return PushConfigDocument(
                enabled = safe.enabled,
                endpointUrl = safe.endpointUrl,
                authHeaderName = safe.authHeaderName,
                authHeaderPrefix = safe.authHeaderPrefix,
                authToken = authToken.trim(),
                authTokenFile = safe.authTokenFile,
                intervalSeconds = safe.intervalSeconds,
                batchSize = safe.batchSize,
                allowInsecureHttp = safe.allowInsecureHttp
            ).sanitized()
        }
    }
}

/**
 * Unified JSON configuration document stored in config.json.
 */
data class CarryBoxConfigDocument(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val monitor: MonitorConfig = MonitorConfig(),
    val push: PushConfigDocument = PushConfigDocument(),
    val previewLimit: Int = DEFAULT_PREVIEW_LIMIT
) {
    fun sanitized(): CarryBoxConfigDocument = copy(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        monitor = monitor.sanitized(),
        push = push.sanitized(),
        previewLimit = previewLimit.coerceIn(1, 200)
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val DEFAULT_PREVIEW_LIMIT = 10
    }
}

enum class ConfigInjectMode {
    MERGE,
    REPLACE;

    companion object {
        fun parse(raw: String?): ConfigInjectMode {
            return when (raw?.trim()?.lowercase(Locale.US)) {
                "replace" -> REPLACE
                else -> MERGE
            }
        }
    }
}

data class ConfigInjectionResult(
    val success: Boolean,
    val message: String,
    val configPath: String,
    val document: CarryBoxConfigDocument? = null
)

/**
 * Pure-Kotlin JSON codec, atomic file persistence, mtime hot-reload cache, token-file resolver,
 * and legacy migration engine for CarryBox config.json.
 *
 * Fully unit-testable on JVM without Android framework dependencies.
 */
class MonitorConfigFileEngine(
    private val fileProvider: () -> File?,
    private val legacyReader: () -> CarryBoxConfigDocument? = { null },
    private val fallbackStore: FallbackConfigStore? = null
) {
    interface FallbackConfigStore {
        fun load(): CarryBoxConfigDocument
        fun save(document: CarryBoxConfigDocument)
    }

    private val lock = Any()

    private var cachedPath: String? = null
    private var cachedLastModified: Long = Long.MIN_VALUE
    private var cachedLength: Long = -1L
    private var cachedDocument: CarryBoxConfigDocument? = null

    fun resolveConfigFile(): File? = fileProvider()

    fun getActiveConfigPathDescription(): String {
        val file = resolveConfigFile()
        return file?.absolutePath ?: "SharedPreferences (外部存储不可用)"
    }

    fun invalidateCache() {
        synchronized(lock) {
            cachedPath = null
            cachedLastModified = Long.MIN_VALUE
            cachedLength = -1L
            cachedDocument = null
        }
    }

    /**
     * Loads the latest configuration document.
     *
     * - Checks file mtime and size on every call so external edits (ADB/Tasker/AI) take effect immediately.
     * - Automatically migrates from legacy SharedPreferences if config.json does not exist yet.
     * - Safely falls back to sanitized defaults on corrupt JSON without crashing.
     */
    fun load(forceDiskRead: Boolean = false): CarryBoxConfigDocument {
        synchronized(lock) {
            val file = resolveConfigFile()
            if (file == null) {
                return (fallbackStore?.load() ?: CarryBoxConfigDocument()).sanitized()
            }

            if (file.exists() && file.isFile) {
                val path = file.absolutePath
                val mtime = file.lastModified()
                val length = file.length()
                val currentCached = cachedDocument
                if (!forceDiskRead &&
                    currentCached != null &&
                    cachedPath == path &&
                    cachedLastModified == mtime &&
                    cachedLength == length
                ) {
                    return currentCached
                }

                val parsed = parseFileSafely(file)
                cachedPath = path
                cachedLastModified = mtime
                cachedLength = length
                cachedDocument = parsed
                return parsed
            }

            // First-run auto migration from legacy SharedPreferences when config.json does not exist
            val legacy = legacyReader()?.sanitized()
            if (legacy != null) {
                writeAtomicInternal(file, legacy)
                return legacy
            }

            // No file and no legacy preferences: return defaults without failing
            val defaults = (fallbackStore?.load() ?: CarryBoxConfigDocument()).sanitized()
            cachedPath = file.absolutePath
            cachedLastModified = Long.MIN_VALUE
            cachedLength = -1L
            cachedDocument = defaults
            return defaults
        }
    }

    /**
     * Saves the configuration document atomically to config.json (or fallback store if unavailable).
     */
    fun save(document: CarryBoxConfigDocument): Boolean {
        val safe = document.sanitized()
        synchronized(lock) {
            val file = resolveConfigFile()
            if (file != null && writeAtomicInternal(file, safe)) {
                fallbackStore?.save(safe)
                return true
            }
            fallbackStore?.save(safe)
            return false
        }
    }

    /**
     * Atomically updates the current configuration document using [transform].
     */
    fun update(transform: (CarryBoxConfigDocument) -> CarryBoxConfigDocument): CarryBoxConfigDocument {
        synchronized(lock) {
            val current = load(forceDiskRead = false)
            val updated = transform(current).sanitized()
            save(updated)
            return updated
        }
    }

    /**
     * Resolves the effective push auth token:
     * 1. If push.authTokenFile is configured and points to a readable non-empty text file, use its trimmed content.
     * 2. Otherwise fall back to push.authToken (trimmed), or null if blank.
     */
    fun resolveEffectivePushToken(document: CarryBoxConfigDocument = load()): String? {
        val tokenFilePath = document.push.authTokenFile.trim()
        if (tokenFilePath.isNotEmpty()) {
            val fromFile = readTextFileSafely(tokenFilePath, MAX_TOKEN_FILE_BYTES)?.trim()
            if (!fromFile.isNullOrEmpty()) {
                return fromFile
            }
        }
        return document.push.authToken.trim().ifEmpty { null }
    }

    /**
     * Injects configuration from an optional file path, optional JSON snippet, and/or individual overrides.
     */
    fun inject(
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
        val hasFile = !configFilePath.isNullOrBlank()
        val hasJson = !configJson.isNullOrBlank()
        val hasDirectOverrides = overrideAuthToken != null ||
            overrideAuthTokenFile != null ||
            overrideEndpointUrl != null ||
            overridePushEnabled != null ||
            overrideMonitoringEnabled != null ||
            overrideAllowInsecureHttp != null

        if (!hasFile && !hasJson && !hasDirectOverrides) {
            return ConfigInjectionResult(
                success = false,
                message = "未提供任何配置内容（请提供 configJson、configFilePath 或快捷参数）",
                configPath = getActiveConfigPathDescription()
            )
        }

        val fileJsonObject: JsonObject? = if (hasFile) {
            val raw = readTextFileSafely(configFilePath!!.trim(), MAX_CONFIG_FILE_BYTES)
                ?: return ConfigInjectionResult(
                    success = false,
                    message = "无法读取配置文件: ${configFilePath.trim()}",
                    configPath = getActiveConfigPathDescription()
                )
            parseStrictJsonObject(raw)
                ?: return ConfigInjectionResult(
                    success = false,
                    message = "配置文件不是有效的 JSON 对象",
                    configPath = getActiveConfigPathDescription()
                )
        } else {
            null
        }

        val inlineJsonObject: JsonObject? = if (hasJson) {
            parseStrictJsonObject(configJson!!)
                ?: return ConfigInjectionResult(
                    success = false,
                    message = "configJson 不是有效的 JSON 对象",
                    configPath = getActiveConfigPathDescription()
                )
        } else {
            null
        }

        synchronized(lock) {
            val current = load(forceDiskRead = true)
            var working = if (mode == ConfigInjectMode.REPLACE) {
                CarryBoxConfigDocument()
            } else {
                current
            }

            if (fileJsonObject != null) {
                working = applyJsonObject(working, fileJsonObject)
            }
            if (inlineJsonObject != null) {
                working = applyJsonObject(working, inlineJsonObject)
            }

            // Apply explicit shortcut overrides on top
            if (overrideMonitoringEnabled != null) {
                working = working.copy(
                    monitor = working.monitor.copy(monitoringEnabled = overrideMonitoringEnabled)
                )
            }
            if (overrideEndpointUrl != null ||
                overrideAuthToken != null ||
                overrideAuthTokenFile != null ||
                overridePushEnabled != null ||
                overrideAllowInsecureHttp != null
            ) {
                val p = working.push
                working = working.copy(
                    push = p.copy(
                        enabled = overridePushEnabled ?: p.enabled,
                        endpointUrl = overrideEndpointUrl ?: p.endpointUrl,
                        authToken = overrideAuthToken ?: p.authToken,
                        authTokenFile = overrideAuthTokenFile ?: p.authTokenFile,
                        allowInsecureHttp = overrideAllowInsecureHttp ?: p.allowInsecureHttp
                    )
                )
            }

            val sanitized = working.sanitized()
            if (sanitized.push.enabled) {
                val effectiveToken = resolveEffectivePushToken(sanitized)
                val check = PushPolicy.validatePushConfig(sanitized.push.toPushConfig(), effectiveToken)
                if (!check.valid) {
                    return ConfigInjectionResult(
                        success = false,
                        message = check.errorMessage ?: "推送配置校验失败",
                        configPath = getActiveConfigPathDescription()
                    )
                }
            }

            val savedToFile = save(sanitized)
            val activePath = getActiveConfigPathDescription()
            val modeLabel = if (mode == ConfigInjectMode.REPLACE) "replace" else "merge"
            val storageNote = if (savedToFile) "已写入 $activePath" else "已保存到回退存储 ($activePath)"
            return ConfigInjectionResult(
                success = true,
                message = "配置注入成功 ($modeLabel)，$storageNote",
                configPath = activePath,
                document = sanitized
            )
        }
    }

    private fun writeAtomicInternal(targetFile: File, document: CarryBoxConfigDocument): Boolean {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return false
        }
        val tmpFile = File(parent, "${targetFile.name}.tmp")
        val json = toPrettyJson(document)
        return try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(json.toByteArray(StandardCharsets.UTF_8))
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                    // Some virtual filesystems may not support fsync
                }
            }
            var renamed = tmpFile.renameTo(targetFile)
            if (!renamed) {
                // Fallback for filesystems where renameTo fails over an existing file
                if (targetFile.exists()) {
                    targetFile.delete()
                }
                renamed = tmpFile.renameTo(targetFile)
            }
            if (!renamed) {
                tmpFile.delete()
                return false
            }
            cachedPath = targetFile.absolutePath
            cachedLastModified = targetFile.lastModified()
            cachedLength = targetFile.length()
            cachedDocument = document
            true
        } catch (_: Exception) {
            try {
                tmpFile.delete()
            } catch (_: Exception) {
                // Ignore cleanup failure
            }
            false
        }
    }

    private fun parseFileSafely(file: File): CarryBoxConfigDocument {
        val raw = readTextFileSafely(file.absolutePath, MAX_CONFIG_FILE_BYTES)
            ?: return CarryBoxConfigDocument().sanitized()
        val obj = parseStrictJsonObject(raw) ?: return CarryBoxConfigDocument().sanitized()
        return applyJsonObject(CarryBoxConfigDocument(), obj).sanitized()
    }

    companion object {
        private const val MAX_CONFIG_FILE_BYTES = 256 * 1024L
        private const val MAX_TOKEN_FILE_BYTES = 64 * 1024L

        private val prettyGson = GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create()

        fun toPrettyJson(document: CarryBoxConfigDocument): String {
            return prettyGson.toJson(document.sanitized())
        }

        fun parseStrictJsonObject(raw: String): JsonObject? {
            return try {
                val elem = JsonParser.parseString(raw)
                if (elem != null && elem.isJsonObject) elem.asJsonObject else null
            } catch (_: Exception) {
                null
            }
        }

        fun readTextFileSafely(rawPath: String, maxBytes: Long): String? {
            val cleanPath = rawPath.trim()
            if (cleanPath.isEmpty() || cleanPath.indexOf('\u0000') >= 0) return null
            return try {
                val file = File(cleanPath).canonicalFile
                if (!file.exists() || !file.isFile || !file.canRead()) return null
                if (file.length() > maxBytes) return null
                file.readText(StandardCharsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Merges fields explicitly present in [obj] onto [base], ignoring malformed or unknown values safely.
         */
        fun applyJsonObject(base: CarryBoxConfigDocument, obj: JsonObject): CarryBoxConfigDocument {
            var monitor = base.monitor
            var push = base.push
            var previewLimit = base.previewLimit

            val monitorObj = obj.getObj("monitor")
            if (monitorObj != null) {
                monitor = monitor.copy(
                    monitoringEnabled = monitorObj.getBool("monitoringEnabled") ?: monitor.monitoringEnabled,
                    throttleMs = monitorObj.getLongVal("throttleMs") ?: monitor.throttleMs,
                    dedupeWindowMs = monitorObj.getLongVal("dedupeWindowMs") ?: monitor.dedupeWindowMs,
                    maxRecords = monitorObj.getIntVal("maxRecords") ?: monitor.maxRecords,
                    retentionDays = monitorObj.getIntVal("retentionDays") ?: monitor.retentionDays,
                    filterEmptyTitle = monitorObj.getBool("filterEmptyTitle") ?: monitor.filterEmptyTitle
                )
            }

            val pushObj = obj.getObj("push")
            if (pushObj != null) {
                push = push.copy(
                    enabled = pushObj.getBool("enabled") ?: push.enabled,
                    endpointUrl = pushObj.getStr("endpointUrl") ?: push.endpointUrl,
                    authHeaderName = pushObj.getStr("authHeaderName") ?: push.authHeaderName,
                    authHeaderPrefix = pushObj.getStr("authHeaderPrefix") ?: push.authHeaderPrefix,
                    authToken = pushObj.getStr("authToken") ?: push.authToken,
                    authTokenFile = pushObj.getStr("authTokenFile") ?: push.authTokenFile,
                    intervalSeconds = pushObj.getIntVal("intervalSeconds") ?: push.intervalSeconds,
                    batchSize = pushObj.getIntVal("batchSize") ?: push.batchSize,
                    allowInsecureHttp = pushObj.getBool("allowInsecureHttp") ?: push.allowInsecureHttp
                )
            }

            // Also tolerate flat top-level convenience keys if caller passes simplified JSON
            obj.getBool("monitoringEnabled")?.let { monitor = monitor.copy(monitoringEnabled = it) }
            obj.getBool("pushEnabled")?.let { push = push.copy(enabled = it) }
            obj.getStr("endpointUrl")?.let { push = push.copy(endpointUrl = it) }
            obj.getStr("authToken")?.let { push = push.copy(authToken = it) }
            obj.getStr("authTokenFile")?.let { push = push.copy(authTokenFile = it) }
            obj.getBool("allowInsecureHttp")?.let { push = push.copy(allowInsecureHttp = it) }
            obj.getIntVal("previewLimit")?.let { previewLimit = it }

            return CarryBoxConfigDocument(
                schemaVersion = CarryBoxConfigDocument.CURRENT_SCHEMA_VERSION,
                monitor = monitor,
                push = push,
                previewLimit = previewLimit
            ).sanitized()
        }

        private fun JsonObject.getObj(key: String): JsonObject? {
            val elem = get(key) ?: return null
            return if (elem.isJsonObject) elem.asJsonObject else null
        }

        private fun JsonObject.getStr(key: String): String? {
            val elem = get(key) ?: return null
            if (!elem.isJsonPrimitive) return null
            val prim = elem.asJsonPrimitive
            return if (prim.isString) prim.asString else null
        }

        private fun JsonObject.getBool(key: String): Boolean? {
            val elem = get(key) ?: return null
            if (!elem.isJsonPrimitive) return null
            val prim = elem.asJsonPrimitive
            return when {
                prim.isBoolean -> prim.asBoolean
                prim.isString -> parseBooleanFlexible(prim.asString)
                else -> null
            }
        }

        private fun JsonObject.getIntVal(key: String): Int? {
            val elem = get(key) ?: return null
            return parseNumber(elem)?.toInt()
        }

        private fun JsonObject.getLongVal(key: String): Long? {
            val elem = get(key) ?: return null
            return parseNumber(elem)?.toLong()
        }

        private fun parseNumber(elem: JsonElement): Number? {
            if (!elem.isJsonPrimitive) return null
            val prim = elem.asJsonPrimitive
            return try {
                when {
                    prim.isNumber -> prim.asLong
                    prim.isString -> prim.asString.trim().toLongOrNull()
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }

        fun parseBooleanFlexible(raw: String?): Boolean? {
            return when (raw?.trim()?.lowercase(Locale.US)) {
                "true", "1", "yes", "on" -> true
                "false", "0", "no", "off" -> false
                else -> null
            }
        }
    }
}
