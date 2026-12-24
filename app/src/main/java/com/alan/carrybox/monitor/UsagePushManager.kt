package com.alan.carrybox.monitor

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates durable cursor-based active server push with offline queueing, exponential backoff,
 * JobScheduler recovery, and optional short-interval in-process scheduling while active.
 */
object UsagePushManager {

    internal const val JOB_ID_RETRY = 4201
    internal const val JOB_ID_PERIODIC = 4202
    private const val MAX_BATCHES_PER_RUN = 5

    private val inFlight = AtomicBoolean(false)
    private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "carrybox-push-worker").apply { isDaemon = true }
    }
    private val timerExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "carrybox-push-timer").apply { isDaemon = true }
    }

    @Volatile
    private var scheduledFuture: ScheduledFuture<*>? = null

    @Volatile
    private var scheduledIntervalSeconds: Int = -1

    /**
     * Synchronizes both in-process timer and Android JobScheduler with the current PushConfig.
     */
    @Synchronized
    fun syncSchedule(context: Context) {
        val appContext = context.applicationContext
        val config = MonitorConfigStore.getPushConfig(appContext)
        if (!config.enabled) {
            cancelAllSchedules(appContext)
            return
        }

        // Schedule durable periodic JobScheduler job (Android enforces >= 15 min for periodic jobs)
        schedulePeriodicJob(appContext, config.intervalSeconds)

        // Also maintain an in-process timer when user configured a shorter interval while running
        if (scheduledFuture == null || scheduledFuture?.isCancelled == true || scheduledIntervalSeconds != config.intervalSeconds) {
            scheduledFuture?.cancel(false)
            scheduledIntervalSeconds = config.intervalSeconds
            val delaySec = config.intervalSeconds.toLong()
            scheduledFuture = timerExecutor.scheduleWithFixedDelay(
                {
                    try {
                        val currentConfig = MonitorConfigStore.getPushConfig(appContext)
                        if (currentConfig.enabled) {
                            pushPendingSync(appContext, allowWhenDisabled = false)
                        }
                    } catch (_: Exception) {
                        // Failures are tracked per-cursor inside pushPendingSync
                    }
                },
                delaySec,
                delaySec,
                TimeUnit.SECONDS
            )
        }
    }

    /**
     * Ensures schedules are active if push is enabled; safe to call frequently.
     */
    fun ensureScheduledIfEnabled(context: Context) {
        val appContext = context.applicationContext
        if (MonitorConfigStore.getPushConfig(appContext).enabled) {
            syncSchedule(appContext)
        }
    }

    @Synchronized
    fun cancelAllSchedules(context: Context) {
        scheduledFuture?.cancel(false)
        scheduledFuture = null
        scheduledIntervalSeconds = -1
        val scheduler = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
        scheduler?.cancel(JOB_ID_RETRY)
        scheduler?.cancel(JOB_ID_PERIODIC)
    }

    /**
     * Triggers an asynchronous push attempt on the dedicated background worker.
     */
    fun pushNowAsync(
        context: Context,
        allowWhenDisabled: Boolean = false,
        bypassIntervalThrottle: Boolean = false,
        onComplete: ((PushAttemptResult) -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        workerExecutor.execute {
            val result = pushPendingSync(
                context = appContext,
                allowWhenDisabled = allowWhenDisabled,
                bypassIntervalThrottle = bypassIntervalThrottle
            )
            onComplete?.invoke(result)
        }
    }

    /**
     * Executes a single-flight cursor-based push cycle synchronously on the caller's background thread.
     *
     * Guarantees:
     * - Cursor advances ONLY after HTTP 2xx acknowledgement from server.
     * - Offline or server errors keep all unsynced records intact in SQLite and arm JobScheduler retry.
     */
    fun pushPendingSync(
        context: Context,
        allowWhenDisabled: Boolean = false,
        bypassIntervalThrottle: Boolean = false
    ): PushAttemptResult {
        val appContext = context.applicationContext
        val repo = UsageRepository.getInstance(appContext)
        val config = MonitorConfigStore.getPushConfig(appContext)
        val currentCursor = repo.getCursorStatus(UsageDatabaseHelper.CURSOR_SERVER_PUSH)

        if (!config.enabled && !allowWhenDisabled) {
            return PushAttemptResult(
                success = false,
                pushedCount = 0,
                newCursorId = currentCursor.lastSyncedId,
                httpStatusCode = null,
                message = "主动推送已关闭"
            )
        }

        if (!allowWhenDisabled) {
            val shouldCheckThrottle = !bypassIntervalThrottle || currentCursor.consecutiveFailures > 0
            if (shouldCheckThrottle) {
                val remainingDelayMs = PushPolicy.remainingAutoPushDelayMs(
                    System.currentTimeMillis(),
                    config.intervalSeconds,
                    currentCursor
                )
                if (remainingDelayMs > 0L) {
                    if (currentCursor.consecutiveFailures > 0 &&
                        repo.countPendingRecords(UsageDatabaseHelper.CURSOR_SERVER_PUSH) > 0L
                    ) {
                        scheduleRetryJob(appContext, remainingDelayMs)
                    }
                    return PushAttemptResult(
                        success = true,
                        pushedCount = 0,
                        newCursorId = currentCursor.lastSyncedId,
                        httpStatusCode = null,
                        message = "未达到最小上报间隔，跳过本次自动推送",
                        skippedBecauseEmpty = true
                    )
                }
            }
        }

        if (!inFlight.compareAndSet(false, true)) {
            return PushAttemptResult(
                success = false,
                pushedCount = 0,
                newCursorId = currentCursor.lastSyncedId,
                httpStatusCode = null,
                message = "已有推送任务正在执行"
            )
        }

        try {
            val token = MonitorConfigStore.getPushToken(appContext)
            val validation = PushPolicy.validatePushConfig(config, token)
            if (!validation.valid) {
                val err = validation.errorMessage ?: "推送配置无效"
                repo.recordCursorFailure(UsageDatabaseHelper.CURSOR_SERVER_PUSH, System.currentTimeMillis(), err)
                return PushAttemptResult(
                    success = false,
                    pushedCount = 0,
                    newCursorId = currentCursor.lastSyncedId,
                    httpStatusCode = null,
                    message = err
                )
            }

            var totalPushed = 0
            var latestCursorId = currentCursor.lastSyncedId
            var lastHttpCode: Int? = null

            for (batchIndex in 0 until MAX_BATCHES_PER_RUN) {
                val pending = repo.getPendingRecords(
                    UsageDatabaseHelper.CURSOR_SERVER_PUSH,
                    config.batchSize
                )
                if (pending.isEmpty()) {
                    if (totalPushed == 0) {
                        return PushAttemptResult(
                            success = true,
                            pushedCount = 0,
                            newCursorId = latestCursorId,
                            httpStatusCode = null,
                            message = "暂无待推送记录",
                            skippedBecauseEmpty = true
                        )
                    }
                    break
                }

                if (!isNetworkAvailable(appContext)) {
                    val now = System.currentTimeMillis()
                    val failedCursor = repo.recordCursorFailure(
                        UsageDatabaseHelper.CURSOR_SERVER_PUSH,
                        now,
                        "当前无网络连接，已保留本地队列待恢复后重试"
                    )
                    if (config.enabled) {
                        val backoffMs = PushPolicy.computeBackoffDelayMs(
                            config.intervalSeconds,
                            failedCursor.consecutiveFailures
                        )
                        scheduleRetryJob(appContext, backoffMs)
                    }
                    return PushAttemptResult(
                        success = false,
                        pushedCount = totalPushed,
                        newCursorId = latestCursorId,
                        httpStatusCode = null,
                        message = "当前无网络连接，已保留本地队列待恢复后重试"
                    )
                }

                val nowMs = System.currentTimeMillis()
                val latestSnapshot = repo.getLatestSnapshot()
                val payload = UsagePushPayload(
                    sentAtMs = nowMs,
                    sentAtIso = TimeFormatters.toUtcIso8601(nowMs),
                    cursorFromId = latestCursorId,
                    cursorToId = pending.last().id,
                    count = pending.size,
                    latestSnapshot = latestSnapshot,
                    records = pending
                )

                val response = UsagePushClient.postBatch(config, token, payload)
                lastHttpCode = response.statusCode
                if (response.success) {
                    latestCursorId = repo.advanceCursorSuccess(
                        UsageDatabaseHelper.CURSOR_SERVER_PUSH,
                        pending.last().id,
                        System.currentTimeMillis()
                    )
                    totalPushed += pending.size
                    // If batch was smaller than batchSize, queue is now drained
                    if (pending.size < config.batchSize) {
                        break
                    }
                } else {
                    val failedCursor = repo.recordCursorFailure(
                        UsageDatabaseHelper.CURSOR_SERVER_PUSH,
                        System.currentTimeMillis(),
                        response.message
                    )
                    if (config.enabled) {
                        val backoffMs = PushPolicy.computeBackoffDelayMs(
                            config.intervalSeconds,
                            failedCursor.consecutiveFailures
                        )
                        scheduleRetryJob(appContext, backoffMs)
                    }
                    return PushAttemptResult(
                        success = false,
                        pushedCount = totalPushed,
                        newCursorId = latestCursorId,
                        httpStatusCode = response.statusCode,
                        message = response.message
                    )
                }
            }

            // If there are still more pending records after MAX_BATCHES_PER_RUN, arm quick follow-up
            if (config.enabled && repo.countPendingRecords(UsageDatabaseHelper.CURSOR_SERVER_PUSH) > 0L) {
                scheduleRetryJob(appContext, 15_000L)
            }

            return PushAttemptResult(
                success = true,
                pushedCount = totalPushed,
                newCursorId = latestCursorId,
                httpStatusCode = lastHttpCode,
                message = "成功推送 $totalPushed 条记录 (游标 #$latestCursorId)"
            )
        } finally {
            inFlight.set(false)
        }
    }

    fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } else {
            @Suppress("DEPRECATION")
            val info = cm.activeNetworkInfo
            @Suppress("DEPRECATION")
            info != null && info.isConnected
        }
    }

    private fun schedulePeriodicJob(context: Context, intervalSeconds: Int) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val minPeriodMs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            JobInfo.getMinPeriodMillis()
        } else {
            900_000L
        }
        val periodMs = maxOf(intervalSeconds * 1_000L, minPeriodMs)
        val existing = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            scheduler.getPendingJob(JOB_ID_PERIODIC)
        } else {
            scheduler.allPendingJobs.firstOrNull { it.id == JOB_ID_PERIODIC }
        }
        if (existing != null && existing.intervalMillis == periodMs) {
            return
        }
        val component = ComponentName(context, UsagePushJobService::class.java)
        val jobInfo = JobInfo.Builder(JOB_ID_PERIODIC, component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(periodMs)
            .setPersisted(true)
            .build()
        scheduler.schedule(jobInfo)
    }

    private fun scheduleRetryJob(context: Context, minLatencyMs: Long) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val safeLatencyMs = minLatencyMs.coerceIn(15_000L, PushPolicy.MAX_BACKOFF_MS)
        val component = ComponentName(context, UsagePushJobService::class.java)
        val jobInfo = JobInfo.Builder(JOB_ID_RETRY, component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(safeLatencyMs)
            .setBackoffCriteria(safeLatencyMs, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true)
            .build()
        scheduler.schedule(jobInfo)
    }
}
