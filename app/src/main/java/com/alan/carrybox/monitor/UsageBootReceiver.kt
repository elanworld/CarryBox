package com.alan.carrybox.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restores server push scheduling after device reboot or app update if user enabled push.
 */
class UsageBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            UsagePushManager.syncSchedule(context.applicationContext)
        }
    }
}
