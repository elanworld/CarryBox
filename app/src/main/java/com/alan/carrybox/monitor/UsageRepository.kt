package com.alan.carrybox.monitor

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe repository managing local SQLite persistence for foreground usage history,
 * latest snapshot, independent Tasker/Server sync cursors, and automatic old-record pruning.
 */
class UsageRepository private constructor(context: Context) {

    private val dbHelper = UsageDatabaseHelper(context.applicationContext)
    private val writeCounter = AtomicInteger(0)
    private val clearGeneration = AtomicLong(0L)

    fun getClearGeneration(): Long = clearGeneration.get()

    /**
     * Inserts a new usage record and updates latest_snapshot atomically inside one transaction.
     * Periodically triggers retention pruning to prevent unbounded disk growth.
     */
    fun insertRecord(
        packageName: String,
        appName: String,
        pageTitle: String,
        timestampMs: Long,
        source: String = "accessibility",
        config: MonitorConfig = MonitorConfig()
    ): UsageRecord {
        val safeConfig = config.sanitized()
        val iso = TimeFormatters.toUtcIso8601(timestampMs)
        val db = dbHelper.writableDatabase

        var insertedId = -1L
        db.beginTransaction()
        try {
            val recordValues = ContentValues().apply {
                put(UsageDatabaseHelper.COL_PACKAGE_NAME, packageName)
                put(UsageDatabaseHelper.COL_APP_NAME, appName)
                put(UsageDatabaseHelper.COL_PAGE_TITLE, pageTitle)
                put(UsageDatabaseHelper.COL_TIMESTAMP_MS, timestampMs)
                put(UsageDatabaseHelper.COL_TIMESTAMP_ISO, iso)
                put(UsageDatabaseHelper.COL_SOURCE, source)
            }
            insertedId = db.insertOrThrow(UsageDatabaseHelper.TABLE_RECORDS, null, recordValues)

            val snapshotValues = ContentValues().apply {
                put(UsageDatabaseHelper.COL_SINGLETON_ID, 1)
                put(UsageDatabaseHelper.COL_RECORD_ID, insertedId)
                put(UsageDatabaseHelper.COL_PACKAGE_NAME, packageName)
                put(UsageDatabaseHelper.COL_APP_NAME, appName)
                put(UsageDatabaseHelper.COL_PAGE_TITLE, pageTitle)
                put(UsageDatabaseHelper.COL_TIMESTAMP_MS, timestampMs)
                put(UsageDatabaseHelper.COL_TIMESTAMP_ISO, iso)
                put(UsageDatabaseHelper.COL_UPDATED_AT_MS, timestampMs)
            }
            db.insertWithOnConflict(
                UsageDatabaseHelper.TABLE_SNAPSHOT,
                null,
                snapshotValues,
                SQLiteDatabase.CONFLICT_REPLACE
            )

            if (writeCounter.incrementAndGet() % PRUNE_EVERY_N_INSERTS == 0) {
                pruneInternal(db, safeConfig, timestampMs)
            }

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        return UsageRecord(
            id = insertedId,
            packageName = packageName,
            appName = appName,
            pageTitle = pageTitle,
            timestampMs = timestampMs,
            timestampIso = iso,
            source = source
        )
    }

    /**
     * Reads the persisted latest foreground snapshot, or null if none recorded yet.
     */
    fun getLatestSnapshot(): LatestUsageSnapshot? {
        val db = dbHelper.readableDatabase
        db.query(
            UsageDatabaseHelper.TABLE_SNAPSHOT,
            arrayOf(
                UsageDatabaseHelper.COL_RECORD_ID,
                UsageDatabaseHelper.COL_PACKAGE_NAME,
                UsageDatabaseHelper.COL_APP_NAME,
                UsageDatabaseHelper.COL_PAGE_TITLE,
                UsageDatabaseHelper.COL_TIMESTAMP_MS,
                UsageDatabaseHelper.COL_TIMESTAMP_ISO,
                UsageDatabaseHelper.COL_UPDATED_AT_MS
            ),
            "${UsageDatabaseHelper.COL_SINGLETON_ID} = ?",
            arrayOf("1"),
            null,
            null,
            null,
            "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return LatestUsageSnapshot(
                recordId = cursor.getLong(0),
                packageName = cursor.getString(1),
                appName = cursor.getString(2),
                pageTitle = cursor.getString(3),
                timestampMs = cursor.getLong(4),
                timestampIso = cursor.getString(5),
                updatedAtMs = cursor.getLong(6)
            )
        }
    }

    /**
     * Reads up to [limit] unsynced records strictly newer than the specified cursor.
     */
    fun getPendingRecords(cursorKey: String, limit: Int): List<UsageRecord> {
        val safeLimit = limit.coerceIn(1, 500)
        val cursorStatus = getCursorStatus(cursorKey)
        return getRecordsAfterId(cursorStatus.lastSyncedId, safeLimit)
    }

    /**
     * Reads up to [limit] records with id > [afterId] in ascending chronological ID order.
     */
    fun getRecordsAfterId(afterId: Long, limit: Int): List<UsageRecord> {
        val safeLimit = limit.coerceIn(1, 500)
        val db = dbHelper.readableDatabase
        db.query(
            UsageDatabaseHelper.TABLE_RECORDS,
            RECORD_PROJECTION,
            "${UsageDatabaseHelper.COL_ID} > ?",
            arrayOf(afterId.toString()),
            null,
            null,
            "${UsageDatabaseHelper.COL_ID} ASC",
            safeLimit.toString()
        ).use { cursor ->
            return readRecordsFromCursor(cursor)
        }
    }

    /**
     * Reads the most recent [limit] records in reverse chronological order (newest first) for preview.
     */
    fun getRecentRecords(limit: Int = 10): List<UsageRecord> {
        val safeLimit = limit.coerceIn(1, 200)
        val db = dbHelper.readableDatabase
        db.query(
            UsageDatabaseHelper.TABLE_RECORDS,
            RECORD_PROJECTION,
            null,
            null,
            null,
            null,
            "${UsageDatabaseHelper.COL_ID} DESC",
            safeLimit.toString()
        ).use { cursor ->
            return readRecordsFromCursor(cursor)
        }
    }

    private fun readRecordsFromCursor(cursor: android.database.Cursor): List<UsageRecord> {
        val result = ArrayList<UsageRecord>()
        while (cursor.moveToNext()) {
            result.add(
                UsageRecord(
                    id = cursor.getLong(0),
                    packageName = cursor.getString(1),
                    appName = cursor.getString(2),
                    pageTitle = cursor.getString(3),
                    timestampMs = cursor.getLong(4),
                    timestampIso = cursor.getString(5),
                    source = cursor.getString(6)
                )
            )
        }
        return result
    }

    fun getCursorStatus(cursorKey: String): CursorStatus {
        val db = dbHelper.readableDatabase
        db.query(
            UsageDatabaseHelper.TABLE_CURSORS,
            arrayOf(
                UsageDatabaseHelper.COL_CURSOR_KEY,
                UsageDatabaseHelper.COL_LAST_SYNCED_ID,
                UsageDatabaseHelper.COL_LAST_ATTEMPT_MS,
                UsageDatabaseHelper.COL_LAST_SUCCESS_MS,
                UsageDatabaseHelper.COL_CONSECUTIVE_FAILURES,
                UsageDatabaseHelper.COL_LAST_ERROR
            ),
            "${UsageDatabaseHelper.COL_CURSOR_KEY} = ?",
            arrayOf(cursorKey),
            null,
            null,
            null,
            "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) {
                return CursorStatus(cursorKey, 0L, 0L, 0L, 0, "")
            }
            return CursorStatus(
                cursorKey = cursor.getString(0),
                lastSyncedId = cursor.getLong(1),
                lastAttemptMs = cursor.getLong(2),
                lastSuccessMs = cursor.getLong(3),
                consecutiveFailures = cursor.getInt(4),
                lastError = cursor.getString(5)
            )
        }
    }

    /**
     * Advances a sync cursor monotonically (will never move backward unless resetCursor is called).
     */
    fun advanceCursorSuccess(cursorKey: String, syncedUpToId: Long, nowMs: Long): Long {
        val db = dbHelper.writableDatabase
        var finalCursorId = syncedUpToId
        db.beginTransaction()
        try {
            val current = getCursorStatus(cursorKey)
            finalCursorId = maxOf(current.lastSyncedId, syncedUpToId)
            val values = ContentValues().apply {
                put(UsageDatabaseHelper.COL_CURSOR_KEY, cursorKey)
                put(UsageDatabaseHelper.COL_LAST_SYNCED_ID, finalCursorId)
                put(UsageDatabaseHelper.COL_LAST_ATTEMPT_MS, nowMs)
                put(UsageDatabaseHelper.COL_LAST_SUCCESS_MS, nowMs)
                put(UsageDatabaseHelper.COL_CONSECUTIVE_FAILURES, 0)
                put(UsageDatabaseHelper.COL_LAST_ERROR, "")
            }
            db.insertWithOnConflict(
                UsageDatabaseHelper.TABLE_CURSORS,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return finalCursorId
    }

    /**
     * Records a failed push/sync attempt without advancing last_synced_id so data is never lost.
     */
    fun recordCursorFailure(cursorKey: String, nowMs: Long, errorMessage: String): CursorStatus {
        val sanitizedErr = PushPolicy.sanitizeErrorMessage(errorMessage)
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val current = getCursorStatus(cursorKey)
            val nextFailures = (current.consecutiveFailures + 1).coerceAtMost(1000)
            val values = ContentValues().apply {
                put(UsageDatabaseHelper.COL_CURSOR_KEY, cursorKey)
                put(UsageDatabaseHelper.COL_LAST_SYNCED_ID, current.lastSyncedId)
                put(UsageDatabaseHelper.COL_LAST_ATTEMPT_MS, nowMs)
                put(UsageDatabaseHelper.COL_LAST_SUCCESS_MS, current.lastSuccessMs)
                put(UsageDatabaseHelper.COL_CONSECUTIVE_FAILURES, nextFailures)
                put(UsageDatabaseHelper.COL_LAST_ERROR, sanitizedErr)
            }
            db.insertWithOnConflict(
                UsageDatabaseHelper.TABLE_CURSORS,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return getCursorStatus(cursorKey)
    }

    /**
     * Clears failure backoff counters and last error for a cursor while preserving last_synced_id.
     */
    fun clearCursorFailures(cursorKey: String) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val current = getCursorStatus(cursorKey)
            val values = ContentValues().apply {
                put(UsageDatabaseHelper.COL_CURSOR_KEY, cursorKey)
                put(UsageDatabaseHelper.COL_LAST_SYNCED_ID, current.lastSyncedId)
                put(UsageDatabaseHelper.COL_LAST_ATTEMPT_MS, current.lastSuccessMs)
                put(UsageDatabaseHelper.COL_LAST_SUCCESS_MS, current.lastSuccessMs)
                put(UsageDatabaseHelper.COL_CONSECUTIVE_FAILURES, 0)
                put(UsageDatabaseHelper.COL_LAST_ERROR, "")
            }
            db.insertWithOnConflict(
                UsageDatabaseHelper.TABLE_CURSORS,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Resets a consumer's sync cursor back to 0 so all retained local records become pending again.
     */
    fun resetCursor(cursorKey: String) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put(UsageDatabaseHelper.COL_CURSOR_KEY, cursorKey)
            put(UsageDatabaseHelper.COL_LAST_SYNCED_ID, 0L)
            put(UsageDatabaseHelper.COL_LAST_ATTEMPT_MS, 0L)
            put(UsageDatabaseHelper.COL_LAST_SUCCESS_MS, 0L)
            put(UsageDatabaseHelper.COL_CONSECUTIVE_FAILURES, 0)
            put(UsageDatabaseHelper.COL_LAST_ERROR, "")
        }
        db.insertWithOnConflict(
            UsageDatabaseHelper.TABLE_CURSORS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun countPendingRecords(cursorKey: String): Long {
        val cursorStatus = getCursorStatus(cursorKey)
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT COUNT(*) FROM ${UsageDatabaseHelper.TABLE_RECORDS} WHERE ${UsageDatabaseHelper.COL_ID} > ?",
            arrayOf(cursorStatus.lastSyncedId.toString())
        ).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    fun countTotalRecords(): Long {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT COUNT(*) FROM ${UsageDatabaseHelper.TABLE_RECORDS}", null).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    fun getStorageSummary(): StorageSummary {
        val taskerCursor = getCursorStatus(UsageDatabaseHelper.CURSOR_TASKER)
        val pushCursor = getCursorStatus(UsageDatabaseHelper.CURSOR_SERVER_PUSH)
        val total = countTotalRecords()
        val pendingTasker = countPendingRecords(UsageDatabaseHelper.CURSOR_TASKER)
        val pendingPush = countPendingRecords(UsageDatabaseHelper.CURSOR_SERVER_PUSH)
        val latest = getLatestSnapshot()
        return StorageSummary(
            totalRecords = total,
            pendingTaskerCount = pendingTasker,
            pendingPushCount = pendingPush,
            latestSnapshot = latest,
            taskerCursor = taskerCursor,
            pushCursor = pushCursor
        )
    }

    /**
     * Explicit retention pruning (can be called manually or automatically on inserts).
     */
    fun pruneOldRecords(config: MonitorConfig, nowMs: Long = System.currentTimeMillis()) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            pruneInternal(db, config.sanitized(), nowMs)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Clears all stored local usage history and snapshot, and resets cursors.
     */
    fun clearAllRecords() {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete(UsageDatabaseHelper.TABLE_RECORDS, null, null)
            db.delete(UsageDatabaseHelper.TABLE_SNAPSHOT, null, null)
            resetCursor(UsageDatabaseHelper.CURSOR_TASKER)
            resetCursor(UsageDatabaseHelper.CURSOR_SERVER_PUSH)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        clearGeneration.incrementAndGet()
    }

    private fun pruneInternal(db: SQLiteDatabase, config: MonitorConfig, nowMs: Long) {
        val cutoffMs = nowMs - config.retentionDays * MILLIS_PER_DAY
        // Keep the latest record row intact even if older than retentionDays
        var latestRecordId = -1L
        db.rawQuery(
            "SELECT MAX(${UsageDatabaseHelper.COL_ID}) FROM ${UsageDatabaseHelper.TABLE_RECORDS}",
            null
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) {
                latestRecordId = c.getLong(0)
            }
        }

        if (latestRecordId > 0L) {
            db.delete(
                UsageDatabaseHelper.TABLE_RECORDS,
                "${UsageDatabaseHelper.COL_TIMESTAMP_MS} < ? AND ${UsageDatabaseHelper.COL_ID} < ?",
                arrayOf(cutoffMs.toString(), latestRecordId.toString())
            )
        }

        // Enforce hard maxRecords ceiling to prevent disk bloat
        var totalCount = 0L
        db.rawQuery("SELECT COUNT(*) FROM ${UsageDatabaseHelper.TABLE_RECORDS}", null).use { c ->
            if (c.moveToFirst()) totalCount = c.getLong(0)
        }

        if (totalCount > config.maxRecords) {
            val overflow = totalCount - config.maxRecords
            db.execSQL(
                """
                DELETE FROM ${UsageDatabaseHelper.TABLE_RECORDS}
                WHERE ${UsageDatabaseHelper.COL_ID} IN (
                    SELECT ${UsageDatabaseHelper.COL_ID}
                    FROM ${UsageDatabaseHelper.TABLE_RECORDS}
                    ORDER BY ${UsageDatabaseHelper.COL_ID} ASC
                    LIMIT ?
                )
                """.trimIndent(),
                arrayOf(overflow)
            )
        }
    }

    companion object {
        private const val PRUNE_EVERY_N_INSERTS = 20
        private const val MILLIS_PER_DAY = 86_400_000L

        private val RECORD_PROJECTION = arrayOf(
            UsageDatabaseHelper.COL_ID,
            UsageDatabaseHelper.COL_PACKAGE_NAME,
            UsageDatabaseHelper.COL_APP_NAME,
            UsageDatabaseHelper.COL_PAGE_TITLE,
            UsageDatabaseHelper.COL_TIMESTAMP_MS,
            UsageDatabaseHelper.COL_TIMESTAMP_ISO,
            UsageDatabaseHelper.COL_SOURCE
        )

        @Volatile
        private var instance: UsageRepository? = null

        @JvmStatic
        fun getInstance(context: Context): UsageRepository {
            return instance ?: synchronized(this) {
                instance ?: UsageRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
