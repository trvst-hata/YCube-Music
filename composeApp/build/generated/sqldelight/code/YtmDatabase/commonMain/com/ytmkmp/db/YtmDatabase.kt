package com.ytmkmp.db

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import com.ytmkmp.db.composeApp.newInstance
import com.ytmkmp.db.composeApp.schema
import kotlin.Unit

public interface YtmDatabase : Transacter {
  public val ytmDatabaseQueries: YtmDatabaseQueries

  public companion object {
    public val Schema: SqlSchema<QueryResult.Value<Unit>>
      get() = YtmDatabase::class.schema

    public operator fun invoke(driver: SqlDriver): YtmDatabase =
        YtmDatabase::class.newInstance(driver)
  }
}
