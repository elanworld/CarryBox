package com.alan.carrybox.monitor

/**
 * Thread-safe deduplication and throttling filter for foreground usage events.
 *
 * Rules:
 * 1. Blank or ignored packages (IME, SystemUI, lockscreen) are dropped.
 * 2. Switching to a different package is recorded immediately (subject to same-state dedupe).
 * 3. Same (packageName, pageTitle) within dedupeWindowMs is dropped.
 * 4. Same packageName with a changed pageTitle within throttleMs is dropped to avoid rapid flicker.
 */
class UsageRecordFilter(
    initialPackageName: String? = null,
    initialPageTitle: String? = null,
    initialTimestampMs: Long = 0L
) {
    private var lastPackageName: String? = initialPackageName
    private var lastPageTitle: String? = initialPageTitle
    private var lastRecordedAtMs: Long = initialTimestampMs

    @Synchronized
    fun seedFromSnapshot(packageName: String?, pageTitle: String?, timestampMs: Long) {
        lastPackageName = packageName
        lastPageTitle = pageTitle
        lastRecordedAtMs = timestampMs
    }

    /**
     * Seeds dedupe state from persisted snapshot only if no newer event has been recorded yet.
     */
    @Synchronized
    fun seedFromSnapshotIfEmpty(packageName: String?, pageTitle: String?, timestampMs: Long) {
        if (lastPackageName == null) {
            lastPackageName = packageName
            lastPageTitle = pageTitle
            lastRecordedAtMs = timestampMs
        }
    }

    @Synchronized
    fun shouldRecord(
        packageName: String,
        pageTitle: String,
        nowMs: Long,
        config: MonitorConfig
    ): Boolean {
        val safeConfig = config.sanitized()
        if (TitleSanitizer.shouldIgnorePackage(packageName)) {
            return false
        }
        if (safeConfig.filterEmptyTitle && pageTitle.isBlank()) {
            return false
        }

        val prevPkg = lastPackageName
        val prevTitle = lastPageTitle
        val elapsed = nowMs - lastRecordedAtMs

        if (prevPkg != null && elapsed >= 0L) {
            val samePackage = prevPkg == packageName
            val sameTitle = (prevTitle ?: "") == pageTitle

            if (samePackage && sameTitle && elapsed < safeConfig.dedupeWindowMs) {
                return false
            }
            if (samePackage && !sameTitle && elapsed < safeConfig.throttleMs) {
                return false
            }
        }

        lastPackageName = packageName
        lastPageTitle = pageTitle
        lastRecordedAtMs = nowMs
        return true
    }

    @Synchronized
    fun reset() {
        lastPackageName = null
        lastPageTitle = null
        lastRecordedAtMs = 0L
    }
}
