package com.ytmkmp.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.ytmkmp.db.YtmDatabase

actual class DatabaseDriverFactory(private val context: Context) {
    actual fun createDriver(): SqlDriver =
        AndroidSqliteDriver(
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
                            updatedAt INTEGER NOT NULL DEFAULT 0
                        )
                        """.trimIndent(),
                    )
                }
            },
        )
}
