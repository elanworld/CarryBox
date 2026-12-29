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
}
