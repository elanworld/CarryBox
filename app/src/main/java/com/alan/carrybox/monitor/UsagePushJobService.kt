package com.alan.carrybox.monitor

import android.app.job.JobParameters
import android.app.job.JobService

/**
 * System-managed JobService for periodic active push and automatic retry once network returns.
 */
class UsagePushJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        val config = MonitorConfigStore.getPushConfig(applicationContext)
        if (!config.enabled) {
            jobFinished(params, false)
            return false
        }

        val isRetryOrBacklogJob = params?.jobId == UsagePushManager.JOB_ID_RETRY
        UsagePushManager.pushNowAsync(
            context = applicationContext,
            allowWhenDisabled = false,
            bypassIntervalThrottle = isRetryOrBacklogJob
        ) {
            // UsagePushManager explicitly schedules JOB_ID_RETRY with PushPolicy exponential backoff
            // on failure or backlog continuation, so do not ask JobScheduler to double-reschedule.
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        // Reschedule if the system interrupted us before completing a push
        return MonitorConfigStore.getPushConfig(applicationContext).enabled
    }
}
