package com.ytmkmp.db

import kotlin.Long
import kotlin.String

public data class PlaylistEntity(
  public val id: String,
  public val title: String,
  public val currentCycle: Long,
  public val lastTrackId: String?,
  public val lastTimestamp: String?,
  public val lastSyncedAt: Long,
)
