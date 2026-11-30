package com.ytmkmp.db.composeApp

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import com.ytmkmp.db.YtmDatabase
import com.ytmkmp.db.YtmDatabaseQueries
import kotlin.Long
import kotlin.Unit
import kotlin.reflect.KClass

internal val KClass<YtmDatabase>.schema: SqlSchema<QueryResult.Value<Unit>>
  get() = YtmDatabaseImpl.Schema

internal fun KClass<YtmDatabase>.newInstance(driver: SqlDriver): YtmDatabase =
    YtmDatabaseImpl(driver)

private class YtmDatabaseImpl(
  driver: SqlDriver,
) : TransacterImpl(driver), YtmDatabase {
  override val ytmDatabaseQueries: YtmDatabaseQueries = YtmDatabaseQueries(driver)

  public object Schema : SqlSchema<QueryResult.Value<Unit>> {
    override val version: Long
      get() = 1

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> {
      driver.execute(null, """
          |CREATE TABLE PlaylistEntity (
          |    id TEXT NOT NULL PRIMARY KEY,
          |    title TEXT NOT NULL,
          |    currentCycle INTEGER NOT NULL DEFAULT 1,
          |    lastTrackId TEXT,
          |    lastTimestamp TEXT,
          |    lastSyncedAt INTEGER NOT NULL DEFAULT 0
          |)
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE TrackEntity (
          |    id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
          |    playlistId TEXT NOT NULL REFERENCES PlaylistEntity(id) ON DELETE CASCADE,
          |    videoId TEXT NOT NULL,
          |    setVideoId TEXT,
          |    title TEXT NOT NULL,
          |    artistName TEXT NOT NULL,
          |    duration TEXT NOT NULL,
          |    durationSeconds INTEGER NOT NULL DEFAULT 0,
          |    position INTEGER NOT NULL DEFAULT 0,
          |    isPlayedInCycle INTEGER NOT NULL DEFAULT 0,
          |    playCount INTEGER NOT NULL DEFAULT 0,
          |    lastPlayedAt INTEGER NOT NULL DEFAULT 0
          |)
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE PlayHistoryEntity (
          |    id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
          |    playlistId TEXT NOT NULL,
          |    videoId TEXT NOT NULL,
          |    title TEXT NOT NULL,
          |    artistName TEXT NOT NULL,
          |    playedAt INTEGER NOT NULL
          |)
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE ShuffleRuleEntity (
          |    id INTEGER NOT NULL PRIMARY KEY,
          |    cycleEnabled INTEGER NOT NULL DEFAULT 1,
          |    recentCooldownCount INTEGER NOT NULL DEFAULT 5,
          |    preferLowPlayCount INTEGER NOT NULL DEFAULT 1,
          |    avoidSameArtistAdjacent INTEGER NOT NULL DEFAULT 1
          |)
          """.trimMargin(), 0)
      driver.execute(null,
          "CREATE INDEX idx_track_playlist_pos ON TrackEntity(playlistId, position)", 0)
      driver.execute(null, "CREATE INDEX idx_history_played_at ON PlayHistoryEntity(playedAt DESC)",
          0)
      return QueryResult.Unit
    }

    override fun migrate(
      driver: SqlDriver,
      oldVersion: Long,
      newVersion: Long,
      vararg callbacks: AfterVersion,
    ): QueryResult.Value<Unit> = QueryResult.Unit
  }
}
