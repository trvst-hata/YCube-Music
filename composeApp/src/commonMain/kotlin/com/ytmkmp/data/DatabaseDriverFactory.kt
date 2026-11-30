package com.ytmkmp.data

import app.cash.sqldelight.db.SqlDriver
import com.ytmkmp.db.YtmDatabase

expect class DatabaseDriverFactory {
    fun createDriver(): SqlDriver
}

fun createDatabase(factory: DatabaseDriverFactory): YtmDatabase =
    YtmDatabase(factory.createDriver())
