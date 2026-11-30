package com.ytmkmp.db

import kotlin.Long
import kotlin.String

public data class TrackEntity(
  public val id: Long,
  public val playlistId: String,
  public val videoId: String,
  public val setVideoId: String?,
  public val title: String,
  public val artistName: String,
  public val duration: String,
  public val durationSeconds: Long,
  public val position: Long,
  public val isPlayedInCycle: Long,
  public val playCount: Long,
  public val lastPlayedAt: Long,
)
