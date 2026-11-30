package com.ytmkmp.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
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

    private val _volume = MutableStateFlow(1.0f)
    actual val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    actual val lastError: StateFlow<String?> = _lastError.asStateFlow()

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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var positionTickerJob: Job? = null
    private var pendingPlay: PendingPlayRequest? = null

    private data class PendingPlayRequest(
        val url: String,
        val track: QueueTrack,
        val startPositionSeconds: Int,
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
                    controller.addListener(playerListener)
                    controller.volume = _volume.value
                    pendingPlay?.let { req ->
                        pendingPlay = null
                        dispatchPlay(controller, req.url, req.track, req.startPositionSeconds, req.headers)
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
                    if (durMs > 0L) _durationSeconds.value = (durMs / 1000L).toInt()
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
                    _positionSeconds.value = (controller.currentPosition / 1000L).toInt().coerceAtLeast(0)
                    val durMs = controller.duration
                    if (durMs > 0L) _durationSeconds.value = (durMs / 1000L).toInt()
                }
                delay(500L)
            }
        }
    }

    actual fun playStream(
        url: String,
        track: QueueTrack,
        startPositionSeconds: Int,
        headers: Map<String, String>,
    ) {
        _lastError.value = null
        _isBuffering.value = true
        val controller = mediaController
        if (controller == null) {
            pendingPlay = PendingPlayRequest(url, track, startPositionSeconds, headers)
            return
        }
        dispatchPlay(controller, url, track, startPositionSeconds, headers)
    }

    private fun dispatchPlay(
        controller: MediaController,
        url: String,
        track: QueueTrack,
        startPositionSeconds: Int,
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
        if (startPositionSeconds > 0) {
            controller.seekTo(startPositionSeconds * 1000L)
        }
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

    actual fun seekTo(seconds: Int) {
        _positionSeconds.value = seconds.coerceAtLeast(0)
        mediaController?.seekTo(seconds.coerceAtLeast(0) * 1000L)
    }

    actual fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _volume.value = clamped
        mediaController?.volume = clamped
    }

    actual fun stop() {
        positionTickerJob?.cancel()
        mediaController?.stop()
        _isPlaying.value = false
        _isBuffering.value = false
    }

    actual fun getCacheSizeBytes(): Long {
        val dir = PlaybackService.cacheDirectory(context)
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    actual fun clearCache(): Long = PlaybackService.clearMediaCache(context)

    actual fun release() {
        positionTickerJob?.cancel()
        mediaController?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        mediaController = null
        scope.cancel()
    }
}
