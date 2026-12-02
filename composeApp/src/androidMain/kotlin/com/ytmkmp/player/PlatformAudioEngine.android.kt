package com.ytmkmp.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

actual val preferMp4AudioForPlatform: Boolean = false
actual fun currentElapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

actual class PlatformAudioEngine(
    private val context: Context,
) {
    private val _isPlaying = MutableStateFlow(false)
    actual val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    actual val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _positionSeconds = MutableStateFlow(0)
    actual val positionSeconds: StateFlow<Int> = _positionSeconds.asStateFlow()

    private val _durationSeconds = MutableStateFlow(0)
    actual val durationSeconds: StateFlow<Int> = _durationSeconds.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    actual val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    actual val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _volume = MutableStateFlow(1.0f)
    actual val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    actual val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _activeController = MutableStateFlow<MediaController?>(null)
    internal val activeController: StateFlow<MediaController?> = _activeController.asStateFlow()

    actual var onTrackEnded: (() -> Unit)? = null
    actual var onMediaNextRequested: (() -> Unit)? = null
        set(value) {
            field = value
            PlaybackService.onNextAction = value
        }
    actual var onMediaPreviousRequested: (() -> Unit)? = null
        set(value) {
            field = value
            PlaybackService.onPreviousAction = value
        }
    actual var onSleepTimerExpired: (() -> Unit)? = null
        set(value) {
            field = value
            PlaybackService.onSleepTimerExpired = value
        }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var positionTickerJob: Job? = null
    private var pendingPlay: PendingPlayRequest? = null
    private var currentPlaybackSpeed: Float = 1.0f

    private data class PendingPlayRequest(
        val url: String,
        val track: QueueTrack,
        val startPositionMs: Long,
        val headers: Map<String, String>,
    )

    init {
        connectController()
    }

    private fun connectController() {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching {
                    val controller = future.get()
                    mediaController = controller
                    _activeController.value = controller
                    controller.addListener(playerListener)
                    controller.volume = _volume.value
                    controller.setPlaybackSpeed(currentPlaybackSpeed)
                    pendingPlay?.let { req ->
                        pendingPlay = null
                        dispatchPlay(controller, req.url, req.track, req.startPositionMs, req.headers)
                    }
                }.onFailure { err ->
                    _lastError.value = "Không kết nối được PlaybackService: ${err.message}"
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying
            if (isPlaying) startPositionTicker() else positionTickerJob?.cancel()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> _isBuffering.value = true
                Player.STATE_READY -> {
                    _isBuffering.value = false
                    val durMs = mediaController?.duration ?: 0L
                    if (durMs > 0L) {
                        _durationMs.value = durMs
                        _durationSeconds.value = (durMs / 1000L).toInt()
                    }
                }
                Player.STATE_ENDED -> {
                    _isBuffering.value = false
                    _isPlaying.value = false
                    onTrackEnded?.invoke()
                }
                Player.STATE_IDLE -> _isBuffering.value = false
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _isBuffering.value = false
            _isPlaying.value = false
            _lastError.value = "Lỗi phát Media3: ${error.localizedMessage ?: error.errorCodeName}"
        }
    }

    private fun startPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = scope.launch {
            while (isActive) {
                val controller = mediaController
                if (controller != null && controller.isPlaying) {
                    val pos = controller.currentPosition.coerceAtLeast(0L)
                    _positionMs.value = pos
                    _positionSeconds.value = (pos / 1000L).toInt()
                    val durMs = controller.duration
                    if (durMs > 0L) {
                        _durationMs.value = durMs
                        _durationSeconds.value = (durMs / 1000L).toInt()
                    }
                }
                delay(500L)
            }
        }
    }

    actual fun playStream(
        url: String,
        track: QueueTrack,
        startPositionMs: Long,
        headers: Map<String, String>,
        isVideo: Boolean,
    ) {
        _lastError.value = null
        _isBuffering.value = true
        val controller = mediaController
        if (controller == null) {
            pendingPlay = PendingPlayRequest(url, track, startPositionMs, headers)
            return
        }
        dispatchPlay(controller, url, track, startPositionMs, headers)
    }

    private fun dispatchPlay(
        controller: MediaController,
        url: String,
        track: QueueTrack,
        startPositionMs: Long,
        headers: Map<String, String>,
    ) {
        PlaybackService.activeRequestHeaders = headers
        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artistName)
        track.resolvedThumbnailUrl?.let { art ->
            runCatching { metadataBuilder.setArtworkUri(Uri.parse(art)) }
        }
        val item = MediaItem.Builder()
            .setMediaId(track.videoId)
            .setUri(url)
            .setMediaMetadata(metadataBuilder.build())
            .build()

        controller.setMediaItem(item)
        if (startPositionMs > 0L) {
            controller.seekTo(startPositionMs)
        }
        controller.volume = _volume.value
        controller.setPlaybackSpeed(currentPlaybackSpeed)
        controller.prepare()
        controller.play()
    }

    actual fun pause() {
        mediaController?.pause()
        _isPlaying.value = false
    }

    actual fun resume() {
        mediaController?.play()
    }

    actual fun seekTo(seconds: Int) = seekToMs(seconds.coerceAtLeast(0) * 1000L)

    actual fun seekToMs(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _positionMs.value = clamped
        _positionSeconds.value = (clamped / 1000L).toInt()
        mediaController?.seekTo(clamped)
    }

    actual fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _volume.value = clamped
        mediaController?.volume = clamped
    }

    actual fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        currentPlaybackSpeed = clamped
        mediaController?.setPlaybackSpeed(clamped)
    }

    actual fun getCurrentPositionMs(): Long {
        val livePos = runCatching { mediaController?.currentPosition }.getOrNull()
        return if (livePos != null && livePos >= 0L) livePos else _positionMs.value
    }

    actual fun stop() {
        positionTickerJob?.cancel()
        mediaController?.stop()
        _isPlaying.value = false
        _isBuffering.value = false
    }

    actual fun scheduleSleepTimer(durationMs: Long) {
        PlaybackService.scheduleSleepTimer(context, durationMs)
    }

    actual fun setSleepAfterCurrentTrack(enabled: Boolean) {
        PlaybackService.setSleepAfterCurrentTrack(context, enabled)
    }

    actual fun cancelSleepTimer() {
        PlaybackService.cancelSleepTimer(context)
    }

    actual fun getCacheSizeBytes(): Long {
        val dir = PlaybackService.cacheDirectory(context)
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    actual fun clearCache(): Long = PlaybackService.clearMediaCache(context)

    actual fun release() {
        positionTickerJob?.cancel()
        if (PlaybackService.onSleepTimerExpired === onSleepTimerExpired) {
            PlaybackService.onSleepTimerExpired = null
        }
        mediaController?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        mediaController = null
        _activeController.value = null
        scope.cancel()
    }
}

@Composable
actual fun PlatformVideoSurface(
    engine: PlatformAudioEngine,
    modifier: Modifier,
) {
    val controller by engine.activeController.collectAsState()
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                player = controller
            }
        },
        update = { view ->
            if (view.player !== controller) {
                view.player = controller
            }
        },
    )
}
