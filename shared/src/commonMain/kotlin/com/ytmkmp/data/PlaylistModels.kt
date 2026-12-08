package com.ytmkmp.data

import androidx.compose.runtime.Immutable
import com.ytmkmp.db.PlaylistResumeState
import com.ytmkmp.shuffle.ShufflePlanResult

@Immutable
data class YouTubePlaylist(
    val id: String,
    val title: String,
    val currentCycle: Long = 1L,
    val completedCycles: Long = 0L,
    val cycleStartedAt: Long = 0L,
    val lastTrackId: String? = null,
    val lastTimestamp: String? = null,
    val isEditable: Boolean = true,
    val thumbnailUrl: String? = null,
    val trackCountHint: Int = 0,
)

@Immutable
data class YouTubePlaylistTrack(
    val id: Long,
    val playlistId: String,
    val videoId: String,
    val setVideoId: String?,
    val title: String,
    val artistName: String,
    val duration: String,
    val durationSeconds: Long,
    val position: Long,
    val isPlayedInCycle: Long = 0L,
    val playCount: Long = 0L,
    val lastPlayedAt: Long = 0L,
    val thumbnailUrl: String? = null,
)

@Immutable
data class PlaylistStats(
    val playlist: YouTubePlaylist,
    val totalTracks: Int,
    val playedTracks: Int,
    val resumeState: PlaylistResumeState? = null,
    val resumeTrackTitle: String? = null,
    val thumbnailUrl: String? = null,
)

@Immutable
data class SyncShuffleResult(
    val shufflePlan: ShufflePlanResult,
    val syncedToRemote: Boolean,
    val remoteMoves: Int,
)

@Immutable
data class MarkPreviousWatchedResult(
    val markedCount: Int,
    val newlyMarkedCount: Int,
    val targetIndex: Int,
    val resumeState: PlaylistResumeState,
)
