package com.alan.carrybox.monitor

import java.net.URI
import java.util.Locale

/**
 * Pure-Kotlin validation, backoff calculation, and payload formatting policy for server push.
 */
object PushPolicy {

    const val SCHEMA_VERSION = 1
    const val MAX_BACKOFF_MS = 3_600_000L // 1 hour

    // RFC 7230 HTTP header name token characters
    private val VALID_HEADER_NAME_REGEX = Regex("^[!#$%&'*+\\-.^_`|~0-9A-Za-z]{1,64}$")

    data class ValidationResult(
        val valid: Boolean,
        val errorMessage: String? = null
    )

    fun validateEndpointUrl(rawUrl: String?, allowInsecureHttp: Boolean): ValidationResult {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) {
            return ValidationResult(false, "目标 URL 不能为空")
        }
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            return ValidationResult(false, "目标 URL 格式无效")
        }

        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme == null || (scheme != "https" && scheme != "http")) {
            return ValidationResult(false, "仅支持 https:// 或 http:// 协议")
        }
        if (scheme == "http" && !allowInsecureHttp) {
            return ValidationResult(false, "默认仅允许 HTTPS，如需局域网 HTTP 请显式勾选允许")
        }
        if (uri.host.isNullOrBlank()) {
            return ValidationResult(false, "目标 URL 缺少有效主机名")
        }
        if (!uri.userInfo.isNullOrEmpty()) {
            return ValidationResult(false, "禁止在 URL 中内嵌凭据，请使用 Token/Header 配置")
        }
        return ValidationResult(true)
    }

    fun validateHeaderName(headerName: String?): ValidationResult {
        val name = headerName?.trim().orEmpty()
        if (name.isEmpty()) {
            return ValidationResult(false, "Header 名称不能为空")
        }
        if (!VALID_HEADER_NAME_REGEX.matches(name)) {
            return ValidationResult(false, "Header 名称包含非法字符")
        }
        return ValidationResult(true)
    }

    fun validateHeaderValue(value: String?): ValidationResult {
        if (value == null) return ValidationResult(true)
        if (value.contains('\r') || value.contains('\n')) {
            return ValidationResult(false, "Header/Token 不能包含换行符")
        }
        return ValidationResult(true)
    }

    fun validatePushConfig(config: PushConfig, token: String?): ValidationResult {
        val urlCheck = validateEndpointUrl(config.endpointUrl, config.allowInsecureHttp)
        if (!urlCheck.valid) return urlCheck

        val cleanToken = token?.trim().orEmpty()
        if (cleanToken.isNotEmpty()) {
            val effectiveHeaderName = config.authHeaderName.trim().ifEmpty {
                PushConfig.DEFAULT_AUTH_HEADER_NAME
            }
            val headerNameCheck = validateHeaderName(effectiveHeaderName)
            if (!headerNameCheck.valid) return headerNameCheck

            val prefixCheck = validateHeaderValue(config.authHeaderPrefix)
            if (!prefixCheck.valid) return prefixCheck

            val tokenCheck = validateHeaderValue(cleanToken)
            if (!tokenCheck.valid) return tokenCheck
        }

        return ValidationResult(true)
    }

    /**
     * Computes exponential backoff delay in milliseconds after consecutive failures.
     */
    fun computeBackoffDelayMs(intervalSeconds: Int, consecutiveFailures: Int): Long {
        val baseMs = intervalSeconds.coerceIn(
            PushConfig.MIN_INTERVAL_SECONDS,
            PushConfig.MAX_INTERVAL_SECONDS
        ) * 1_000L
        if (consecutiveFailures <= 0) return baseMs
        val shift = (consecutiveFailures - 1).coerceAtMost(8)
        val multiplier = 1L shl shift
        val computed = if (baseMs > MAX_BACKOFF_MS / multiplier) {
            MAX_BACKOFF_MS
        } else {
            baseMs * multiplier
        }
        return computed.coerceIn(15_000L, MAX_BACKOFF_MS)
    }

    /**
     * Returns remaining milliseconds before the next automatic push is allowed (0 if ready now).
     */
    fun remainingAutoPushDelayMs(
        nowMs: Long,
        intervalSeconds: Int,
        cursor: CursorStatus
    ): Long {
        val lastEventMs = maxOf(cursor.lastSuccessMs, cursor.lastAttemptMs)
        if (lastEventMs <= 0L || nowMs < lastEventMs) return 0L
        val requiredDelayMs = if (cursor.consecutiveFailures > 0) {
            computeBackoffDelayMs(intervalSeconds, cursor.consecutiveFailures)
        } else {
            intervalSeconds.coerceIn(
                PushConfig.MIN_INTERVAL_SECONDS,
                PushConfig.MAX_INTERVAL_SECONDS
            ) * 1_000L
        }
        val elapsed = nowMs - lastEventMs
        return if (elapsed < requiredDelayMs) requiredDelayMs - elapsed else 0L
    }

    /**
     * Checks whether an automatic scheduled push should be skipped because the minimum
     * reporting interval (or failure backoff window) has not elapsed yet.
     */
    fun shouldThrottleAutoPush(
        nowMs: Long,
        intervalSeconds: Int,
        cursor: CursorStatus
    ): Boolean {
        return remainingAutoPushDelayMs(nowMs, intervalSeconds, cursor) > 0L
    }

    /**
     * Builds the optional HTTP header value, or null if no token is configured.
     */
    fun buildAuthHeaderValue(prefix: String, token: String?): String? {
        val cleanToken = token?.trim().orEmpty()
        if (cleanToken.isEmpty()) return null
        return if (prefix.isEmpty()) {
            cleanToken
        } else {
            prefix + cleanToken
        }
    }

    /**
     * Strips sensitive details from error messages before saving to SQLite or showing in UI.
     */
    fun sanitizeErrorMessage(raw: String?): String {
        if (raw.isNullOrBlank()) return "Unknown error"
        return raw.replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
            .take(160)
    }
}

/**
 * Outbound incremental append-only event stream payload pushed to the user's server.
 */
data class UsagePushPayload(
    val schemaVersion: Int = PushPolicy.SCHEMA_VERSION,
    val syncMode: String = "incremental_append",
    val sentAtMs: Long,
    val sentAtIso: String,
    val cursorFromId: Long,
    val cursorToId: Long,
    val count: Int,
    val latestSnapshot: LatestUsageSnapshot?,
    val records: List<UsageRecord>
)
