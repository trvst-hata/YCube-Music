package com.ytmkmp.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.ytmkmp.db.YtmDatabase
import com.ytmkmp.ui.AndroidImageCacheDir
import java.io.File

actual class DatabaseDriverFactory(private val context: Context) {
    actual fun createDriver(): SqlDriver {
        AndroidImageCacheDir.dir = File(context.cacheDir, "thumbs")
        return AndroidSqliteDriver(
            schema = YtmDatabase.Schema,
            context = context,
            name = "ytm_kmp.db",
            callback = object : AndroidSqliteDriver.Callback(YtmDatabase.Schema) {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS PlaybackProgress (
                            videoId TEXT NOT NULL PRIMARY KEY,
                            positionMs INTEGER NOT NULL DEFAULT 0,
                            durationMs INTEGER NOT NULL DEFAULT 0,
                            updatedAt INTEGER NOT NULL DEFAULT 0,
                            isWatchedOnYouTube INTEGER NOT NULL DEFAULT 0,
                            youtubePercentWatched INTEGER NOT NULL DEFAULT 0,
                            isCompleted INTEGER NOT NULL DEFAULT 0
                        )
                        """.trimIndent(),
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS PlaylistCycle (
                            playlistId TEXT NOT NULL PRIMARY KEY,
                            currentCycle INTEGER NOT NULL DEFAULT 1,
                            completedCycles INTEGER NOT NULL DEFAULT 0,
                            cycleStartedAt INTEGER NOT NULL DEFAULT 0,
                            updatedAt INTEGER NOT NULL DEFAULT 0
                        )
                        """.trimIndent(),
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS PlaylistResumeState (
                            playlistId TEXT NOT NULL PRIMARY KEY,
                            videoId TEXT NOT NULL,
                            trackIndex INTEGER NOT NULL DEFAULT 0,
                            positionMs INTEGER NOT NULL,
                            durationMs INTEGER NOT NULL,
                            currentCycle INTEGER NOT NULL DEFAULT 1,
                            completedCycles INTEGER NOT NULL DEFAULT 0,
                            cycleStartedAt INTEGER NOT NULL DEFAULT 0,
                            updatedAt INTEGER NOT NULL
                        )
                        """.trimIndent(),
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS PlaybackHistory (
                            videoId TEXT NOT NULL PRIMARY KEY,
                            title TEXT NOT NULL,
                            artist TEXT NOT NULL,
                            thumbnailUrl TEXT,
                            durationMs INTEGER NOT NULL,
                            positionMs INTEGER NOT NULL,
                            maxPositionMs INTEGER NOT NULL DEFAULT 0,
                            playCount INTEGER NOT NULL DEFAULT 1,
                            lastPlayedAt INTEGER NOT NULL,
                            isWatchedOnYouTube INTEGER NOT NULL DEFAULT 0,
                            youtubePercentWatched INTEGER NOT NULL DEFAULT 0
                        )
                        """.trimIndent(),
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_playback_history_last ON PlaybackHistory(lastPlayedAt DESC)")
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS AppPlaybackSession (
                            id INTEGER NOT NULL PRIMARY KEY,
                            playlistId TEXT,
                            videoId TEXT NOT NULL,
                            trackIndex INTEGER NOT NULL DEFAULT 0,
                            positionMs INTEGER NOT NULL DEFAULT 0,
                            durationMs INTEGER NOT NULL DEFAULT 0,
                            currentCycle INTEGER NOT NULL DEFAULT 1,
                            completedCycles INTEGER NOT NULL DEFAULT 0,
                            cycleStartedAt INTEGER NOT NULL DEFAULT 0,
                            playbackSpeed REAL NOT NULL DEFAULT 1.0,
                            preGainVolume REAL NOT NULL DEFAULT 1.0,
                            repeatMode TEXT NOT NULL DEFAULT 'OFF',
                            videoQuality TEXT NOT NULL DEFAULT 'auto',
                            queueJson TEXT NOT NULL,
                            updatedAt INTEGER NOT NULL DEFAULT 0
                        )
                        """.trimIndent(),
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS SyncMetadata (
                            key TEXT NOT NULL PRIMARY KEY,
                            valueInt INTEGER NOT NULL DEFAULT 0
                        )
                        """.trimIndent(),
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS SearchHistoryEntity (
                            query TEXT NOT NULL PRIMARY KEY,
                            searchedAt INTEGER NOT NULL DEFAULT 0
                        )
                        """.trimIndent(),
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_search_history_time ON SearchHistoryEntity(searchedAt DESC)")
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS PlaybackLog (
                            id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                            eventType TEXT NOT NULL,
                            playlistId TEXT,
                            videoId TEXT,
                            positionMs INTEGER NOT NULL DEFAULT 0,
                            detail TEXT NOT NULL,
                            createdAt INTEGER NOT NULL
                        )
                        """.trimIndent(),
                    )
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_playback_log_created ON PlaybackLog(createdAt DESC, id DESC)")

                    ensureTableColumn(db, "AppPlaybackSession", "preGainVolume", "REAL NOT NULL DEFAULT 1.0")
                    ensureTableColumn(db, "AppPlaybackSession", "repeatMode", "TEXT NOT NULL DEFAULT 'OFF'")
                    ensureTableColumn(db, "AppPlaybackSession", "videoQuality", "TEXT NOT NULL DEFAULT 'auto'")
                    ensureTableColumn(db, "PlaybackProgress", "isWatchedOnYouTube", "INTEGER NOT NULL DEFAULT 0")
                    ensureTableColumn(db, "PlaybackProgress", "youtubePercentWatched", "INTEGER NOT NULL DEFAULT 0")
                    ensureTableColumn(db, "PlaybackProgress", "isCompleted", "INTEGER NOT NULL DEFAULT 0")
                    ensureTableColumn(db, "PlaybackHistory", "isWatchedOnYouTube", "INTEGER NOT NULL DEFAULT 0")
                    ensureTableColumn(db, "PlaybackHistory", "youtubePercentWatched", "INTEGER NOT NULL DEFAULT 0")
                    ensureTableColumn(db, "PlaybackHistory", "maxPositionMs", "INTEGER NOT NULL DEFAULT 0")

                    // Safely preserve cycle counts into PlaylistCycle before dropping legacy playlist cache tables
                    if (tableExists(db, "PlaylistEntity")) {
                        runCatching {
                            db.execSQL(
                                """
                                INSERT OR IGNORE INTO PlaylistCycle(playlistId, currentCycle, completedCycles, cycleStartedAt, updatedAt)
                                SELECT id, currentCycle, completedCycles, cycleStartedAt, lastSyncedAt FROM PlaylistEntity
                                WHERE id NOT LIKE 'DEMO_%'
                                """.trimIndent(),
                            )
                        }
                    }
                    runCatching {
                        db.execSQL(
                            """
                            INSERT OR IGNORE INTO PlaylistCycle(playlistId, currentCycle, completedCycles, cycleStartedAt, updatedAt)
                            SELECT playlistId, currentCycle, completedCycles, cycleStartedAt, updatedAt FROM PlaylistResumeState
                            WHERE playlistId NOT LIKE 'DEMO_%'
                            """.trimIndent(),
                        )
                    }
                    db.execSQL("DROP TABLE IF EXISTS TrackEntity")
                    db.execSQL("DROP TABLE IF EXISTS PlaylistEntity")
                }
            },
        )
    }

    private fun tableExists(db: SupportSQLiteDatabase, table: String): Boolean {
        db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { c ->
            return c.moveToFirst()
        }
    }

    private fun ensureTableColumn(db: SupportSQLiteDatabase, table: String, column: String, definition: String) {
        var found = false
        db.query("PRAGMA table_info($table)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0 && cursor.getString(nameIdx) == column) {
                    found = true
                    break
                }
            }
        }
        if (!found) {
            db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
        }
    }
}
