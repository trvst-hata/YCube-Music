package com.ytmkmp.data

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
        }
        return driver
    }
}
