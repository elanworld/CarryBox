package com.alan.carrybox.monitor

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AppRecordBatchAdapterTest {

    @Before
    fun setUp() {
        InteractionTracker.clear()
    }

    @Test
    fun testIsAppRecordBatchEndpoint() {
        assertTrue(AppRecordBatchAdapter.isAppRecordBatchEndpoint("https://example.com/appRecordExt/batch"))
        assertFalse(AppRecordBatchAdapter.isAppRecordBatchEndpoint("https://example.com/other"))
    }

    @Test
    fun testBuildBatchWithInteractionTracker() {
        val baseTime = 1700000000000L
        InteractionTracker.recordInteraction(baseTime + 2000L) // 2s after start

        val record1 = UsageRecord(
            id = 1L,
            packageName = "com.test.app",
            appName = "TestApp",
            pageTitle = "Home",
            timestampMs = baseTime,
            timestampIso = TimeFormatters.toUtcIso8601(baseTime),
            source = "accessibility"
        )
        val record2 = UsageRecord(
            id = 2L,
            packageName = "com.test.app2",
            appName = "TestApp2",
            pageTitle = "",
            timestampMs = baseTime + 15000L,
            timestampIso = TimeFormatters.toUtcIso8601(baseTime + 15000L),
            source = "accessibility"
        )

        val payload = UsagePushPayload(
            sentAtMs = baseTime + 30000L,
            sentAtIso = TimeFormatters.toUtcIso8601(baseTime + 30000L),
            cursorFromId = 0L,
            cursorToId = 2L,
            count = 2,
            latestSnapshot = null,
            records = listOf(record1, record2)
        )

        val batch = AppRecordBatchAdapter.buildBatch(payload, "TestDevice") { s, e ->
            InteractionTracker.estimateActionSeconds(s, e)
        }

        assertEquals(2, batch.size)
        
        // Item 1
        assertEquals("com.test.app", batch[0].packageName)
        assertEquals("Home - TestApp", batch[0].appName)
        assertEquals(baseTime / 1000L, batch[0].date)
        assertEquals(15L, batch[0].duration) // 15s until record2
        assertTrue(batch[0].actionDuration <= batch[0].duration)
        assertEquals("TestDevice", batch[0].device)
        assertEquals("", batch[0].type)

        // Item 2
        assertEquals("com.test.app2", batch[1].packageName)
        assertEquals("com.test.app2", batch[1].appName)
        assertEquals((baseTime + 15000L) / 1000L, batch[1].date)
        assertEquals(15L, batch[1].duration) // sentAtMs - (baseTime + 15000L) = 15000ms = 15s
        assertTrue(batch[1].actionDuration <= batch[1].duration)
    }

    @Test
    fun testMaxDurationCapping() {
        val baseTime = 1700000000000L
        val record = UsageRecord(
            id = 1L,
            packageName = "com.test.long",
            appName = "LongApp",
            pageTitle = "",
            timestampMs = baseTime,
            timestampIso = TimeFormatters.toUtcIso8601(baseTime),
            source = "accessibility"
        )
        val payload = UsagePushPayload(
            sentAtMs = baseTime + 500_000L, // 500s later
            sentAtIso = TimeFormatters.toUtcIso8601(baseTime + 500_000L),
            cursorFromId = 0L,
            cursorToId = 1L,
            count = 1,
            latestSnapshot = null,
            records = listOf(record)
        )

        val batch = AppRecordBatchAdapter.buildBatch(payload, "") { _, _ -> 0L }
        assertEquals(1, batch.size)
        assertEquals(300L, batch[0].duration) // Capped at 300s
        assertEquals("Android", batch[0].device) // Default model
    }
}
