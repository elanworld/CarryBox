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

        UsagePushManager.pushNowAsync(applicationContext, allowWhenDisabled = false) { result ->
            val needsReschedule = !result.success && !result.skippedBecauseEmpty
            jobFinished(params, needsReschedule)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        // Reschedule if the system interrupted us before completing a push
        return MonitorConfigStore.getPushConfig(applicationContext).enabled
    }
}
