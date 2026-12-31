package com.alan.carrybox.monitor

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Single append-only foreground usage event stored in local SQLite.
 * Exposes both standard incremental event-stream fields (id, packageName, appName, title, timestamp)
 * and backward-compatible aliases (pageTitle, timestampMs, timestampIso, source).
 */
data class UsageRecord(
    val id: Long,
    val packageName: String,
    val appName: String,
    val pageTitle: String,
    val timestampMs: Long,
    val timestampIso: String,
    val source: String = "accessibility",
    val title: String = pageTitle,
    val timestamp: Long = timestampMs
)

/**
 * Latest foreground app snapshot persisted in SQLite.
 */
data class LatestUsageSnapshot(
    val recordId: Long,
    val packageName: String,
    val appName: String,
    val pageTitle: String,
    val timestampMs: Long,
    val timestampIso: String,
    val updatedAtMs: Long,
    val title: String = pageTitle,
    val timestamp: Long = timestampMs
)

/**
 * Sync cursor state for a single consumer (Tasker or Server Push).
 */
data class CursorStatus(
    val cursorKey: String,
    val lastSyncedId: Long,
    val lastAttemptMs: Long,
    val lastSuccessMs: Long,
    val consecutiveFailures: Int,
    val lastError: String
)

/**
 * Configuration for foreground monitoring, deduplication, throttling, and retention.
 */
data class MonitorConfig(
    val monitoringEnabled: Boolean = false,
    val throttleMs: Long = DEFAULT_THROTTLE_MS,
    val dedupeWindowMs: Long = DEFAULT_DEDUPE_WINDOW_MS,
    val maxRecords: Int = DEFAULT_MAX_RECORDS,
    val retentionDays: Int = DEFAULT_RETENTION_DAYS,
    val filterEmptyTitle: Boolean = true
) {
    companion object {
        const val DEFAULT_THROTTLE_MS = 1_500L
        const val MIN_THROTTLE_MS = 500L
        const val MAX_THROTTLE_MS = 60_000L

        const val DEFAULT_DEDUPE_WINDOW_MS = 30_000L
        const val MIN_DEDUPE_WINDOW_MS = 1_000L
        const val MAX_DEDUPE_WINDOW_MS = 600_000L

        const val DEFAULT_MAX_RECORDS = 2_000
        const val MIN_MAX_RECORDS = 100
        const val MAX_MAX_RECORDS = 20_000

        const val DEFAULT_RETENTION_DAYS = 14
        const val MIN_RETENTION_DAYS = 1
        const val MAX_RETENTION_DAYS = 90
    }

    fun sanitized(): MonitorConfig = copy(
        throttleMs = throttleMs.coerceIn(MIN_THROTTLE_MS, MAX_THROTTLE_MS),
        dedupeWindowMs = dedupeWindowMs.coerceIn(MIN_DEDUPE_WINDOW_MS, MAX_DEDUPE_WINDOW_MS),
        maxRecords = maxRecords.coerceIn(MIN_MAX_RECORDS, MAX_MAX_RECORDS),
        retentionDays = retentionDays.coerceIn(MIN_RETENTION_DAYS, MAX_RETENTION_DAYS)
    )
}

/**
 * Configuration for active HTTP push to a user-configured server.
 * Header name, prefix, and token are optional; leaving token empty sends requests directly without an auth header.
 */
data class PushConfig(
    val enabled: Boolean = false,
    val endpointUrl: String = "",
    val authHeaderName: String = DEFAULT_AUTH_HEADER_NAME,
    val authHeaderPrefix: String = DEFAULT_AUTH_HEADER_PREFIX,
    val authTokenFile: String = "",
    val intervalSeconds: Int = DEFAULT_INTERVAL_SECONDS,
    val batchSize: Int = DEFAULT_BATCH_SIZE,
    val allowInsecureHttp: Boolean = false
) {
    companion object {
        const val DEFAULT_AUTH_HEADER_NAME = "Authorization"
        const val DEFAULT_AUTH_HEADER_PREFIX = "Bearer "
        const val DEFAULT_INTERVAL_SECONDS = 300
        const val MIN_INTERVAL_SECONDS = 15
        const val MAX_INTERVAL_SECONDS = 86_400
        const val DEFAULT_BATCH_SIZE = 50
        const val MIN_BATCH_SIZE = 1
        const val MAX_BATCH_SIZE = 200
    }

    fun sanitized(): PushConfig = copy(
        endpointUrl = endpointUrl.trim(),
        authHeaderName = authHeaderName.trim(),
        authHeaderPrefix = authHeaderPrefix,
        authTokenFile = authTokenFile.trim(),
        intervalSeconds = intervalSeconds.coerceIn(MIN_INTERVAL_SECONDS, MAX_INTERVAL_SECONDS),
        batchSize = batchSize.coerceIn(MIN_BATCH_SIZE, MAX_BATCH_SIZE)
    )
}

/**
 * Summary snapshot of local SQLite storage and cursors for UI and diagnostics.
 */
data class StorageSummary(
    val totalRecords: Long,
    val pendingTaskerCount: Long,
    val pendingPushCount: Long,
    val latestSnapshot: LatestUsageSnapshot?,
    val taskerCursor: CursorStatus,
    val pushCursor: CursorStatus
)

/**
 * Result of a server push attempt.
 */
data class PushAttemptResult(
    val success: Boolean,
    val pushedCount: Int,
    val newCursorId: Long,
    val httpStatusCode: Int?,
    val message: String,
    val skippedBecauseEmpty: Boolean = false
)

object TimeFormatters {
    fun toUtcIso8601(timestampMs: Long): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        formatter.timeZone = TimeZone.getTimeZone("UTC")
        return formatter.format(Date(timestampMs))
    }

    fun toLocalDisplay(timestampMs: Long): String {
        if (timestampMs <= 0L) return "-"
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        return formatter.format(Date(timestampMs))
    }
}
