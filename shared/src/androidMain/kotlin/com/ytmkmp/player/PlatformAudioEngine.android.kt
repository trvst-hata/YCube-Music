package com.ytmkmp.player

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.ytmkmp.auth.AuthSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

actual val preferMp4AudioForPlatform: Boolean = false

actual fun currentElapsedRealtimeMs(): Long {
    val elapsed = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
    return if (elapsed > 0L) elapsed else System.nanoTime() / 1_000_000L
}

actual class PlatformAudioEngine(
    private val context: Context? = null,
) {
    private val isHeadlessTest: Boolean =
        context == null || System.getProperty("ytmkmp.test.disableAudioBackend") == "true"

    actual val usesWebViewPlayer: Boolean = !isHeadlessTest

    private val webViewEngine: WebViewPlaybackEngine? = if (!isHeadlessTest && context != null) {
        WebViewPlaybackEngine(context.applicationContext)
    } else {
        null
    }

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

    private val trackEndedCallbackRef: () -> Unit = { onTrackEnded?.invoke() }
    private val serviceRestoreCallbackRef: () -> Unit = { onServiceStartedRestoreQueue?.invoke() }
    private val nextCallbackRef: () -> Unit = { onMediaNextRequested?.invoke() }
    private val prevCallbackRef: () -> Unit = { onMediaPreviousRequested?.invoke() }
    private val sleepCallbackRef: () -> Unit = { onSleepTimerExpired?.invoke() }
    private val playWhenIdleCallbackRef: () -> Unit = { onPlayRequestedWhenIdle?.invoke() }
    private val webViewPlayCallbackRef: () -> Unit = { resume() }
    private val webViewPauseCallbackRef: () -> Unit = { pause() }

    actual var onTrackEnded: (() -> Unit)? = null
        set(value) {
            field = value
            webViewEngine?.onTrackEnded = value
            if (!isHeadlessTest) {
                PlaybackService.onTrackEndedAction = if (value != null) trackEndedCallbackRef else null
            }
        }

    actual var onMediaNextRequested: (() -> Unit)? = null
        set(value) {
            field = value
            if (!isHeadlessTest) {
                PlaybackService.onNextAction = if (value != null) nextCallbackRef else null
            }
        }

    actual var onMediaPreviousRequested: (() -> Unit)? = null
        set(value) {
            field = value
            if (!isHeadlessTest) {
                PlaybackService.onPreviousAction = if (value != null) prevCallbackRef else null
            }
        }

    actual var onSleepTimerExpired: (() -> Unit)? = null
        set(value) {
            field = value
            if (!isHeadlessTest) {
                PlaybackService.onSleepTimerExpired = if (value != null) sleepCallbackRef else null
            }
        }

    actual var onStreamPlaybackFailed: ((String) -> Unit)? = null
        set(value) {
            field = value
            webViewEngine?.onStreamPlaybackFailed = value
        }

    actual var onPlayRequestedWhenIdle: (() -> Unit)? = null
        set(value) {
            field = value
            if (!isHeadlessTest) {
                PlaybackService.onPlayWhenIdleAction = if (value != null) playWhenIdleCallbackRef else null
            }
        }

    actual var onServiceStartedRestoreQueue: (() -> Unit)? = null
        set(value) {
            field = value
            if (!isHeadlessTest) {
                PlaybackService.onServiceRestoreQueueAction = if (value != null) serviceRestoreCallbackRef else null
            }
        }

    private val scope = CoroutineScope(SupervisorJob() + if (isHeadlessTest) Dispatchers.Default else Dispatchers.Main)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var connectingController = false

    init {
        val wv = webViewEngine
        if (!isHeadlessTest && wv != null) {
            PlaybackService.onWebViewPlayAction = webViewPlayCallbackRef
            PlaybackService.onWebViewPauseAction = webViewPauseCallbackRef

            scope.launch {
                wv.isPlaying.collect { _isPlaying.value = it }
            }
            scope.launch {
                wv.isBuffering.collect { _isBuffering.value = it }
            }
            scope.launch {
                wv.positionMs.collect { pos ->
                    _positionMs.value = pos
                    _positionSeconds.value = (pos / 1000L).toInt()
                }
            }
            scope.launch {
                wv.durationMs.collect { dur ->
                    _durationMs.value = dur
                    _durationSeconds.value = (dur / 1000L).toInt()
                }
            }
            scope.launch {
                wv.volume.collect { _volume.value = it }
            }
            scope.launch {
                wv.lastError.collect { _lastError.value = it }
            }
            scope.launch {
                wv.liveSnapshot.collect { _liveSnapshot.value = it }
            }
            connectController()
        }
    }

    internal fun attachBackgroundWebView(webView: BackgroundWebView) {
        webViewEngine?.attachWebView(webView)
    }

    private fun connectController() {
        val ctx = context ?: return
        if (isHeadlessTest || connectingController || mediaController != null) return
        connectingController = true
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val future = MediaController.Builder(ctx, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (mediaController === controller) {
                        mediaController = null
                    }
                    connectingController = false
                }
            })
            .buildAsync()
        controllerFuture = future
        future.addListener(
            {
                connectingController = false
                runCatching {
                    mediaController = future.get()
                }
            },
            ContextCompat.getMainExecutor(ctx),
        )
    }

    actual fun updateSession(session: AuthSession?) {
        webViewEngine?.updateSession(session)
    }

    actual fun refreshPlaybackState() {
        if (isHeadlessTest) return
        val serviceSnap = PlaybackService.currentActiveSnapshot()
        if (serviceSnap != null && !serviceSnap.mediaId.isNullOrBlank()) {
            _positionMs.value = serviceSnap.positionMs
            _positionSeconds.value = (serviceSnap.positionMs / 1000L).toInt()
            if (serviceSnap.durationMs > 0L) {
                _durationMs.value = serviceSnap.durationMs
                _durationSeconds.value = (serviceSnap.durationMs / 1000L).toInt()
            }
            _isBuffering.value = serviceSnap.isBuffering
            _isPlaying.value = serviceSnap.isPlaying
            _liveSnapshot.value = serviceSnap
        }
        if (mediaController == null && !connectingController) {
            connectController()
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
        _positionMs.value = safeStart
        _positionSeconds.value = (safeStart / 1000L).toInt()
        if (isHeadlessTest || webViewEngine == null) {
            val durMs = track.durationSeconds.coerceAtLeast(0) * 1000L
            _durationMs.value = durMs
            _durationSeconds.value = track.durationSeconds.coerceAtLeast(0)
            _isBuffering.value = false
            _isPlaying.value = true
            _liveSnapshot.value = EngineLiveSnapshot(
                mediaId = track.videoId,
                isPlaying = true,
                isBuffering = false,
                isReady = true,
                positionMs = safeStart,
                durationMs = durMs,
                title = track.title,
                artistName = track.artistName,
                thumbnailUrl = track.resolvedThumbnailUrl,
            )
            return
        }
        _isBuffering.value = true
        webViewEngine.playTrack(
            track = track,
            startPositionMs = safeStart,
            isVideo = isVideo,
        )
    }

    actual fun pause() {
        if (isHeadlessTest || webViewEngine == null) {
            _isPlaying.value = false
            _liveSnapshot.value = _liveSnapshot.value?.copy(isPlaying = false)
            return
        }
        webViewEngine.pause()
    }

    actual fun resume() {
        if (isHeadlessTest || webViewEngine == null) {
            val current = _liveSnapshot.value
            if (current?.mediaId == null) {
                onPlayRequestedWhenIdle?.invoke()
            } else {
                _isPlaying.value = true
                _liveSnapshot.value = current.copy(isPlaying = true)
            }
            return
        }
        if (webViewEngine.liveSnapshot.value?.mediaId == null) {
            onPlayRequestedWhenIdle?.invoke()
        } else {
            webViewEngine.resume()
        }
    }

    actual fun seekTo(seconds: Int) = seekToMs(seconds.coerceAtLeast(0) * 1000L)

    actual fun seekToMs(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _positionMs.value = clamped
        _positionSeconds.value = (clamped / 1000L).toInt()
        if (isHeadlessTest || webViewEngine == null) {
            _liveSnapshot.value = _liveSnapshot.value?.copy(positionMs = clamped)
            return
        }
        webViewEngine.seekToMs(clamped)
    }

    actual fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _volume.value = clamped
        webViewEngine?.setVolume(clamped)
    }

    actual fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        webViewEngine?.setPlaybackSpeed(clamped)
    }

    actual fun setPlaybackQuality(quality: PlaybackQuality) {
        webViewEngine?.setPlaybackQuality(quality)
    }

    actual fun setVideoOverlayActive(active: Boolean) {
        webViewEngine?.setVideoOverlayActive(active)
    }

    actual fun getCurrentPositionMs(): Long {
        if (isHeadlessTest || webViewEngine == null) return _positionMs.value
        return webViewEngine.getCurrentPositionMs().coerceAtLeast(0L)
    }

    actual fun stop() {
        if (isHeadlessTest || webViewEngine == null) {
            _liveSnapshot.value = _liveSnapshot.value?.copy(isPlaying = false, isBuffering = false)
            _isPlaying.value = false
            _isBuffering.value = false
            return
        }
        webViewEngine.stop()
    }

    actual fun scheduleSleepTimer(durationMs: Long) {
        val ctx = context ?: return
        if (isHeadlessTest) return
        PlaybackService.scheduleSleepTimer(ctx, durationMs)
    }

    actual fun setSleepAfterCurrentTrack(enabled: Boolean) {
        val ctx = context ?: return
        if (isHeadlessTest) return
        PlaybackService.setSleepAfterCurrentTrack(ctx, enabled)
    }

    actual fun cancelSleepTimer() {
        val ctx = context ?: return
        if (isHeadlessTest) return
        PlaybackService.cancelSleepTimer(ctx)
    }

    actual fun getCacheSizeBytes(): Long {
        val ctx = context ?: return 0L
        if (isHeadlessTest) return 0L
        val dir = PlaybackService.cacheDirectory(ctx)
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    actual fun clearCache(): Long {
        val ctx = context ?: return 0L
        if (isHeadlessTest) return 0L
        return PlaybackService.clearMediaCache(ctx)
    }

    actual fun release() {
        if (!isHeadlessTest) {
            if (PlaybackService.onTrackEndedAction === trackEndedCallbackRef) {
                PlaybackService.onTrackEndedAction = null
            }
            if (PlaybackService.onServiceRestoreQueueAction === serviceRestoreCallbackRef) {
                PlaybackService.onServiceRestoreQueueAction = null
            }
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
            if (PlaybackService.onWebViewPlayAction === webViewPlayCallbackRef) {
                PlaybackService.onWebViewPlayAction = null
            }
            if (PlaybackService.onWebViewPauseAction === webViewPauseCallbackRef) {
                PlaybackService.onWebViewPauseAction = null
            }
            controllerFuture?.let { MediaController.releaseFuture(it) }
            webViewEngine?.release()
        }
        mediaController = null
        scope.cancel()
    }
}

@Composable
actual fun BackgroundWebViewHost(
    engine: PlatformAudioEngine,
    videoSlotBounds: VideoSlotBounds?,
    isInPipMode: Boolean,
    videoModeActive: Boolean,
) {
    if (!engine.usesWebViewPlayer) return

    val density = LocalDensity.current
    val hostModifier = when {
        isInPipMode -> Modifier
            .fillMaxSize()
            .alpha(BackgroundWebViewSpec.ALPHA)
            .zIndex(BackgroundWebViewSpec.PIP_MODE_Z_INDEX)

        videoModeActive && videoSlotBounds != null && videoSlotBounds.widthPx > 0 && videoSlotBounds.heightPx > 0 -> {
            val widthDp = with(density) { videoSlotBounds.widthPx.toDp() }
            val heightDp = with(density) { videoSlotBounds.heightPx.toDp() }
            Modifier
                .offset { IntOffset(videoSlotBounds.leftPx, videoSlotBounds.topPx) }
                .size(widthDp, heightDp)
                .alpha(BackgroundWebViewSpec.ALPHA)
                .zIndex(BackgroundWebViewSpec.VIDEO_MODE_Z_INDEX)
        }

        else -> Modifier
            .size(
                width = BackgroundWebViewSpec.MIN_WIDTH_DP.dp,
                height = BackgroundWebViewSpec.MIN_HEIGHT_DP.dp,
            )
            .alpha(BackgroundWebViewSpec.ALPHA)
            .zIndex(BackgroundWebViewSpec.AUDIO_MODE_Z_INDEX)
    }

    AndroidView(
        modifier = hostModifier,
        factory = { ctx ->
            BackgroundWebView(ctx).also { webView ->
                engine.attachBackgroundWebView(webView)
            }
        },
        update = { webView ->
            webView.allowTouchInteraction = isInPipMode || (videoModeActive && videoSlotBounds != null)
        },
    )
}

@Composable
actual fun PlatformVideoSurface(
    engine: PlatformAudioEngine,
    modifier: Modifier,
    onBoundsChanged: ((VideoSlotBounds?) -> Unit)?,
) {
    DisposableEffect(Unit) {
        onDispose {
            onBoundsChanged?.invoke(null)
        }
    }
    Box(
        modifier = modifier.onGloballyPositioned { coords ->
            val rect = coords.boundsInRoot()
            onBoundsChanged?.invoke(
                VideoSlotBounds(
                    leftPx = rect.left.roundToInt(),
                    topPx = rect.top.roundToInt(),
                    widthPx = rect.width.roundToInt(),
                    heightPx = rect.height.roundToInt(),
                ),
            )
        },
    )
}
