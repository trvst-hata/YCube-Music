package com.ytmkmp.db

import kotlin.Long

public data class ShuffleRuleEntity(
  public val id: Long,
  public val cycleEnabled: Long,
  public val recentCooldownCount: Long,
  public val preferLowPlayCount: Long,
  public val avoidSameArtistAdjacent: Long,
)
