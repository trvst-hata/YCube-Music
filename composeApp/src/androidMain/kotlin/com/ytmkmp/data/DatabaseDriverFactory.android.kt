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
                            updatedAt INTEGER NOT NULL DEFAULT 0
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
                    var hasIsEditable = false
                    db.query("PRAGMA table_info(PlaylistEntity)").use { cursor ->
                        val nameIdx = cursor.getColumnIndex("name")
                        while (cursor.moveToNext()) {
                            if (nameIdx >= 0 && cursor.getString(nameIdx) == "isEditable") {
                                hasIsEditable = true
                                break
                            }
                        }
                    }
                    if (!hasIsEditable) {
                        db.execSQL("ALTER TABLE PlaylistEntity ADD COLUMN isEditable INTEGER NOT NULL DEFAULT 1")
                    }
                }
            },
        )
    }
}
