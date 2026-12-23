package com.alan.carrybox.monitor

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Local SQLite database storing:
 * 1. usage_records: durable append-only history queue with auto-increment IDs
 * 2. latest_snapshot: singleton row holding the latest foreground snapshot
 * 3. sync_cursors: independent durable sync cursors for Tasker and Active Server Push
 */
class UsageDatabaseHelper(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    null,
    DATABASE_VERSION
) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_RECORDS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_PACKAGE_NAME TEXT NOT NULL,
                $COL_APP_NAME TEXT NOT NULL,
                $COL_PAGE_TITLE TEXT NOT NULL,
                $COL_TIMESTAMP_MS INTEGER NOT NULL,
                $COL_TIMESTAMP_ISO TEXT NOT NULL,
                $COL_SOURCE TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX idx_usage_records_ts ON $TABLE_RECORDS ($COL_TIMESTAMP_MS)"
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_SNAPSHOT (
                $COL_SINGLETON_ID INTEGER PRIMARY KEY CHECK ($COL_SINGLETON_ID = 1),
                $COL_RECORD_ID INTEGER NOT NULL,
                $COL_PACKAGE_NAME TEXT NOT NULL,
                $COL_APP_NAME TEXT NOT NULL,
                $COL_PAGE_TITLE TEXT NOT NULL,
                $COL_TIMESTAMP_MS INTEGER NOT NULL,
                $COL_TIMESTAMP_ISO TEXT NOT NULL,
                $COL_UPDATED_AT_MS INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_CURSORS (
                $COL_CURSOR_KEY TEXT PRIMARY KEY,
                $COL_LAST_SYNCED_ID INTEGER NOT NULL DEFAULT 0,
                $COL_LAST_ATTEMPT_MS INTEGER NOT NULL DEFAULT 0,
                $COL_LAST_SUCCESS_MS INTEGER NOT NULL DEFAULT 0,
                $COL_CONSECUTIVE_FAILURES INTEGER NOT NULL DEFAULT 0,
                $COL_LAST_ERROR TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )

        seedCursorRow(db, CURSOR_TASKER)
        seedCursorRow(db, CURSOR_SERVER_PUSH)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Initial version 1; future migrations will use ALTER TABLE to preserve data.
        seedCursorRow(db, CURSOR_TASKER)
        seedCursorRow(db, CURSOR_SERVER_PUSH)
    }

    private fun seedCursorRow(db: SQLiteDatabase, cursorKey: String) {
        val values = ContentValues().apply {
            put(COL_CURSOR_KEY, cursorKey)
            put(COL_LAST_SYNCED_ID, 0L)
            put(COL_LAST_ATTEMPT_MS, 0L)
            put(COL_LAST_SUCCESS_MS, 0L)
            put(COL_CONSECUTIVE_FAILURES, 0)
            put(COL_LAST_ERROR, "")
        }
        db.insertWithOnConflict(TABLE_CURSORS, null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }

    companion object {
        const val DATABASE_NAME = "carrybox_usage.db"
        const val DATABASE_VERSION = 1

        const val TABLE_RECORDS = "usage_records"
        const val TABLE_SNAPSHOT = "latest_snapshot"
        const val TABLE_CURSORS = "sync_cursors"

        const val COL_ID = "id"
        const val COL_SINGLETON_ID = "singleton_id"
        const val COL_RECORD_ID = "record_id"
        const val COL_PACKAGE_NAME = "package_name"
        const val COL_APP_NAME = "app_name"
        const val COL_PAGE_TITLE = "page_title"
        const val COL_TIMESTAMP_MS = "timestamp_ms"
        const val COL_TIMESTAMP_ISO = "timestamp_iso"
        const val COL_SOURCE = "source"
        const val COL_UPDATED_AT_MS = "updated_at_ms"

        const val COL_CURSOR_KEY = "cursor_key"
        const val COL_LAST_SYNCED_ID = "last_synced_id"
        const val COL_LAST_ATTEMPT_MS = "last_attempt_ms"
        const val COL_LAST_SUCCESS_MS = "last_success_ms"
        const val COL_CONSECUTIVE_FAILURES = "consecutive_failures"
        const val COL_LAST_ERROR = "last_error"

        const val CURSOR_TASKER = "tasker"
        const val CURSOR_SERVER_PUSH = "server_push"
    }
}
