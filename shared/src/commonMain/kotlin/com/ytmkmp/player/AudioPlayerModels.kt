package com.ytmkmp.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.VideoChapter
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.data.YouTubePlaylistTrack
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

val SUPPORTED_PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
const val PRE_GAIN_MIN = 0.0f
const val PRE_GAIN_MAX = 1.0f
val PRE_GAIN_PRESETS = listOf(0.15f, 0.30f, 0.60f, 1.0f)

enum class RepeatMode(val label: String, val shortLabel: String) {
    OFF("Không lặp (hết danh sách sẽ dừng)", "Tắt lặp"),
    ONE("Lặp 1 bài", "Lặp 1 bài"),
    ALL("Lặp cả danh sách / qua Cycle mới", "Lặp DS / Cycle"),
}

@Immutable
data class EngineLiveSnapshot(
    val mediaId: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isReady: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val title: String? = null,
    val artistName: String? = null,
    val thumbnailUrl: String? = null,
)

enum class SleepTimerMode {
    OFF,
    DURATION,
    END_OF_TRACK,
}

@Immutable
data class SleepTimerState(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val totalDurationMs: Long = 0L,
    val remainingMs: Long = 0L,
) {
    val isActive: Boolean get() = mode != SleepTimerMode.OFF
}

@Serializable
@Immutable
data class QueueTrack(
    val queueKey: String,
    val localTrackId: Long,
    val playlistId: String,
    val videoId: String,
    val setVideoId: String?,
    val title: String,
    val artistName: String,
    val duration: String,
    val durationSeconds: Int,
    val thumbnailUrl: String?,
    val playCount: Long = 0L,
    val isPlayedInCycle: Boolean = false,
) {
    val resolvedThumbnailUrl: String?
        get() = thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: if (!videoId.startsWith("d") && !videoId.startsWith("v") && videoId.length >= 6) {
                "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            } else {
                null
            }

    val isDemoTrack: Boolean
        get() = videoId.length < 6 && (videoId.startsWith("d") || videoId.startsWith("v"))
}

fun YouTubePlaylistTrack.toQueueTrack(uniqueSuffix: String = id.toString()): QueueTrack = QueueTrack(
    queueKey = "${playlistId}_${id}_${videoId}_$uniqueSuffix",
    localTrackId = id,
    playlistId = playlistId,
    videoId = videoId,
    setVideoId = setVideoId,
    title = title,
    artistName = artistName,
    duration = duration,
    durationSeconds = durationSeconds.toInt(),
    thumbnailUrl = thumbnailUrl?.takeIf { it.isNotBlank() }
        ?: if (!videoId.startsWith("d") && !videoId.startsWith("v") && videoId.length >= 6) {
            "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        } else {
            null
        },
    playCount = playCount,
    isPlayedInCycle = isPlayedInCycle != 0L,
)

fun RemoteTrack.toQueueTrack(playlistId: String = "REMOTE", uniqueSuffix: String = videoId): QueueTrack = QueueTrack(
    queueKey = "${playlistId}_-1_${videoId}_$uniqueSuffix",
    localTrackId = -1L,
    playlistId = playlistId,
    videoId = videoId,
    setVideoId = setVideoId,
    title = title,
    artistName = artistName,
    duration = duration,
    durationSeconds = durationSeconds,
    thumbnailUrl = thumbnailUrl,
)

@Immutable
data class PlaybackProgressState(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val positionSeconds: Int = 0,
    val durationSeconds: Int = 0,
)

@Immutable
data class PlayerUiState(
    val queue: List<QueueTrack> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val volume: Float = 1.0f,
    val preGainVolume: Float = 1.0f,
    val playbackSpeed: Float = 1.0f,
    val playbackQuality: PlaybackQuality = PlaybackQuality.AUTO,
    val activePlaylistId: String? = null,
    val activeCycle: Int = 1,
    val activeCompletedCycles: Int = 0,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val smartShuffleEnabled: Boolean = false,
    val videoMode: Boolean = false,
    val streamResolved: Boolean = false,
    val isLoadingStream: Boolean = false,
    val likedVideoIds: Set<String> = emptySet(),
    val chapters: List<VideoChapter> = emptyList(),
    val lyricsText: String? = null,
    val lyricsSource: String? = null,
    val loadingLyrics: Boolean = false,
    val statusNote: String? = null,
) {
    val currentTrack: QueueTrack? get() = queue.getOrNull(currentIndex)
}

expect val preferMp4AudioForPlatform: Boolean
expect fun currentElapsedRealtimeMs(): Long

expect class PlatformAudioEngine {
    val usesWebViewPlayer: Boolean
    val isPlaying: StateFlow<Boolean>
    val isBuffering: StateFlow<Boolean>
    val positionSeconds: StateFlow<Int>
    val durationSeconds: StateFlow<Int>
    val positionMs: StateFlow<Long>
    val durationMs: StateFlow<Long>
    val volume: StateFlow<Float>
    val lastError: StateFlow<String?>
    val liveSnapshot: StateFlow<EngineLiveSnapshot?>

    var onTrackEnded: (() -> Unit)?
    var onMediaNextRequested: (() -> Unit)?
    var onMediaPreviousRequested: (() -> Unit)?
    var onSleepTimerExpired: (() -> Unit)?
    var onStreamPlaybackFailed: ((String) -> Unit)?
    var onPlayRequestedWhenIdle: (() -> Unit)?
    var onServiceStartedRestoreQueue: (() -> Unit)?

    fun updateSession(session: AuthSession?)
    fun refreshPlaybackState()

    fun playStream(
        url: String,
        track: QueueTrack,
        startPositionMs: Long = 0L,
        headers: Map<String, String> = emptyMap(),
        isVideo: Boolean = false,
    )

    fun pause()
    fun resume()
    fun seekTo(seconds: Int)
    fun seekToMs(positionMs: Long)
    fun setVolume(volume: Float)
    fun setPlaybackSpeed(speed: Float)
    fun setPlaybackQuality(quality: PlaybackQuality)
    fun setVideoOverlayActive(active: Boolean)
    fun getCurrentPositionMs(): Long
    fun stop()
    fun scheduleSleepTimer(durationMs: Long)
    fun setSleepAfterCurrentTrack(enabled: Boolean)
    fun cancelSleepTimer()
    fun getCacheSizeBytes(): Long
    fun clearCache(): Long
    fun release()
}

@Composable
expect fun BackgroundWebViewHost(
    engine: PlatformAudioEngine,
    videoSlotBounds: VideoSlotBounds?,
    isInPipMode: Boolean,
    videoModeActive: Boolean,
)

@Composable
expect fun PlatformVideoSurface(
    engine: PlatformAudioEngine,
    modifier: Modifier = Modifier,
    onBoundsChanged: ((VideoSlotBounds?) -> Unit)? = null,
)
