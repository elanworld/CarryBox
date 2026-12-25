package com.alan.carrybox.monitor

import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushPolicyAndAuthTest {

    @Test
    fun validateEndpointUrl_enforcesHttpsByDefaultAndBlocksBadSchemes() {
        assertTrue(PushPolicy.validateEndpointUrl("https://api.example.com/usage", false).valid)
        assertFalse(PushPolicy.validateEndpointUrl("http://192.168.1.5:8080/usage", false).valid)
        assertTrue(PushPolicy.validateEndpointUrl("http://192.168.1.5:8080/usage", true).valid)
        assertFalse(PushPolicy.validateEndpointUrl("file:///etc/passwd", true).valid)
        assertFalse(PushPolicy.validateEndpointUrl("https://user:pass@api.example.com/usage", false).valid)
        assertFalse(PushPolicy.validateEndpointUrl("", false).valid)
    }

    @Test
    fun validatePushConfig_allowsEmptyTokenAndEmptyHeaderForDirectRequests() {
        val keylessConfig = PushConfig(
            enabled = true,
            endpointUrl = "https://api.example.com/usage",
            authHeaderName = "",
            authHeaderPrefix = "",
            intervalSeconds = 60,
            batchSize = 50,
            allowInsecureHttp = false
        )
        assertTrue(PushPolicy.validatePushConfig(keylessConfig, null).valid)
        assertTrue(PushPolicy.validatePushConfig(keylessConfig, "").valid)
        assertTrue(PushPolicy.validatePushConfig(keylessConfig, "   ").valid)

        // When token is provided with empty header name, default Authorization header is valid
        assertTrue(PushPolicy.validatePushConfig(keylessConfig, "plain-token-123").valid)

        // Reject header injection if a header/token is provided
        val badHeaderConfig = keylessConfig.copy(authHeaderName = "X-Bad\r\nHeader")
        assertFalse(PushPolicy.validatePushConfig(badHeaderConfig, "plain-token-123").valid)
        assertFalse(PushPolicy.validatePushConfig(keylessConfig, "secret\r\nInjected: 1").valid)
    }

    @Test
    fun validateHeaders_rejectsHeaderInjectionAndBuildsAuthValue() {
        assertTrue(PushPolicy.validateHeaderName("Authorization").valid)
        assertTrue(PushPolicy.validateHeaderName("X-Api-Token").valid)
        assertFalse(PushPolicy.validateHeaderName("X-Bad\r\nHeader").valid)
        assertFalse(PushPolicy.validateHeaderValue("secret\r\nInjected: 1").valid)

        assertEquals("Bearer mytoken", PushPolicy.buildAuthHeaderValue("Bearer ", "mytoken"))
        assertEquals("mytoken", PushPolicy.buildAuthHeaderValue("", "mytoken"))
        assertNull(PushPolicy.buildAuthHeaderValue("Bearer ", "   "))
        assertNull(PushPolicy.buildAuthHeaderValue("", null))
    }

    @Test
    fun computeBackoffDelayMs_growsExponentiallyAndCapsAtOneHour() {
        assertEquals(60_000L, PushPolicy.computeBackoffDelayMs(60, 0))
        assertEquals(60_000L, PushPolicy.computeBackoffDelayMs(60, 1))
        assertEquals(120_000L, PushPolicy.computeBackoffDelayMs(60, 2))
        assertEquals(240_000L, PushPolicy.computeBackoffDelayMs(60, 3))
        assertEquals(PushPolicy.MAX_BACKOFF_MS, PushPolicy.computeBackoffDelayMs(60, 10))
    }

    @Test
    fun incrementalEventStreamModel_serializesRequiredDetailFieldsAndCursorMetadata() {
        val record = UsageRecord(
            id = 42L,
            packageName = "com.tencent.mm",
            appName = "WeChat",
            pageTitle = "Chat",
            timestampMs = 1_735_000_000_000L,
            timestampIso = TimeFormatters.toUtcIso8601(1_735_000_000_000L)
        )
        assertEquals("Chat", record.title)
        assertEquals(1_735_000_000_000L, record.timestamp)

        val payload = UsagePushPayload(
            sentAtMs = 1_735_000_010_000L,
            sentAtIso = TimeFormatters.toUtcIso8601(1_735_000_010_000L),
            cursorFromId = 41L,
            cursorToId = 42L,
            count = 1,
            latestSnapshot = null,
            records = listOf(record)
        )
        val jsonObj = JsonParser.parseString(Gson().toJson(payload)).asJsonObject
        assertEquals("incremental_append", jsonObj.get("syncMode").asString)
        assertEquals(41L, jsonObj.get("cursorFromId").asLong)
        assertEquals(42L, jsonObj.get("cursorToId").asLong)

        val firstItem = jsonObj.getAsJsonArray("records").get(0).asJsonObject
        assertEquals(42L, firstItem.get("id").asLong)
        assertEquals("com.tencent.mm", firstItem.get("packageName").asString)
        assertEquals("WeChat", firstItem.get("appName").asString)
        assertEquals("Chat", firstItem.get("title").asString)
        assertEquals("Chat", firstItem.get("pageTitle").asString)
        assertEquals(1_735_000_000_000L, firstItem.get("timestamp").asLong)
        assertEquals(1_735_000_000_000L, firstItem.get("timestampMs").asLong)
    }

    @Test
    fun shouldThrottleAutoPush_enforcesMinimumIntervalAndBackoff() {
        val okCursor = CursorStatus("server_push", 10L, 100_000L, 100_000L, 0, "")
        assertTrue(PushPolicy.shouldThrottleAutoPush(130_000L, 60, okCursor))
        assertFalse(PushPolicy.shouldThrottleAutoPush(160_000L, 60, okCursor))

        val failedCursor = CursorStatus("server_push", 10L, 100_000L, 50_000L, 2, "HTTP 503")
        // 2 consecutive failures with 60s base => 120s backoff
        assertTrue(PushPolicy.shouldThrottleAutoPush(200_000L, 60, failedCursor))
        assertEquals(20_000L, PushPolicy.remainingAutoPushDelayMs(200_000L, 60, failedCursor))
        assertFalse(PushPolicy.shouldThrottleAutoPush(220_000L, 60, failedCursor))
        assertEquals(0L, PushPolicy.remainingAutoPushDelayMs(220_000L, 60, failedCursor))
    }
}
