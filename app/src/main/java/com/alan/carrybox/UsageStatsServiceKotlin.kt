package com.alan.carrybox

import android.app.usage.UsageEvents
import android.content.Context
import android.util.Log
import java.util.Calendar
import java.util.TimeZone
import android.app.usage.UsageStatsManager
import android.os.Build
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.LOLLIPOP_MR1)
fun queryHourlyUsage(context: Context): ArrayList<AppUsage> {
    val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager

    // 获取今天 00:00 到当前时间的事件
    val startCalendar = Calendar.getInstance()
    startCalendar.set(Calendar.HOUR_OF_DAY, 0)
    startCalendar.set(Calendar.MINUTE, 0)
    startCalendar.set(Calendar.SECOND, 0)
    startCalendar.set(Calendar.MILLISECOND, 0)
    val startTime = startCalendar.timeInMillis
    val endTime = System.currentTimeMillis()

    // 跨午夜回看：向前多查 6 小时以捕获 00:00 前已打开的应用
    val queryStart = startTime - 6 * 3600_000L
    val events = usageStatsManager.queryEvents(queryStart, endTime)

    return processEvents(events, startTime, endTime)
}

/**
 * 纯函数处理 UsageEvents 集合，支持多应用交错、锁屏结算、未闭合会话结算及跨午夜区间裁剪。
 */
fun processEvents(events: UsageEvents, startTime: Long, endTime: Long): ArrayList<AppUsage> {
    val eventMap = mutableMapOf<String, MutableList<Pair<Long, Long>>>()
    val activeSessions = mutableMapOf<String, Long>()

    val event = UsageEvents.Event()
    while (events.hasNextEvent()) {
        events.getNextEvent(event)
        val pkg = event.packageName ?: continue
        val time = event.timeStamp

        when (event.eventType) {
            UsageEvents.Event.MOVE_TO_FOREGROUND, 1 -> {
                activeSessions.putIfAbsent(pkg, time)
            }
            UsageEvents.Event.MOVE_TO_BACKGROUND, 2, 23 -> { // 23: ACTIVITY_STOPPED
                val start = activeSessions.remove(pkg)
                if (start != null) {
                    val duration = time - start
                    if (duration > 0) {
                        addInterval(eventMap, pkg, start, duration, startTime, endTime)
                    }
                }
            }
            16, 17, 26 -> { // 16: SCREEN_NON_INTERACTIVE, 17: KEYGUARD_SHOWN, 26: DEVICE_SHUTDOWN
                activeSessions.forEach { (p, start) ->
                    val duration = time - start
                    if (duration > 0) {
                        addInterval(eventMap, p, start, duration, startTime, endTime)
                    }
                }
                activeSessions.clear()
            }
        }
    }

    // 遍历结束后，结算仍在活跃中未闭合的会话
    activeSessions.forEach { (pkg, start) ->
        val duration = endTime - start
        if (duration > 0) {
            addInterval(eventMap, pkg, start, duration, startTime, endTime)
        }
    }

    val appUsageArrayList = arrayListOf<AppUsage>()
    eventMap.forEach { (packageName, usageList) ->
        val hourlyUsage = mutableMapOf<Int, Long>()
        usageList.forEach { (s, duration) ->
            splitUsageByHour(s, s + duration).forEach { (hour, hourDuration) ->
                hourlyUsage[hour] = (hourlyUsage[hour] ?: 0L) + hourDuration
            }
        }

        val element = AppUsage()
        Log.e("UsageStats", "应用: $packageName")
        hourlyUsage.forEach { (hour, duration) ->
            Log.e("UsageStats", "小时: $hour, 使用时长: ${duration / 1000} 秒")
            val propertyName = "subtime$hour"
            try {
                val field = element::class.java.getDeclaredField(propertyName)
                field.isAccessible = true
                field.set(element, duration.toString())
            } catch (e: Exception) {
                // ignore
            }
        }
        element.date = startTime.toString()
        element.packagename = packageName
        element.totalforegroundtime = usageList.sumOf { it.second }.toString()
        appUsageArrayList.add(element)
    }
    return appUsageArrayList
}

private fun addInterval(
    eventMap: MutableMap<String, MutableList<Pair<Long, Long>>>,
    pkg: String,
    start: Long,
    duration: Long,
    startTime: Long,
    endTime: Long
) {
    val intervalEnd = start + duration
    val clippedStart = maxOf(start, startTime)
    val clippedEnd = minOf(intervalEnd, endTime)
    if (clippedEnd > clippedStart) {
        eventMap.getOrPut(pkg) { mutableListOf() }.add(Pair(clippedStart, clippedEnd - clippedStart))
    }
}

/** Splits a paired foreground interval into local-clock hour buckets. */
internal fun splitUsageByHour(
    startTime: Long,
    endTime: Long,
    timeZone: TimeZone = TimeZone.getDefault()
): Map<Int, Long> {
    if (endTime <= startTime) return emptyMap()

    val result = mutableMapOf<Int, Long>()
    var cursor = startTime
    while (cursor < endTime) {
        val hourCalendar = Calendar.getInstance(timeZone).apply {
            timeInMillis = cursor
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.HOUR_OF_DAY, 1)
        }
        val nextHour = hourCalendar.timeInMillis
        val segmentEnd = minOf(endTime, nextHour)
        val hour = Calendar.getInstance(timeZone).apply { timeInMillis = cursor }
            .get(Calendar.HOUR_OF_DAY)
        result[hour] = (result[hour] ?: 0L) + (segmentEnd - cursor)
        cursor = segmentEnd
    }
    return result
}
