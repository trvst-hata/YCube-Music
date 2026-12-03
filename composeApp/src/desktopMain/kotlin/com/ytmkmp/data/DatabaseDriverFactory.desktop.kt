package com.ytmkmp.data

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ytmkmp.db.YtmDatabase
import java.io.File
import java.util.Properties

actual class DatabaseDriverFactory {
    actual fun createDriver(): SqlDriver {
        val dir = File(System.getProperty("user.home"), ".ytm-kmp").apply { mkdirs() }
        val dbFile = File(dir, "ytm_kmp.db")
        val isNew = !dbFile.exists()
        val props = Properties().apply { put("foreign_keys", "true") }
        val driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}", props)
        if (isNew) {
            YtmDatabase.Schema.create(driver)
        } else {
            driver.execute(
                identifier = null,
                sql = """
                    CREATE TABLE IF NOT EXISTS PlaybackProgress (
                        videoId TEXT NOT NULL PRIMARY KEY,
                        positionMs INTEGER NOT NULL DEFAULT 0,
                        durationMs INTEGER NOT NULL DEFAULT 0,
                        updatedAt INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent(),
                parameters = 0,
            )
            driver.execute(
                identifier = null,
                sql = """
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
                parameters = 0,
            )
            driver.execute(
                identifier = null,
                sql = """
                    CREATE TABLE IF NOT EXISTS PlaybackHistory (
                        videoId TEXT NOT NULL PRIMARY KEY,
                        title TEXT NOT NULL,
                        artist TEXT NOT NULL,
                        thumbnailUrl TEXT,
                        durationMs INTEGER NOT NULL,
                        positionMs INTEGER NOT NULL,
                        maxPositionMs INTEGER NOT NULL DEFAULT 0,
                        playCount INTEGER NOT NULL DEFAULT 1,
                        lastPlayedAt INTEGER NOT NULL
                    )
                """.trimIndent(),
                parameters = 0,
            )
            driver.execute(
                identifier = null,
                sql = "CREATE INDEX IF NOT EXISTS idx_playback_history_last ON PlaybackHistory(lastPlayedAt DESC)",
                parameters = 0,
            )
            driver.execute(
                identifier = null,
                sql = """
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
                        queueJson TEXT NOT NULL,
                        updatedAt INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent(),
                parameters = 0,
            )
            driver.execute(
                identifier = null,
                sql = """
                    CREATE TABLE IF NOT EXISTS SearchHistoryEntity (
                        query TEXT NOT NULL PRIMARY KEY,
                        searchedAt INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent(),
                parameters = 0,
            )
            driver.execute(
                identifier = null,
                sql = "CREATE INDEX IF NOT EXISTS idx_search_history_time ON SearchHistoryEntity(searchedAt DESC)",
                parameters = 0,
            )
            driver.execute(
                identifier = null,
                sql = """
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
                parameters = 0,
            )
            driver.execute(
                identifier = null,
                sql = "CREATE INDEX IF NOT EXISTS idx_playback_log_created ON PlaybackLog(createdAt DESC, id DESC)",
                parameters = 0,
            )
            driver.execute(
                identifier = null,
                sql = """
                    CREATE TABLE IF NOT EXISTS SyncMetadata (
                        key TEXT NOT NULL PRIMARY KEY,
                        valueInt INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent(),
                parameters = 0,
            )
            ensureTableColumn(driver, "PlaylistEntity", "isEditable", "INTEGER NOT NULL DEFAULT 1")
            ensureTableColumn(driver, "PlaylistEntity", "completedCycles", "INTEGER NOT NULL DEFAULT 0")
            ensureTableColumn(driver, "PlaylistEntity", "cycleStartedAt", "INTEGER NOT NULL DEFAULT 0")
            ensureTableColumn(driver, "AppPlaybackSession", "preGainVolume", "REAL NOT NULL DEFAULT 1.0")
            ensureTableColumn(driver, "AppPlaybackSession", "repeatMode", "TEXT NOT NULL DEFAULT 'OFF'")
            ensureTableColumn(driver, "PlaybackProgress", "isWatchedOnYouTube", "INTEGER NOT NULL DEFAULT 0")
            ensureTableColumn(driver, "PlaybackProgress", "youtubePercentWatched", "INTEGER NOT NULL DEFAULT 0")
            ensureTableColumn(driver, "PlaybackHistory", "isWatchedOnYouTube", "INTEGER NOT NULL DEFAULT 0")
            ensureTableColumn(driver, "PlaybackHistory", "youtubePercentWatched", "INTEGER NOT NULL DEFAULT 0")
            ensureTableColumn(driver, "PlaybackHistory", "maxPositionMs", "INTEGER NOT NULL DEFAULT 0")
        }
        return driver
    }

    private fun ensureTableColumn(driver: SqlDriver, table: String, column: String, definition: String) {
        val found = driver.executeQuery(
            identifier = null,
            sql = "PRAGMA table_info($table)",
            mapper = { cursor ->
                var match = false
                while (cursor.next().value) {
                    if (cursor.getString(1) == column) {
                        match = true
                    }
                }
                QueryResult.Value(match)
            },
            parameters = 0,
        ).value
        if (!found) {
            driver.execute(
                identifier = null,
                sql = "ALTER TABLE $table ADD COLUMN $column $definition",
                parameters = 0,
            )
        }
    }
}
