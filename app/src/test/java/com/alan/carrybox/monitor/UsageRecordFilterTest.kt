package com.alan.carrybox.monitor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageRecordFilterTest {

    private val config = MonitorConfig(
        monitoringEnabled = true,
        throttleMs = 1_500L,
        dedupeWindowMs = 30_000L
    )

    @Test
    fun deduplicatesIdenticalAppAndTitleWithinDedupeWindow() {
        val filter = UsageRecordFilter()
        assertTrue(filter.shouldRecord("com.example.app", "Home", 1_000L, config))
        assertFalse(filter.shouldRecord("com.example.app", "Home", 10_000L, config))
        assertTrue(filter.shouldRecord("com.example.app", "Home", 31_000L, config))
    }

    @Test
    fun throttlesRapidTitleChangesWithinSameApp() {
        val filter = UsageRecordFilter()
        assertTrue(filter.shouldRecord("com.example.app", "Tab 1", 1_000L, config))
        assertFalse(filter.shouldRecord("com.example.app", "Tab 2", 1_800L, config))
        assertTrue(filter.shouldRecord("com.example.app", "Tab 2", 2_600L, config))
    }

    @Test
    fun recordsAppSwitchImmediatelyEvenWithinThrottleWindow() {
        val filter = UsageRecordFilter()
        assertTrue(filter.shouldRecord("com.example.first", "Home", 1_000L, config))
        assertTrue(filter.shouldRecord("com.example.second", "Feed", 1_200L, config))
    }

    @Test
    fun skipsIgnoredSystemAndImePackages() {
        val filter = UsageRecordFilter()
        assertFalse(filter.shouldRecord("com.android.systemui", "", 1_000L, config))
        assertFalse(filter.shouldRecord("com.google.android.inputmethod.latin", "", 2_000L, config))
    }

    @Test
    fun seedFromSnapshotRestoresDedupeAcrossRestart() {
        val filter = UsageRecordFilter()
        filter.seedFromSnapshot("com.example.app", "Dashboard", 50_000L)
        assertFalse(filter.shouldRecord("com.example.app", "Dashboard", 60_000L, config))
        assertTrue(filter.shouldRecord("com.example.app", "Dashboard", 80_500L, config))
    }

    @Test
    fun filtersEmptyTitlesByDefaultAndAllowsWhenDisabled() {
        val filter = UsageRecordFilter()
        assertFalse(filter.shouldRecord("com.example.app", "", 1_000L, config))
        assertFalse(filter.shouldRecord("com.example.app", "   ", 2_000L, config))

        val allowEmptyConfig = config.copy(filterEmptyTitle = false)
        assertTrue(filter.shouldRecord("com.example.app", "", 3_000L, allowEmptyConfig))
    }

    @Test
    fun seedFromSnapshotIfEmpty_doesNotOverwriteNewerEventAndResetAllowsReRecording() {
        val filter = UsageRecordFilter()
        assertTrue(filter.shouldRecord("com.example.live", "Live", 100_000L, config))
        // Async startup seed from an older snapshot should not overwrite the live event
        filter.seedFromSnapshotIfEmpty("com.example.old", "Old", 50_000L)
        assertFalse(filter.shouldRecord("com.example.live", "Live", 105_000L, config))

        // After user clears local history, reset() must allow recording the same app/title again
        filter.reset()
        assertTrue(filter.shouldRecord("com.example.live", "Live", 106_000L, config))
    }
}
