package com.alan.carrybox

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.alan.carrybox.monitor.MonitorConfigStore
import com.alan.carrybox.monitor.SafeWindowTitleExtractor
import com.alan.carrybox.monitor.TitleSanitizer
import com.alan.carrybox.monitor.UsagePushManager
import com.alan.carrybox.monitor.UsageRecordFilter
import com.alan.carrybox.monitor.UsageRepository
import java.util.concurrent.Executors

/**
 * Foreground application & coarse page title monitor built on Android AccessibilityService.
 *
 * Privacy & authorization guarantees:
 * - Only records when user explicitly enables both system Accessibility permission and
 *   CarryBox's in-app monitoring switch.
 * - Extracts only packageName, appName, sanitized coarse window/toolbar title, and timestamp.
 * - Strictly avoids password fields, editable inputs, message bodies, and sensitive text.
 * - Persists latest snapshot and bounded history queue durably to local SQLite.
 */
class UsageAccessibilityService : AccessibilityService() {

    private val recordFilter = UsageRecordFilter()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "carrybox-usage-recorder").apply { isDaemon = true }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val appContext = applicationContext
        ioExecutor.execute {
            try {
                val latest = UsageRepository.getInstance(appContext).getLatestSnapshot()
                if (latest != null) {
                    recordFilter.seedFromSnapshot(
                        latest.packageName,
                        latest.pageTitle,
                        latest.timestampMs
                    )
                }
                UsagePushManager.ensureScheduledIfEnabled(appContext)
            } catch (_: Exception) {
                // Keep service resilient if storage initialization encounters an error
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        val appContext = applicationContext
        val config = MonitorConfigStore.getMonitorConfig(appContext)
        if (!config.monitoringEnabled) {
            return
        }

        val packageName = event.packageName?.toString()?.trim() ?: return
        if (TitleSanitizer.shouldIgnorePackage(packageName)) {
            return
        }

        val eventClassName = event.className?.toString()
        if (TitleSanitizer.isIgnoredWindowClass(eventClassName)) {
            return
        }

        // For TYPE_WINDOW_CONTENT_CHANGED, skip if event originates from a password or editable field
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (event.isPassword || TitleSanitizer.isDisallowedNodeClass(eventClassName)) {
                return
            }
        }

        val rootNode = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }

        val coarseTitle = try {
            SafeWindowTitleExtractor.extractCoarseTitle(event, rootNode, packageName)
        } finally {
            if (rootNode != null && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                rootNode.recycle()
            }
        }

        val nowMs = System.currentTimeMillis()
        if (!recordFilter.shouldRecord(packageName, coarseTitle, nowMs, config)) {
            return
        }

        ioExecutor.execute {
            try {
                val appName = SafeWindowTitleExtractor.resolveAppName(appContext, packageName)
                val repo = UsageRepository.getInstance(appContext)
                repo.insertRecord(
                    packageName = packageName,
                    appName = appName,
                    pageTitle = coarseTitle,
                    timestampMs = nowMs,
                    source = "accessibility",
                    config = config
                )
                saveLatestPageTitleCompat(packageName, coarseTitle)
                UsagePushManager.ensureScheduledIfEnabled(appContext)

                // Preserve existing Tasker event trigger using ONLY sanitized coarse title
                if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    appContext.triggerAppUsageTaskerEvent(AppUsageUpdate(packageName, coarseTitle))
                }
            } catch (_: Exception) {
                // Never crash the AccessibilityService on transient I/O errors
            }
        }
    }

    override fun onInterrupt() {
        // No-op; SQLite writes are flushed per transaction
    }

    override fun onDestroy() {
        super.onDestroy()
        ioExecutor.shutdown()
    }

    /**
     * Keeps backward compatibility with the legacy SharedPreferences key using sanitized coarse title.
     */
    private fun saveLatestPageTitleCompat(packageName: String, safeTitle: String) {
        val sharedPreferences = getSharedPreferences("pageTitleData", MODE_PRIVATE)
        sharedPreferences.edit()
            .putString(packageName, safeTitle)
            .apply()
    }
}
