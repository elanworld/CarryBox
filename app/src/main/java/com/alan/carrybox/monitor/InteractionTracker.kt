package com.alan.carrybox.monitor

import java.util.concurrent.CopyOnWriteArrayList

object InteractionTracker {
    private val timestamps = CopyOnWriteArrayList<Long>()
    private const val MAX_RECORDS = 2000
    private const val MIN_INTERVAL_MS = 1000L

    fun recordInteraction(timestampMs: Long) {
        val last = timestamps.lastOrNull()
        if (last == null || timestampMs - last >= MIN_INTERVAL_MS) {
            timestamps.add(timestampMs)
            if (timestamps.size > MAX_RECORDS) {
                val excess = timestamps.size - MAX_RECORDS
                repeat(excess) {
                    if (timestamps.isNotEmpty()) {
                        timestamps.removeAt(0)
                    }
                }
            }
        }
    }

    fun estimateActionSeconds(startMs: Long, endMs: Long, activeWindowMs: Long = 60_000L): Long {
        if (startMs >= endMs) return 0L
        val maxDurationSec = (endMs - startMs) / 1000L
        if (maxDurationSec <= 0L) return 0L

        val activeIntervals = mutableListOf<Pair<Long, Long>>()

        for (t in timestamps) {
            if (t + activeWindowMs < startMs || t > endMs) continue
            val segStart = maxOf(startMs, t)
            val segEnd = minOf(endMs, t + activeWindowMs)
            if (segStart < segEnd) {
                activeIntervals.add(Pair(segStart, segEnd))
            }
        }

        if (activeIntervals.isEmpty()) return 0L

        activeIntervals.sortBy { it.first }
        var mergedStart = activeIntervals[0].first
        var mergedEnd = activeIntervals[0].second

        var totalActiveMs = 0L
        for (i in 1 until activeIntervals.size) {
            val curr = activeIntervals[i]
            if (curr.first <= mergedEnd) {
                mergedEnd = maxOf(mergedEnd, curr.second)
            } else {
                totalActiveMs += (mergedEnd - mergedStart)
                mergedStart = curr.first
                mergedEnd = curr.second
            }
        }
        totalActiveMs += (mergedEnd - mergedStart)

        val totalSec = totalActiveMs / 1000L
        return totalSec.coerceIn(0L, maxDurationSec)
    }

    internal fun clear() {
        timestamps.clear()
    }
}
