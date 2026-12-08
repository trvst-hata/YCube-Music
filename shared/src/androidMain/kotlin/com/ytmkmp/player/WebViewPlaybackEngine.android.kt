package com.ytmkmp.player

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.ytmkmp.auth.AuthSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayInputStream
import kotlin.concurrent.Volatile

private const val WV_ENGINE_TAG = "WebViewPlaybackEngine"

/**
 * Coordinates the single full-size attached [BackgroundWebView] player, 2-way `YCubeBridge`
 * telemetry, Web Audio Pre-gain, 2-tier Pure Tuber AdBlock, AudioFocus, WakeLock/WifiLock,
 * and Media3 foreground notification synchronization.
 */
class WebViewPlaybackEngine(
    private val context: Context,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    val generationGuard = GenerationGuard()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _volume = MutableStateFlow(1.0f)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _liveSnapshot = MutableStateFlow<EngineLiveSnapshot?>(null)
    val liveSnapshot: StateFlow<EngineLiveSnapshot?> = _liveSnapshot.asStateFlow()

    var onTrackEnded: (() -> Unit)? = null
    var onStreamPlaybackFailed: ((String) -> Unit)? = null

    @Volatile
    private var attachedWebView: BackgroundWebView? = null

    @Volatile
    private var currentSession: AuthSession? = null

    @Volatile
    private var activeTrack: QueueTrack? = null

    @Volatile
    private var pendingStartPositionMs: Long = 0L

    @Volatile
    private var desiredPlaying: Boolean = false

    @Volatile
    private var pausedByTransientAudioFocus: Boolean = false

    @Volatile
    private var duckScale: Float = 1.0f

    @Volatile
    private var currentSpeed: Float = 1.0f

    @Volatile
    private var currentQuality: PlaybackQuality = PlaybackQuality.AUTO

    @Volatile
    private var videoOverlayActive: Boolean = false

    @Volatile
    private var currentLoadedUrl: String = ABOUT_BLANK

    @Volatile
    private var usedMobileFallbackForGen: Long = -1L

    @Volatile
    private var pendingLoadRequest: PendingLoad? = null

    private data class PendingLoad(
        val track: QueueTrack,
        val startPositionMs: Long,
        val isVideo: Boolean,
        val generation: Long,
    )

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                pausedByTransientAudioFocus = false
                duckScale = 1.0f
                pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (_isPlaying.value) {
                    pausedByTransientAudioFocus = true
                    pauseInternal(abandonFocus = false)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                duckScale = 0.25f
                applyEffectiveGainToWebView()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                duckScale = 1.0f
                applyEffectiveGainToWebView()
                if (pausedByTransientAudioFocus) {
                    pausedByTransientAudioFocus = false
                    resume()
                }
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: return true
        val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
            .build()
            .also { audioFocusRequest = it }
        return am.requestAudioFocus(req) != AudioManager.AUDIOFOCUS_REQUEST_FAILED
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        audioFocusRequest?.let { req ->
            runCatching { am.abandonAudioFocusRequest(req) }
        }
    }

    private fun ensureLocks() {
        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (wakeLock == null && pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YCubeMusic::WebViewWakeLock").apply {
                setReferenceCounted(false)
            }
        }
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiLock == null && wm != null) {
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "YCubeMusic::WebViewWifiLock").apply {
                setReferenceCounted(false)
            }
        }
        runCatching { wakeLock?.let { if (!it.isHeld) it.acquire(6L * 60L * 60_000L) } }
        runCatching { wifiLock?.let { if (!it.isHeld) it.acquire() } }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
    }

    @SuppressLint("JavascriptInterface")
    fun attachWebView(webView: BackgroundWebView) {
        if (attachedWebView === webView) return
        attachedWebView = webView
        webView.allowTouchInteraction = videoOverlayActive
        webView.isActivelyPlaying = desiredPlaying

        webView.addJavascriptInterface(YCubeJsBridge(), BRIDGE_NAME)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null) {
                    Log.d(WV_ENGINE_TAG, "JS [${consoleMessage.messageLevel()}] ${consoleMessage.message()}")
                }
                return super.onConsoleMessage(consoleMessage)
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                return when (WebViewAdBlockPolicy.evaluate(url)) {
                    WebViewAdBlockPolicy.InterceptDecision.BLOCK_AD -> {
                        Log.d(WV_ENGINE_TAG, "AD_BLOCK_204 url=${url.take(140)}")
                        WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            204,
                            "No Content",
                            emptyMap(),
                            ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                    WebViewAdBlockPolicy.InterceptDecision.ALLOW -> {
                        if (url.contains("/api/stats/watchtime") || url.contains("/api/stats/playback")) {
                            Log.d(WV_ENGINE_TAG, "TELEMETRY_PASS url=${url.take(160)}")
                        }
                        null
                    }
                }
            }

            override fun onPageStarted(
                view: WebView?,
                url: String?,
                favicon: android.graphics.Bitmap?,
            ) {
                super.onPageStarted(view, url, favicon)
                if (url.isNullOrBlank() || url == ABOUT_BLANK) return
                view?.evaluateJavascript(
                    BackgroundWebViewSpec.buildDocumentStartVisibilitySpoofScript(),
                    null,
                )
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url.isNullOrBlank() || url == ABOUT_BLANK) return
                val gen = generationGuard.current()
                if (gen <= 0L) return
                Log.d(WV_ENGINE_TAG, "onPageFinished gen=$gen url=$url")
                injectTier2Runtime(view, gen)
            }
        }

        val pending = pendingLoadRequest
        if (pending != null) {
            pendingLoadRequest = null
            dispatchLoadOnMain(webView, pending)
        }
    }

    private fun injectTier2Runtime(webView: WebView?, gen: Long) {
        val wv = webView ?: return
        val script = BackgroundWebViewSpec.buildTier2PlayerRuntimeScript(
            generationId = gen,
            initialGain = effectiveGain(),
            playbackSpeed = currentSpeed,
            quality = currentQuality,
            videoOverlayActive = videoOverlayActive,
            desiredPlaying = desiredPlaying,
        )
        wv.evaluateJavascript(script, null)
    }

    fun updateSession(session: AuthSession?) {
        currentSession = session
        attachedWebView?.let { wv ->
            mainHandler.post { wv.syncAuthCookies(session) }
        }
    }

    fun playTrack(
        track: QueueTrack,
        startPositionMs: Long = 0L,
        isVideo: Boolean = false,
    ) {
        val gen = generationGuard.nextGeneration()
        val safeStart = startPositionMs.coerceAtLeast(0L)
        val initialDurMs = track.durationSeconds.coerceAtLeast(0) * 1000L

        activeTrack = track
        pendingStartPositionMs = safeStart
        desiredPlaying = true
        pausedByTransientAudioFocus = false
        usedMobileFallbackForGen = -1L
        _lastError.value = null
        _isBuffering.value = true
        _isPlaying.value = false
        _positionMs.value = safeStart
        if (initialDurMs > 0L) {
            _durationMs.value = initialDurMs
        }

        PlaybackService.ensureStartedForWebView(context)
        requestAudioFocus()
        ensureLocks()
        publishSnapshot(isPlayingNow = false, isBufferingNow = true, isReadyNow = false)

        val load = PendingLoad(
            track = track,
            startPositionMs = safeStart,
            isVideo = isVideo,
            generation = gen,
        )
        val wv = attachedWebView
        if (wv == null) {
            pendingLoadRequest = load
            return
        }
        mainHandler.post {
            if (generationGuard.isCurrent(gen)) {
                dispatchLoadOnMain(wv, load)
            }
        }
    }

    private fun dispatchLoadOnMain(webView: BackgroundWebView, req: PendingLoad) {
        if (!generationGuard.isCurrent(req.generation)) return
        webView.onResume()
        webView.resumeTimers()
        webView.isActivelyPlaying = true
        webView.syncAuthCookies(currentSession)
        val watchUrl = BackgroundWebViewSpec.buildWatchUrl(req.track.videoId, req.isVideo)
        currentLoadedUrl = watchUrl
        Log.d(WV_ENGINE_TAG, "loadUrl gen=${req.generation} url=$watchUrl")
        webView.loadUrl(watchUrl)
    }

    fun pause() = pauseInternal(abandonFocus = true)

    private fun pauseInternal(abandonFocus: Boolean) {
        desiredPlaying = false
        _isPlaying.value = false
        _isBuffering.value = false
        if (abandonFocus) {
            pausedByTransientAudioFocus = false
            abandonAudioFocus()
        }
        releaseLocks()
        attachedWebView?.let { wv ->
            wv.isActivelyPlaying = false
            mainHandler.post {
                wv.evaluateJavascript("window.__ycubePause && window.__ycubePause();", null)
            }
        }
        publishSnapshot(isPlayingNow = false, isBufferingNow = false, isReadyNow = activeTrack != null)
    }

    fun resume() {
        val track = activeTrack ?: return
        desiredPlaying = true
        requestAudioFocus()
        ensureLocks()
        val wv = attachedWebView
        if (wv == null || currentLoadedUrl == ABOUT_BLANK) {
            playTrack(track, _positionMs.value, videoOverlayActive)
            return
        }
        wv.isActivelyPlaying = true
        mainHandler.post {
            wv.onResume()
            wv.resumeTimers()
            wv.evaluateJavascript("window.__ycubePlay && window.__ycubePlay();", null)
        }
    }

    fun seekToMs(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _positionMs.value = clamped
        pendingStartPositionMs = 0L
        attachedWebView?.let { wv ->
            mainHandler.post {
                wv.evaluateJavascript("window.__ycubeSeekMs && window.__ycubeSeekMs($clamped);", null)
            }
        }
        publishSnapshot(
            isPlayingNow = _isPlaying.value,
            isBufferingNow = _isBuffering.value,
            isReadyNow = activeTrack != null,
        )
    }

    fun setVolume(volume: Float) {
        _volume.value = volume.coerceIn(0f, 1f)
        applyEffectiveGainToWebView()
    }

    private fun effectiveGain(): Float = (_volume.value * duckScale).coerceIn(0f, 1f)

    private fun applyEffectiveGainToWebView() {
        val gain = effectiveGain()
        attachedWebView?.let { wv ->
            mainHandler.post {
                wv.evaluateJavascript("window.__ycubeSetGain && window.__ycubeSetGain($gain);", null)
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        currentSpeed = clamped
        attachedWebView?.let { wv ->
            mainHandler.post {
                wv.evaluateJavascript("window.__ycubeSetSpeed && window.__ycubeSetSpeed($clamped);", null)
            }
        }
        publishSnapshot(
            isPlayingNow = _isPlaying.value,
            isBufferingNow = _isBuffering.value,
            isReadyNow = activeTrack != null,
        )
    }

    fun setPlaybackQuality(quality: PlaybackQuality) {
        currentQuality = quality
        attachedWebView?.let { wv ->
            mainHandler.post {
                wv.evaluateJavascript(
                    "window.__ycubeSetQuality && window.__ycubeSetQuality('${quality.ytQualityValue}');",
                    null,
                )
            }
        }
    }

    fun setVideoOverlayActive(active: Boolean) {
        videoOverlayActive = active
        attachedWebView?.let { wv ->
            wv.allowTouchInteraction = active
            mainHandler.post {
                val flag = if (active) "true" else "false"
                wv.evaluateJavascript(
                    "window.__ycubeSetVideoOverlay && window.__ycubeSetVideoOverlay($flag);",
                    null,
                )
            }
        }
    }

    fun getCurrentPositionMs(): Long = _positionMs.value

    fun stop() {
        generationGuard.nextGeneration()
        desiredPlaying = false
        pendingStartPositionMs = 0L
        _isPlaying.value = false
        _isBuffering.value = false
        abandonAudioFocus()
        releaseLocks()
        currentLoadedUrl = ABOUT_BLANK
        attachedWebView?.let { wv ->
            wv.isActivelyPlaying = false
            wv.allowTouchInteraction = false
            mainHandler.post {
                wv.stopLoading()
                wv.loadUrl(ABOUT_BLANK)
            }
        }
        _liveSnapshot.value = EngineLiveSnapshot(
            mediaId = null,
            isPlaying = false,
            isBuffering = false,
            isReady = false,
            positionMs = _positionMs.value,
            durationMs = _durationMs.value,
        )
        PlaybackService.clearWebViewMirrorState()
    }

    fun release() {
        stop()
        attachedWebView?.let { wv ->
            mainHandler.post {
                runCatching {
                    wv.removeJavascriptInterface(BRIDGE_NAME)
                    wv.destroy()
                }
            }
        }
        attachedWebView = null
    }

    private fun publishSnapshot(
        isPlayingNow: Boolean,
        isBufferingNow: Boolean,
        isReadyNow: Boolean,
    ) {
        val track = activeTrack
        val snap = EngineLiveSnapshot(
            mediaId = track?.videoId,
            isPlaying = isPlayingNow,
            isBuffering = isBufferingNow,
            isReady = isReadyNow,
            positionMs = _positionMs.value,
            durationMs = _durationMs.value,
            title = track?.title,
            artistName = track?.artistName,
            thumbnailUrl = track?.resolvedThumbnailUrl,
        )
        _liveSnapshot.value = snap
        if (track != null) {
            PlaybackService.updateWebViewMirrorState(
                WebViewMirrorPlaybackState(
                    mediaId = track.videoId,
                    title = track.title,
                    artistName = track.artistName,
                    artworkUri = track.resolvedThumbnailUrl?.let { Uri.parse(it) },
                    isPlaying = isPlayingNow,
                    isBuffering = isBufferingNow,
                    positionMs = _positionMs.value,
                    durationMs = _durationMs.value.coerceAtLeast(track.durationSeconds.coerceAtLeast(0) * 1000L),
                    playbackSpeed = currentSpeed,
                ),
            )
        }
    }

    private inner class YCubeJsBridge {
        @JavascriptInterface
        fun onMetadataReady(gen: Long, durationMs: Long) {
            if (!generationGuard.isCurrent(gen)) return
            mainHandler.post {
                if (!generationGuard.isCurrent(gen)) return@post
                if (durationMs > 0L) {
                    _durationMs.value = durationMs
                }
                val startPos = pendingStartPositionMs
                if (startPos > 5_000L && (durationMs <= 0L || startPos < (durationMs * 0.95).toLong())) {
                    pendingStartPositionMs = 0L
                    _positionMs.value = startPos
                    attachedWebView?.evaluateJavascript("window.__ycubeSeekMs && window.__ycubeSeekMs($startPos);", null)
                } else {
                    pendingStartPositionMs = 0L
                }
                applyEffectiveGainToWebView()
                setPlaybackSpeed(currentSpeed)
                setPlaybackQuality(currentQuality)
                setVideoOverlayActive(videoOverlayActive)
                publishSnapshot(_isPlaying.value, _isBuffering.value, isReadyNow = true)
            }
        }

        @JavascriptInterface
        fun onProgress(gen: Long, positionMs: Long, durationMs: Long, @Suppress("UNUSED_PARAMETER") bufferedMs: Long) {
            if (!generationGuard.isCurrent(gen)) return
            mainHandler.post {
                if (!generationGuard.isCurrent(gen)) return@post
                if (positionMs >= 0L) {
                    _positionMs.value = positionMs
                }
                if (durationMs > 0L) {
                    _durationMs.value = durationMs
                }
                publishSnapshot(_isPlaying.value, _isBuffering.value, isReadyNow = true)
            }
        }

        @JavascriptInterface
        fun onPlaybackStateChanged(gen: Long, isPlayingNow: Boolean, isBufferingNow: Boolean) {
            if (!generationGuard.isCurrent(gen)) return
            mainHandler.post {
                if (!generationGuard.isCurrent(gen)) return@post
                val resolvedPlaying = isPlayingNow && desiredPlaying
                _isPlaying.value = resolvedPlaying
                _isBuffering.value = isBufferingNow && !resolvedPlaying
                attachedWebView?.isActivelyPlaying = resolvedPlaying
                if (resolvedPlaying) {
                    ensureLocks()
                }
                publishSnapshot(resolvedPlaying, _isBuffering.value, isReadyNow = true)
            }
        }

        @JavascriptInterface
        fun onTrackEnded(gen: Long) {
            if (!generationGuard.markEndedIfCurrent(gen)) return
            mainHandler.post {
                _isPlaying.value = false
                _isBuffering.value = false
                attachedWebView?.isActivelyPlaying = false
                publishSnapshot(isPlayingNow = false, isBufferingNow = false, isReadyNow = true)
                onTrackEnded?.invoke()
            }
        }

        @JavascriptInterface
        fun onPlayerError(gen: Long, reason: String) {
            if (!generationGuard.isCurrent(gen)) return
            mainHandler.post {
                if (!generationGuard.isCurrent(gen)) return@post
                val track = activeTrack
                if (track != null &&
                    usedMobileFallbackForGen != gen &&
                    currentLoadedUrl.contains("music.youtube.com")
                ) {
                    usedMobileFallbackForGen = gen
                    val fallbackUrl = BackgroundWebViewSpec.buildMobileFallbackWatchUrl(track.videoId)
                    currentLoadedUrl = fallbackUrl
                    Log.w(WV_ENGINE_TAG, "Fallback to m.youtube.com for ${track.videoId}: $reason")
                    attachedWebView?.syncAuthCookies(currentSession)
                    attachedWebView?.loadUrl(fallbackUrl)
                    return@post
                }
                _isPlaying.value = false
                _isBuffering.value = false
                _lastError.value = reason
                onStreamPlaybackFailed?.invoke(reason)
            }
        }
    }

    companion object {
        const val ABOUT_BLANK = "about:blank"
        const val BRIDGE_NAME = "YCubeBridge"
    }
}
