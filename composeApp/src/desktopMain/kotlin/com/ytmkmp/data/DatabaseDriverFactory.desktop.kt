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
            val hasIsEditable = driver.executeQuery(
                identifier = null,
                sql = "PRAGMA table_info(PlaylistEntity)",
                mapper = { cursor ->
                    var found = false
                    while (cursor.next().value) {
                        if (cursor.getString(1) == "isEditable") {
                            found = true
                        }
                    }
                    QueryResult.Value(found)
                },
                parameters = 0,
            ).value
            if (!hasIsEditable) {
                driver.execute(
                    identifier = null,
                    sql = "ALTER TABLE PlaylistEntity ADD COLUMN isEditable INTEGER NOT NULL DEFAULT 1",
                    parameters = 0,
                )
            }
        }
        return driver
    }
}
