package com.ytmkmp.db

import app.cash.sqldelight.Query
import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import kotlin.Any
import kotlin.Long
import kotlin.String

public class YtmDatabaseQueries(
  driver: SqlDriver,
) : TransacterImpl(driver) {
  public fun <T : Any> selectAllPlaylists(mapper: (
    id: String,
    title: String,
    currentCycle: Long,
    lastTrackId: String?,
    lastTimestamp: String?,
    lastSyncedAt: Long,
  ) -> T): Query<T> = Query(130_367_328, arrayOf("PlaylistEntity"), driver, "YtmDatabase.sq",
      "selectAllPlaylists",
      "SELECT PlaylistEntity.id, PlaylistEntity.title, PlaylistEntity.currentCycle, PlaylistEntity.lastTrackId, PlaylistEntity.lastTimestamp, PlaylistEntity.lastSyncedAt FROM PlaylistEntity ORDER BY title ASC") {
      cursor ->
    mapper(
      cursor.getString(0)!!,
      cursor.getString(1)!!,
      cursor.getLong(2)!!,
      cursor.getString(3),
      cursor.getString(4),
      cursor.getLong(5)!!
    )
  }

  public fun selectAllPlaylists(): Query<PlaylistEntity> = selectAllPlaylists { id, title,
      currentCycle, lastTrackId, lastTimestamp, lastSyncedAt ->
    PlaylistEntity(
      id,
      title,
      currentCycle,
      lastTrackId,
      lastTimestamp,
      lastSyncedAt
    )
  }

  public fun <T : Any> selectPlaylistById(id: String, mapper: (
    id: String,
    title: String,
    currentCycle: Long,
    lastTrackId: String?,
    lastTimestamp: String?,
    lastSyncedAt: Long,
  ) -> T): Query<T> = SelectPlaylistByIdQuery(id) { cursor ->
    mapper(
      cursor.getString(0)!!,
      cursor.getString(1)!!,
      cursor.getLong(2)!!,
      cursor.getString(3),
      cursor.getString(4),
      cursor.getLong(5)!!
    )
  }

  public fun selectPlaylistById(id: String): Query<PlaylistEntity> = selectPlaylistById(id) { id_,
      title, currentCycle, lastTrackId, lastTimestamp, lastSyncedAt ->
    PlaylistEntity(
      id_,
      title,
      currentCycle,
      lastTrackId,
      lastTimestamp,
      lastSyncedAt
    )
  }

  public fun <T : Any> selectTracksByPlaylist(playlistId: String, mapper: (
    id: Long,
    playlistId: String,
    videoId: String,
    setVideoId: String?,
    title: String,
    artistName: String,
    duration: String,
    durationSeconds: Long,
    position: Long,
    isPlayedInCycle: Long,
    playCount: Long,
    lastPlayedAt: Long,
  ) -> T): Query<T> = SelectTracksByPlaylistQuery(playlistId) { cursor ->
    mapper(
      cursor.getLong(0)!!,
      cursor.getString(1)!!,
      cursor.getString(2)!!,
      cursor.getString(3),
      cursor.getString(4)!!,
      cursor.getString(5)!!,
      cursor.getString(6)!!,
      cursor.getLong(7)!!,
      cursor.getLong(8)!!,
      cursor.getLong(9)!!,
      cursor.getLong(10)!!,
      cursor.getLong(11)!!
    )
  }

  public fun selectTracksByPlaylist(playlistId: String): Query<TrackEntity> =
      selectTracksByPlaylist(playlistId) { id, playlistId_, videoId, setVideoId, title, artistName,
      duration, durationSeconds, position, isPlayedInCycle, playCount, lastPlayedAt ->
    TrackEntity(
      id,
      playlistId_,
      videoId,
      setVideoId,
      title,
      artistName,
      duration,
      durationSeconds,
      position,
      isPlayedInCycle,
      playCount,
      lastPlayedAt
    )
  }

  public fun <T : Any> selectRecentHistory(`value`: Long, mapper: (
    id: Long,
    playlistId: String,
    videoId: String,
    title: String,
    artistName: String,
    playedAt: Long,
  ) -> T): Query<T> = SelectRecentHistoryQuery(value) { cursor ->
    mapper(
      cursor.getLong(0)!!,
      cursor.getString(1)!!,
      cursor.getString(2)!!,
      cursor.getString(3)!!,
      cursor.getString(4)!!,
      cursor.getLong(5)!!
    )
  }

  public fun selectRecentHistory(value_: Long): Query<PlayHistoryEntity> =
      selectRecentHistory(value_) { id, playlistId, videoId, title, artistName, playedAt ->
    PlayHistoryEntity(
      id,
      playlistId,
      videoId,
      title,
      artistName,
      playedAt
    )
  }

  public fun <T : Any> selectShuffleRules(mapper: (
    id: Long,
    cycleEnabled: Long,
    recentCooldownCount: Long,
    preferLowPlayCount: Long,
    avoidSameArtistAdjacent: Long,
  ) -> T): Query<T> = Query(1_178_214_558, arrayOf("ShuffleRuleEntity"), driver, "YtmDatabase.sq",
      "selectShuffleRules",
      "SELECT ShuffleRuleEntity.id, ShuffleRuleEntity.cycleEnabled, ShuffleRuleEntity.recentCooldownCount, ShuffleRuleEntity.preferLowPlayCount, ShuffleRuleEntity.avoidSameArtistAdjacent FROM ShuffleRuleEntity WHERE id = 1") {
      cursor ->
    mapper(
      cursor.getLong(0)!!,
      cursor.getLong(1)!!,
      cursor.getLong(2)!!,
      cursor.getLong(3)!!,
      cursor.getLong(4)!!
    )
  }

  public fun selectShuffleRules(): Query<ShuffleRuleEntity> = selectShuffleRules { id, cycleEnabled,
      recentCooldownCount, preferLowPlayCount, avoidSameArtistAdjacent ->
    ShuffleRuleEntity(
      id,
      cycleEnabled,
      recentCooldownCount,
      preferLowPlayCount,
      avoidSameArtistAdjacent
    )
  }

  public fun upsertPlaylist(
    id: String,
    title: String,
    currentCycle: Long,
    lastTrackId: String?,
    lastTimestamp: String?,
    lastSyncedAt: Long,
  ) {
    driver.execute(-568_742_363, """
        |INSERT INTO PlaylistEntity(id, title, currentCycle, lastTrackId, lastTimestamp, lastSyncedAt)
        |VALUES (?, ?, ?, ?, ?, ?)
        |ON CONFLICT(id) DO UPDATE SET
        |    title = excluded.title,
        |    lastSyncedAt = excluded.lastSyncedAt
        """.trimMargin(), 6) {
          bindString(0, id)
          bindString(1, title)
          bindLong(2, currentCycle)
          bindString(3, lastTrackId)
          bindString(4, lastTimestamp)
          bindLong(5, lastSyncedAt)
        }
    notifyQueries(-568_742_363) { emit ->
      emit("PlaylistEntity")
    }
  }

  public fun updatePlaylistCycle(currentCycle: Long, id: String) {
    driver.execute(1_867_224_167, """
        |UPDATE PlaylistEntity
        |SET currentCycle = ?, lastTrackId = NULL, lastTimestamp = NULL
        |WHERE id = ?
        """.trimMargin(), 2) {
          bindLong(0, currentCycle)
          bindString(1, id)
        }
    notifyQueries(1_867_224_167) { emit ->
      emit("PlaylistEntity")
    }
  }

  public fun updatePlaylistResume(
    lastTrackId: String?,
    lastTimestamp: String?,
    id: String,
  ) {
    driver.execute(-1_834_140_468, """
        |UPDATE PlaylistEntity
        |SET lastTrackId = ?, lastTimestamp = ?
        |WHERE id = ?
        """.trimMargin(), 3) {
          bindString(0, lastTrackId)
          bindString(1, lastTimestamp)
          bindString(2, id)
        }
    notifyQueries(-1_834_140_468) { emit ->
      emit("PlaylistEntity")
    }
  }

  public fun deletePlaylistById(id: String) {
    driver.execute(-640_649_709, """DELETE FROM PlaylistEntity WHERE id = ?""", 1) {
          bindString(0, id)
        }
    notifyQueries(-640_649_709) { emit ->
      emit("PlaylistEntity")
      emit("TrackEntity")
    }
  }

  public fun insertTrack(
    playlistId: String,
    videoId: String,
    setVideoId: String?,
    title: String,
    artistName: String,
    duration: String,
    durationSeconds: Long,
    position: Long,
    isPlayedInCycle: Long,
    playCount: Long,
    lastPlayedAt: Long,
  ) {
    driver.execute(-1_737_352_562, """
        |INSERT INTO TrackEntity(
        |    playlistId, videoId, setVideoId, title, artistName,
        |    duration, durationSeconds, position, isPlayedInCycle, playCount, lastPlayedAt
        |) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimMargin(), 11) {
          bindString(0, playlistId)
          bindString(1, videoId)
          bindString(2, setVideoId)
          bindString(3, title)
          bindString(4, artistName)
          bindString(5, duration)
          bindLong(6, durationSeconds)
          bindLong(7, position)
          bindLong(8, isPlayedInCycle)
          bindLong(9, playCount)
          bindLong(10, lastPlayedAt)
        }
    notifyQueries(-1_737_352_562) { emit ->
      emit("TrackEntity")
    }
  }

  public fun updateTrackFromSync(
    setVideoId: String?,
    title: String,
    artistName: String,
    duration: String,
    durationSeconds: Long,
    position: Long,
    id: Long,
  ) {
    driver.execute(1_442_100_739, """
        |UPDATE TrackEntity
        |SET setVideoId = ?, title = ?, artistName = ?, duration = ?, durationSeconds = ?, position = ?
        |WHERE id = ?
        """.trimMargin(), 7) {
          bindString(0, setVideoId)
          bindString(1, title)
          bindString(2, artistName)
          bindString(3, duration)
          bindLong(4, durationSeconds)
          bindLong(5, position)
          bindLong(6, id)
        }
    notifyQueries(1_442_100_739) { emit ->
      emit("TrackEntity")
    }
  }

  public fun updateTrackPosition(position: Long, id: Long) {
    driver.execute(-860_385_849, """UPDATE TrackEntity SET position = ? WHERE id = ?""", 2) {
          bindLong(0, position)
          bindLong(1, id)
        }
    notifyQueries(-860_385_849) { emit ->
      emit("TrackEntity")
    }
  }

  public fun markTrackPlayed(
    isPlayedInCycle: Long,
    playCount: Long,
    lastPlayedAt: Long,
    id: Long,
  ) {
    driver.execute(-1_154_624_147, """
        |UPDATE TrackEntity
        |SET isPlayedInCycle = ?, playCount = playCount + ?, lastPlayedAt = ?
        |WHERE id = ?
        """.trimMargin(), 4) {
          bindLong(0, isPlayedInCycle)
          bindLong(1, playCount)
          bindLong(2, lastPlayedAt)
          bindLong(3, id)
        }
    notifyQueries(-1_154_624_147) { emit ->
      emit("TrackEntity")
    }
  }

  public fun resetPlaylistCyclePlayed(playlistId: String) {
    driver.execute(1_741_935_964,
        """UPDATE TrackEntity SET isPlayedInCycle = 0 WHERE playlistId = ?""", 1) {
          bindString(0, playlistId)
        }
    notifyQueries(1_741_935_964) { emit ->
      emit("TrackEntity")
    }
  }

  public fun deleteTrackById(id: Long) {
    driver.execute(664_232_142, """DELETE FROM TrackEntity WHERE id = ?""", 1) {
          bindLong(0, id)
        }
    notifyQueries(664_232_142) { emit ->
      emit("TrackEntity")
    }
  }

  public fun deleteTracksByPlaylist(playlistId: String) {
    driver.execute(692_966_336, """DELETE FROM TrackEntity WHERE playlistId = ?""", 1) {
          bindString(0, playlistId)
        }
    notifyQueries(692_966_336) { emit ->
      emit("TrackEntity")
    }
  }

  public fun insertPlayHistory(
    playlistId: String,
    videoId: String,
    title: String,
    artistName: String,
    playedAt: Long,
  ) {
    driver.execute(318_216_643, """
        |INSERT INTO PlayHistoryEntity(playlistId, videoId, title, artistName, playedAt)
        |VALUES (?, ?, ?, ?, ?)
        """.trimMargin(), 5) {
          bindString(0, playlistId)
          bindString(1, videoId)
          bindString(2, title)
          bindString(3, artistName)
          bindLong(4, playedAt)
        }
    notifyQueries(318_216_643) { emit ->
      emit("PlayHistoryEntity")
    }
  }

  public fun upsertShuffleRules(
    cycleEnabled: Long,
    recentCooldownCount: Long,
    preferLowPlayCount: Long,
    avoidSameArtistAdjacent: Long,
  ) {
    driver.execute(-1_381_609_391, """
        |INSERT INTO ShuffleRuleEntity(
        |    id, cycleEnabled, recentCooldownCount, preferLowPlayCount, avoidSameArtistAdjacent
        |) VALUES (1, ?, ?, ?, ?)
        |ON CONFLICT(id) DO UPDATE SET
        |    cycleEnabled = excluded.cycleEnabled,
        |    recentCooldownCount = excluded.recentCooldownCount,
        |    preferLowPlayCount = excluded.preferLowPlayCount,
        |    avoidSameArtistAdjacent = excluded.avoidSameArtistAdjacent
        """.trimMargin(), 4) {
          bindLong(0, cycleEnabled)
          bindLong(1, recentCooldownCount)
          bindLong(2, preferLowPlayCount)
          bindLong(3, avoidSameArtistAdjacent)
        }
    notifyQueries(-1_381_609_391) { emit ->
      emit("ShuffleRuleEntity")
    }
  }

  private inner class SelectPlaylistByIdQuery<out T : Any>(
    public val id: String,
    mapper: (SqlCursor) -> T,
  ) : Query<T>(mapper) {
    override fun addListener(listener: Query.Listener) {
      driver.addListener("PlaylistEntity", listener = listener)
    }

    override fun removeListener(listener: Query.Listener) {
      driver.removeListener("PlaylistEntity", listener = listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> =
        driver.executeQuery(1_481_618_404,
        """SELECT PlaylistEntity.id, PlaylistEntity.title, PlaylistEntity.currentCycle, PlaylistEntity.lastTrackId, PlaylistEntity.lastTimestamp, PlaylistEntity.lastSyncedAt FROM PlaylistEntity WHERE id = ?""",
        mapper, 1) {
      bindString(0, id)
    }

    override fun toString(): String = "YtmDatabase.sq:selectPlaylistById"
  }

  private inner class SelectTracksByPlaylistQuery<out T : Any>(
    public val playlistId: String,
    mapper: (SqlCursor) -> T,
  ) : Query<T>(mapper) {
    override fun addListener(listener: Query.Listener) {
      driver.addListener("TrackEntity", listener = listener)
    }

    override fun removeListener(listener: Query.Listener) {
      driver.removeListener("TrackEntity", listener = listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> =
        driver.executeQuery(-1_217_937_135,
        """SELECT TrackEntity.id, TrackEntity.playlistId, TrackEntity.videoId, TrackEntity.setVideoId, TrackEntity.title, TrackEntity.artistName, TrackEntity.duration, TrackEntity.durationSeconds, TrackEntity.position, TrackEntity.isPlayedInCycle, TrackEntity.playCount, TrackEntity.lastPlayedAt FROM TrackEntity WHERE playlistId = ? ORDER BY position ASC, id ASC""",
        mapper, 1) {
      bindString(0, playlistId)
    }

    override fun toString(): String = "YtmDatabase.sq:selectTracksByPlaylist"
  }

  private inner class SelectRecentHistoryQuery<out T : Any>(
    public val `value`: Long,
    mapper: (SqlCursor) -> T,
  ) : Query<T>(mapper) {
    override fun addListener(listener: Query.Listener) {
      driver.addListener("PlayHistoryEntity", listener = listener)
    }

    override fun removeListener(listener: Query.Listener) {
      driver.removeListener("PlayHistoryEntity", listener = listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> =
        driver.executeQuery(424_882_841,
        """SELECT PlayHistoryEntity.id, PlayHistoryEntity.playlistId, PlayHistoryEntity.videoId, PlayHistoryEntity.title, PlayHistoryEntity.artistName, PlayHistoryEntity.playedAt FROM PlayHistoryEntity ORDER BY playedAt DESC LIMIT ?""",
        mapper, 1) {
      bindLong(0, value)
    }

    override fun toString(): String = "YtmDatabase.sq:selectRecentHistory"
  }
}
