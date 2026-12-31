package com.alan.carrybox.monitor

data class AppRecordBatchItem(
    val packageName: String,
    val appName: String,
    val date: Long,
    val duration: Long,
    val actionDuration: Long,
    val device: String,
    val type: String = ""
)

object AppRecordBatchAdapter {
    fun isAppRecordBatchEndpoint(endpointUrl: String): Boolean {
        return endpointUrl.contains("/appRecordExt/batch")
    }

    fun buildBatch(
        payload: UsagePushPayload,
        deviceModel: String,
        actionSecondsProvider: (Long, Long) -> Long
    ): List<AppRecordBatchItem> {
        val records = payload.records
        if (records.isEmpty()) return emptyList()

        val sortedRecords = records.sortedBy { it.timestampMs }
        val items = mutableListOf<AppRecordBatchItem>()
        val defaultDevice = deviceModel.ifBlank { "Android" }

        for (i in sortedRecords.indices) {
            val record = sortedRecords[i]
            val endMs = if (i + 1 < sortedRecords.size) {
                sortedRecords[i + 1].timestampMs
            } else {
                maxOf(record.timestampMs + 1000L, payload.sentAtMs)
            }

            val durationSec = ((endMs - record.timestampMs) / 1000L).coerceIn(1L, 300L)
            val actualEndMs = record.timestampMs + durationSec * 1000L
            val actionSec = actionSecondsProvider(record.timestampMs, actualEndMs).coerceIn(0L, durationSec)

            val resolvedAppName = if (record.pageTitle.isNotBlank() && record.pageTitle != record.appName) {
                "${record.pageTitle} - ${record.appName}"
            } else {
                record.appName.ifBlank { record.packageName }
            }

            val dateVal = record.timestampMs / 1000L

            items.add(
                AppRecordBatchItem(
                    packageName = record.packageName,
                    appName = resolvedAppName,
                    date = dateVal,
                    duration = durationSec,
                    actionDuration = actionSec,
                    device = defaultDevice,
                    type = ""
                )
            )
        }

        return items
    }
}
