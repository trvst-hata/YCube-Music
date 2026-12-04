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

    private val _liveSnapshot = MutableStateFlow<EngineLiveSnapshot?>(null)
    actual val liveSnapshot: StateFlow<EngineLiveSnapshot?> = _liveSnapshot.asStateFlow()

    private val _activeController = MutableStateFlow<MediaController?>(null)
    internal val activeController: StateFlow<MediaController?> = _activeController.asStateFlow()

    actual var onTrackEnded: (() -> Unit)? = null
    actual var onMediaNextRequested: (() -> Unit)? = null
        set(value) {
            field = value
            PlaybackService.onNextAction = if (value != null) nextCallbackRef else null
        }
    actual var onMediaPreviousRequested: (() -> Unit)? = null
        set(value) {
            field = value
            PlaybackService.onPreviousAction = if (value != null) prevCallbackRef else null
        }
    actual var onSleepTimerExpired: (() -> Unit)? = null
        set(value) {
            field = value
            PlaybackService.onSleepTimerExpired = if (value != null) sleepCallbackRef else null
        }
    actual var onStreamPlaybackFailed: ((String) -> Unit)? = null
    actual var onPlayRequestedWhenIdle: (() -> Unit)? = null
        set(value) {
            field = value
            PlaybackService.onPlayWhenIdleAction = if (value != null) playWhenIdleCallbackRef else null
        }

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var positionTickerJob: Job? = null
    private var pendingPlay: PendingPlayRequest? = null
    private var pendingStartSeekMs: Long = 0L
    private var pendingResumeOnConnect: Boolean = false
    private var currentPlaybackSpeed: Float = 1.0f
    private var connectingController = false
    private val nextCallbackRef: () -> Unit = { onMediaNextRequested?.invoke() }
    private val prevCallbackRef: () -> Unit = { onMediaPreviousRequested?.invoke() }
    private val sleepCallbackRef: () -> Unit = { onSleepTimerExpired?.invoke() }
    private val playWhenIdleCallbackRef: () -> Unit = { onPlayRequestedWhenIdle?.invoke() }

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
        if (connectingController || mediaController != null) return
        connectingController = true
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (mediaController === controller) {
                        controller.removeListener(playerListener)
                        mediaController = null
                        _activeController.value = null
                    }
                    connectingController = false
                    positionTickerJob?.cancel()
                    _isPlaying.value = false
                    _isBuffering.value = false
                    _liveSnapshot.value = EngineLiveSnapshot(
                        mediaId = null,
                        isPlaying = false,
                        isBuffering = false,
                        positionMs = _positionMs.value,
                        durationMs = _durationMs.value,
                    )
                }
            })
            .buildAsync()
        controllerFuture = future
        future.addListener(
            {
                connectingController = false
                runCatching {
                    val controller = future.get()
                    mediaController = controller
                    _activeController.value = controller
                    controller.addListener(playerListener)
                    controller.volume = _volume.value
                    controller.setPlaybackSpeed(currentPlaybackSpeed)
                    syncSnapshotFromController(controller)
                    pendingPlay?.let { req ->
                        pendingPlay = null
                        pendingResumeOnConnect = false
                        dispatchPlay(controller, req.url, req.track, req.startPositionMs, req.headers)
                    } ?: run {
                        if (pendingResumeOnConnect) {
                            pendingResumeOnConnect = false
                            if (controller.currentMediaItem != null &&
                                controller.playbackState != Player.STATE_IDLE &&
                                controller.playerError == null
                            ) {
                                controller.play()
                            } else {
                                onPlayRequestedWhenIdle?.invoke()
                            }
                        }
                    }
                }.onFailure { err ->
                    _isPlaying.value = false
                    _isBuffering.value = false
                    _liveSnapshot.value = EngineLiveSnapshot(
                        mediaId = null,
                        isPlaying = false,
                        isBuffering = false,
                        positionMs = _positionMs.value,
                        durationMs = _durationMs.value,
                    )
                    _lastError.value = "Không kết nối được PlaybackService: ${err.message}"
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private fun syncSnapshotFromController(controller: MediaController?) {
        if (controller == null) {
            _isPlaying.value = false
            _isBuffering.value = false
            _liveSnapshot.value = EngineLiveSnapshot(
                mediaId = null,
                isPlaying = false,
                isBuffering = false,
                positionMs = _positionMs.value,
                durationMs = _durationMs.value,
            )
            return
        }
        val state = controller.playbackState
        val mediaId = controller.currentMediaItem?.mediaId
        val activeItemPresent = !mediaId.isNullOrBlank() && state != Player.STATE_IDLE && state != Player.STATE_ENDED
        val playingNow = activeItemPresent && controller.isPlaying
        val readyNow = activeItemPresent && (state == Player.STATE_READY || playingNow)
        val bufferingNow = activeItemPresent && state == Player.STATE_BUFFERING && !playingNow
        val rawPosMs = if (activeItemPresent) controller.currentPosition.coerceAtLeast(0L) else _positionMs.value
        val posMs = if (bufferingNow && rawPosMs == 0L && pendingStartSeekMs > 0L) {
            pendingStartSeekMs
        } else {
            if (state == Player.STATE_READY || rawPosMs > 0L) pendingStartSeekMs = 0L
            rawPosMs
        }
        val durMs = if (activeItemPresent && controller.duration > 0L) controller.duration else _durationMs.value
        val meta = controller.mediaMetadata

        if (activeItemPresent) {
            _positionMs.value = posMs
            _positionSeconds.value = (posMs / 1000L).toInt()
            if (durMs > 0L) {
                _durationMs.value = durMs
                _durationSeconds.value = (durMs / 1000L).toInt()
            }
        }
        _isBuffering.value = bufferingNow
        _isPlaying.value = playingNow
        if (playingNow) {
            startPositionTicker()
        } else {
            positionTickerJob?.cancel()
        }
        _liveSnapshot.value = EngineLiveSnapshot(
            mediaId = mediaId?.takeIf { activeItemPresent },
            isPlaying = playingNow,
            isBuffering = bufferingNow,
            isReady = readyNow,
            positionMs = posMs,
            durationMs = durMs,
            title = meta.title?.toString(),
            artistName = meta.artist?.toString(),
            thumbnailUrl = meta.artworkUri?.toString(),
        )
    }

    actual fun refreshPlaybackState() {
        val controller = mediaController
        if (controller == null) {
            val servicePlayer = PlaybackService.activeInstance?.exoPlayer
            val serviceMediaId = servicePlayer?.currentMediaItem?.mediaId
            val serviceState = servicePlayer?.playbackState ?: Player.STATE_IDLE
            val serviceDurMs = servicePlayer?.duration?.takeIf { it > 0L } ?: 0L
            if (servicePlayer != null &&
                !serviceMediaId.isNullOrBlank() &&
                serviceDurMs > 0L &&
                serviceState != Player.STATE_IDLE &&
                serviceState != Player.STATE_ENDED
            ) {
                val posMs = servicePlayer.currentPosition.coerceAtLeast(0L)
                val playingNow = servicePlayer.isPlaying
                val readyNow = serviceState == Player.STATE_READY || playingNow
                val bufferingNow = serviceState == Player.STATE_BUFFERING && !playingNow
                val meta = servicePlayer.mediaMetadata
                _positionMs.value = posMs
                _positionSeconds.value = (posMs / 1000L).toInt()
                _durationMs.value = serviceDurMs
                _durationSeconds.value = (serviceDurMs / 1000L).toInt()
                _isBuffering.value = bufferingNow
                _isPlaying.value = playingNow
                _liveSnapshot.value = EngineLiveSnapshot(
                    mediaId = serviceMediaId,
                    isPlaying = playingNow,
                    isBuffering = bufferingNow,
                    isReady = readyNow,
                    positionMs = posMs,
                    durationMs = serviceDurMs,
                    title = meta.title?.toString(),
                    artistName = meta.artist?.toString(),
                    thumbnailUrl = meta.artworkUri?.toString(),
                )
            }
            if (!connectingController) {
                connectController()
            }
            return
        }
        syncSnapshotFromController(controller)
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying
            if (isPlaying) {
                _isBuffering.value = false
                startPositionTicker()
            } else {
                positionTickerJob?.cancel()
            }
            val c = mediaController
            val state = c?.playbackState ?: Player.STATE_IDLE
            val active = c?.currentMediaItem?.mediaId?.takeIf { state != Player.STATE_IDLE && state != Player.STATE_ENDED }
            val readyNow = active != null && (state == Player.STATE_READY || isPlaying)
            val meta = c?.mediaMetadata
            _liveSnapshot.value = EngineLiveSnapshot(
                mediaId = active,
                isPlaying = isPlaying,
                isBuffering = if (isPlaying) false else _isBuffering.value,
                isReady = readyNow,
                positionMs = runCatching { c?.currentPosition?.coerceAtLeast(0L) }.getOrNull() ?: _positionMs.value,
                durationMs = runCatching { c?.duration?.takeIf { d -> d > 0L } }.getOrNull() ?: _durationMs.value,
                title = meta?.title?.toString(),
                artistName = meta?.artist?.toString(),
                thumbnailUrl = meta?.artworkUri?.toString(),
            )
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> _isBuffering.value = true
                Player.STATE_READY -> {
                    _isBuffering.value = false
                    pendingStartSeekMs = 0L
                    val durMs = mediaController?.duration ?: 0L
                    if (durMs > 0L) {
                        _durationMs.value = durMs
                        _durationSeconds.value = (durMs / 1000L).toInt()
                    }
                    syncSnapshotFromController(mediaController)
                }
                Player.STATE_ENDED -> {
                    pendingStartSeekMs = 0L
                    _isBuffering.value = false
                    _isPlaying.value = false
                    _liveSnapshot.value = EngineLiveSnapshot(
                        mediaId = mediaController?.currentMediaItem?.mediaId,
                        isPlaying = false,
                        isBuffering = false,
                        positionMs = _durationMs.value.takeIf { it > 0L } ?: _positionMs.value,
                        durationMs = _durationMs.value,
                    )
                    onTrackEnded?.invoke()
                }
                Player.STATE_IDLE -> {
                    pendingStartSeekMs = 0L
                    _isBuffering.value = false
                    _liveSnapshot.value = EngineLiveSnapshot(
                        mediaId = null,
                        isPlaying = false,
                        isBuffering = false,
                        positionMs = _positionMs.value,
                        durationMs = _durationMs.value,
                    )
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            pendingStartSeekMs = 0L
            _isBuffering.value = false
            _isPlaying.value = false
            val msg = "Lỗi phát Media3: ${error.localizedMessage ?: error.errorCodeName}"
            _lastError.value = msg
            onStreamPlaybackFailed?.invoke(msg)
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
        val safeStart = startPositionMs.coerceAtLeast(0L)
        _lastError.value = null
        _isBuffering.value = true
        pendingStartSeekMs = safeStart
        _positionMs.value = safeStart
        _positionSeconds.value = (safeStart / 1000L).toInt()
        val controller = mediaController
        if (controller == null) {
            pendingPlay = PendingPlayRequest(url, track, safeStart, headers)
            connectController()
            return
        }
        dispatchPlay(controller, url, track, safeStart, headers)
    }

    private fun dispatchPlay(
        controller: MediaController,
        url: String,
        track: QueueTrack,
        startPositionMs: Long,
        headers: Map<String, String>,
    ) {
        PlaybackService.activeRequestHeaders = headers
        PlaybackService.lastPausedElapsedMs = 0L
        PlaybackService.activeStreamExpiresAtSeconds = runCatching {
            Uri.parse(url).getQueryParameter("expire")?.toLongOrNull() ?: 0L
        }.getOrDefault(0L)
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

        controller.setMediaItem(item, startPositionMs.coerceAtLeast(0L))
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
        val controller = mediaController
        if (controller != null) {
            if (controller.currentMediaItem == null ||
                controller.playbackState == Player.STATE_IDLE ||
                controller.playerError != null
            ) {
                onPlayRequestedWhenIdle?.invoke()
            } else {
                controller.play()
            }
        } else {
            pendingResumeOnConnect = true
            connectController()
        }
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
        if (PlaybackService.onNextAction === nextCallbackRef) {
            PlaybackService.onNextAction = null
        }
        if (PlaybackService.onPreviousAction === prevCallbackRef) {
            PlaybackService.onPreviousAction = null
        }
        if (PlaybackService.onSleepTimerExpired === sleepCallbackRef) {
            PlaybackService.onSleepTimerExpired = null
        }
        if (PlaybackService.onPlayWhenIdleAction === playWhenIdleCallbackRef) {
            PlaybackService.onPlayWhenIdleAction = null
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
