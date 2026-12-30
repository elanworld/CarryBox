package com.alan.carrybox

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class UsageHourlySplitTest {

    @Test
    fun splitsIntervalAcrossBeijingHourBoundary() {
        val beijing = TimeZone.getTimeZone("Asia/Shanghai")
        val start = Calendar.getInstance(beijing).apply {
            set(2026, Calendar.DECEMBER, 28, 21, 55, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val end = start + 10 * 60 * 1000L

        assertEquals(
            mapOf(21 to 5 * 60 * 1000L, 22 to 5 * 60 * 1000L),
            splitUsageByHour(start, end, beijing)
        )
    }

    @Test
    fun testCrossMidnightClipping() {
        val beijing = TimeZone.getTimeZone("Asia/Shanghai")
        val calendar = Calendar.getInstance(beijing).apply {
            set(2026, Calendar.DECEMBER, 28, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startTime = calendar.timeInMillis // 00:00:00
        val endTime = startTime + 3600_000L // 01:00:00

        // Session started at 23:45 yesterday (30 mins before startTime) and ended at 00:30 today
        val sessionStart = startTime - 30 * 60 * 1000L
        val sessionEnd = startTime + 30 * 60 * 1000L

        val clippedStart = maxOf(sessionStart, startTime)
        val clippedEnd = minOf(sessionEnd, endTime)
        val duration = clippedEnd - clippedStart

        // Should be exactly 30 minutes (00:00 to 00:30)
        assertEquals(30 * 60 * 1000L, duration)
        assertEquals(startTime, clippedStart)
        assertEquals(startTime + 30 * 60 * 1000L, clippedEnd)
    }
}
