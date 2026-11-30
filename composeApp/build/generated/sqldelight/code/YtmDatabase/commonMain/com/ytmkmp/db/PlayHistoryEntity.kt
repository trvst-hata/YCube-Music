package com.ytmkmp.db

import kotlin.Long
import kotlin.String

public data class PlayHistoryEntity(
  public val id: Long,
  public val playlistId: String,
  public val videoId: String,
  public val title: String,
  public val artistName: String,
  public val playedAt: Long,
)
