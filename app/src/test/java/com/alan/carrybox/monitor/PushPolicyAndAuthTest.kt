package com.alan.carrybox.monitor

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
    fun validateHeaders_rejectsHeaderInjectionAndBuildsAuthValue() {
        assertTrue(PushPolicy.validateHeaderName("Authorization").valid)
        assertTrue(PushPolicy.validateHeaderName("X-Api-Token").valid)
        assertFalse(PushPolicy.validateHeaderName("X-Bad\r\nHeader").valid)
        assertFalse(PushPolicy.validateHeaderValue("secret\r\nInjected: 1").valid)

        assertEquals("Bearer mytoken", PushPolicy.buildAuthHeaderValue("Bearer ", "mytoken"))
        assertEquals("mytoken", PushPolicy.buildAuthHeaderValue("", "mytoken"))
        assertNull(PushPolicy.buildAuthHeaderValue("Bearer ", "   "))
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
    fun taskerAuth_verifiesKeysConstantTimeAndGeneratesRandomHex() {
        val key1 = TaskerAuthManager.generateRandomHexKey(24)
        val key2 = TaskerAuthManager.generateRandomHexKey(24)
        assertEquals(48, key1.length)
        assertTrue(key1 != key2)

        assertTrue(TaskerAuthManager.verifyKeyConstantTime(key1, key1))
        assertTrue(TaskerAuthManager.verifyKeyConstantTime(key1, " $key1 "))
        assertFalse(TaskerAuthManager.verifyKeyConstantTime(key1, key2))
        assertFalse(TaskerAuthManager.verifyKeyConstantTime(key1, ""))
        assertFalse(TaskerAuthManager.verifyKeyConstantTime(null, key1))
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
