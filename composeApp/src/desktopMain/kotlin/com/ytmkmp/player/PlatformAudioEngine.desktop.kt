package com.ytmkmp.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import javafx.application.Platform
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import javafx.util.Duration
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
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

actual val preferMp4AudioForPlatform: Boolean = true
actual fun currentElapsedRealtimeMs(): Long = System.nanoTime() / 1_000_000L

actual class PlatformAudioEngine {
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

    private val _volume = MutableStateFlow(0.85f)
    actual val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    actual val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _liveSnapshot = MutableStateFlow<EngineLiveSnapshot?>(null)
    actual val liveSnapshot: StateFlow<EngineLiveSnapshot?> = _liveSnapshot.asStateFlow()

    private val _videoFrame = MutableStateFlow<ImageBitmap?>(null)
    internal val videoFrame: StateFlow<ImageBitmap?> = _videoFrame.asStateFlow()

    actual var onTrackEnded: (() -> Unit)? = null
    actual var onMediaNextRequested: (() -> Unit)? = null
    actual var onMediaPreviousRequested: (() -> Unit)? = null
    actual var onSleepTimerExpired: (() -> Unit)? = null
    actual var onStreamPlaybackFailed: ((String) -> Unit)? = null
    actual var onPlayRequestedWhenIdle: (() -> Unit)? = null
    actual var onServiceStartedRestoreQueue: (() -> Unit)? = null
    @Volatile
    private var currentMediaId: String? = null
    private var sleepTimerJob: Job? = null
    @Volatile
    private var sleepAfterTrack = false

    private val audioCacheDir = File(System.getProperty("user.home"), ".ytm-kmp/cache/audio").apply { mkdirs() }
    private val proxy = LocalAudioStreamProxy(audioCacheDir)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // vlcj headless callback backend (zero Swing/AWT components to avoid Wayland/X11 white screen)
    private var vlcChecked = false
    private var vlcAvailable = false
    private var vlcFactory: MediaPlayerFactory? = null
    private var vlcPlayer: EmbeddedMediaPlayer? = null
    private var vlcPendingSeekMs: Long = 0L
    private var vlcTickerJob: Job? = null
    private val renderVideoFrames = AtomicBoolean(false)
    @Volatile
    private var currentPlaybackSpeed: Float = 1.0f
    private var frameBufferWidth = 0
    private var frameBufferHeight = 0
    private var framePixelBytes = ByteArray(0)

    // JavaFX fallback audio backend when libvlc is unavailable
    private var fxReady = false
    private var fxPlayer: MediaPlayer? = null

    @Synchronized
    private fun ensureVlcBackend(): Boolean {
        if (System.getProperty("ytmkmp.test.disableAudioBackend") == "true") {
            vlcChecked = true
            vlcAvailable = false
            return false
        }
        if (vlcChecked) return vlcAvailable
        vlcChecked = true
        vlcAvailable = runCatching {
            val found = NativeDiscovery().discover()
            if (!found) return@runCatching false

            val factory = MediaPlayerFactory(
                "--no-video-title-show",
                "--quiet",
                "--network-caching=400",
                "--http-reconnect",
            )
            val player = factory.mediaPlayers().newEmbeddedMediaPlayer()

            val bufferCallback = object : BufferFormatCallback {
                override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
                    val w = sourceWidth.coerceAtLeast(2)
                    val h = sourceHeight.coerceAtLeast(2)
                    frameBufferWidth = w
                    frameBufferHeight = h
                    framePixelBytes = ByteArray(w * h * 4)
                    return RV32BufferFormat(w, h)
                }

                override fun allocatedBuffers(buffers: Array<out ByteBuffer>) = Unit
            }

            val renderCallback = RenderCallback { _, nativeBuffers, bufferFormat ->
                if (!renderVideoFrames.get() || nativeBuffers.isEmpty()) return@RenderCallback
                val w = bufferFormat.width.coerceAtLeast(1)
                val h = bufferFormat.height.coerceAtLeast(1)
                val pitch = bufferFormat.pitches.firstOrNull() ?: (w * 4)
                val buf = nativeBuffers[0].duplicate()
                buf.rewind()
                val required = pitch * h
                val copyLen = minOf(required, buf.remaining())
                if (copyLen < w * h * 4) return@RenderCallback
                if (framePixelBytes.size < copyLen) {
                    framePixelBytes = ByteArray(copyLen)
                }
                buf.get(framePixelBytes, 0, copyLen)

                val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
                org.jetbrains.skia.Image.makeRaster(info, framePixelBytes, pitch).use { skiaImg ->
                    _videoFrame.value = skiaImg.toComposeImageBitmap()
                }
            }

            val videoSurface = factory.videoSurfaces().newVideoSurface(bufferCallback, renderCallback, true)
            player.videoSurface().set(videoSurface)

            player.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                override fun playing(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?) {
                    _isBuffering.value = false
                    _isPlaying.value = true
                    mediaPlayer?.audio()?.setVolume((_volume.value * 100f).roundToInt().coerceIn(0, 100))
                    mediaPlayer?.controls()?.setRate(currentPlaybackSpeed)
                    val seekTarget = vlcPendingSeekMs
                    if (seekTarget > 0L) {
                        vlcPendingSeekMs = 0L
                        mediaPlayer?.controls()?.setTime(seekTarget)
                    }
                    startVlcPositionTicker()
                }

                override fun paused(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?) {
                    _isPlaying.value = false
                }

                override fun stopped(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?) {
                    _isPlaying.value = false
                    vlcTickerJob?.cancel()
                }

                override fun buffering(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?, newCache: Float) {
                    _isBuffering.value = newCache < 99.5f
                }

                override fun lengthChanged(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?, newLength: Long) {
                    if (newLength > 0L) {
                        _durationMs.value = newLength
                        _durationSeconds.value = (newLength / 1000L).toInt()
                    }
                }

                override fun timeChanged(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?, newTime: Long) {
                    if (newTime >= 0L) {
                        _positionMs.value = newTime
                        _positionSeconds.value = (newTime / 1000L).toInt()
                    }
                }

                override fun finished(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?) {
                    _isPlaying.value = false
                    vlcTickerJob?.cancel()
                    onTrackEnded?.invoke()
                }

                override fun error(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?) {
                    _isBuffering.value = false
                    _isPlaying.value = false
                    vlcTickerJob?.cancel()
                    val msg = "Lỗi phát vlcj media."
                    _lastError.value = msg
                    onStreamPlaybackFailed?.invoke(msg)
                }
            })

            vlcFactory = factory
            vlcPlayer = player
            true
        }.getOrDefault(false)
        return vlcAvailable
    }

    private fun startVlcPositionTicker() {
        vlcTickerJob?.cancel()
        vlcTickerJob = scope.launch {
            while (isActive) {
                val mp = vlcPlayer
                if (mp != null && mp.status().isPlaying) {
                    val t = mp.status().time()
                    val len = mp.status().length()
                    if (t >= 0L) {
                        _positionMs.value = t
                        _positionSeconds.value = (t / 1000L).toInt()
                    }
                    if (len > 0L) {
                        _durationMs.value = len
                        _durationSeconds.value = (len / 1000L).toInt()
                    }
                }
                delay(400L)
            }
        }
    }

    private fun isGraphicalDisplayAvailable(): Boolean {
        if (System.getProperty("ytmkmp.test.disableAudioBackend") == "true") return false
        if (java.awt.GraphicsEnvironment.isHeadless()) return false
        val os = System.getProperty("os.name").orEmpty().lowercase()
        if (os.contains("linux")) {
            val hasDisplay = !System.getenv("DISPLAY").isNullOrBlank()
            val hasWayland = !System.getenv("WAYLAND_DISPLAY").isNullOrBlank()
            if (!hasDisplay && !hasWayland) return false
        }
        return true
    }

    private fun ensureJavaFxInitialized(): Boolean {
        if (fxReady) return true
        if (!isGraphicalDisplayAvailable()) {
            _lastError.value = "JavaFX Media không khả dụng trong môi trường headless"
            return false
        }
        return runCatching {
            runCatching { Platform.startup {} }
            Platform.setImplicitExit(false)
            fxReady = true
            true
        }.onFailure { err ->
            _lastError.value = "JavaFX Media chưa khả dụng trên hệ thống: ${err.message}"
        }.getOrDefault(false)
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
        currentMediaId = track.videoId
        _positionMs.value = startPositionMs.coerceAtLeast(0L)
        _positionSeconds.value = (startPositionMs / 1000L).toInt().coerceAtLeast(0)
        renderVideoFrames.set(isVideo)
        if (!isVideo) {
            _videoFrame.value = null
        }

        if (System.getProperty("ytmkmp.test.disableAudioBackend") == "true") {
            if (track.durationSeconds > 0) {
                val durMs = track.durationSeconds * 1000L
                _durationMs.value = durMs
                _durationSeconds.value = track.durationSeconds
            }
            _isBuffering.value = false
            _isPlaying.value = true
            _liveSnapshot.value = EngineLiveSnapshot(
                mediaId = track.videoId,
                isPlaying = true,
                isBuffering = false,
                isReady = true,
                positionMs = startPositionMs.coerceAtLeast(0L),
                durationMs = _durationMs.value,
                title = track.title,
                artistName = track.artistName,
                thumbnailUrl = track.thumbnailUrl,
            )
            return
        }

        val proxiedUrl = proxy.registerStream(
            videoId = track.videoId,
            remoteUrl = url,
            headers = headers,
            cacheable = !isVideo,
            extension = if (isVideo) "mp4" else "m4a",
        )

        if (ensureVlcBackend()) {
            val mp = vlcPlayer
            if (mp != null) {
                vlcPendingSeekMs = startPositionMs.coerceAtLeast(0L)
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        val opts = if (isVideo) {
                            arrayOf(":network-caching=400", ":http-reconnect")
                        } else {
                            arrayOf(":no-video", ":network-caching=400", ":http-reconnect")
                        }
                        mp.media().play(proxiedUrl, *opts)
                    }.onFailure { err ->
                        _isBuffering.value = false
                        _lastError.value = "Lỗi khởi chạy vlcj: ${err.message}"
                    }
                }
                return
            }
        }

        if (!ensureJavaFxInitialized()) {
            _isBuffering.value = false
            return
        }

        Platform.runLater {
            runCatching {
                disposeCurrentFxPlayer()

                val media = Media(proxiedUrl)
                val player = MediaPlayer(media)
                player.volume = _volume.value.toDouble()
                player.rate = currentPlaybackSpeed.toDouble()
                fxPlayer = player

                media.setOnError {
                    val msg = media.error?.message ?: "Lỗi giải mã media"
                    _lastError.value = msg
                    _isBuffering.value = false
                    _isPlaying.value = false
                    onStreamPlaybackFailed?.invoke(msg)
                }

                player.setOnError {
                    val msg = player.error?.message ?: "Lỗi phát MediaPlayer"
                    _lastError.value = msg
                    _isBuffering.value = false
                    _isPlaying.value = false
                    onStreamPlaybackFailed?.invoke(msg)
                }

                player.setOnReady {
                    val durMs = media.duration?.toMillis()?.toLong() ?: (track.durationSeconds * 1000L)
                    if (durMs > 0L) {
                        _durationMs.value = durMs
                        _durationSeconds.value = (durMs / 1000L).toInt()
                    }
                    if (startPositionMs > 0L) {
                        player.seek(Duration.millis(startPositionMs.toDouble()))
                    }
                    _isBuffering.value = false
                    player.play()
                }

                player.statusProperty().addListener { _, _, status ->
                    when (status) {
                        MediaPlayer.Status.PLAYING -> {
                            _isBuffering.value = false
                            _isPlaying.value = true
                        }
                        MediaPlayer.Status.PAUSED,
                        MediaPlayer.Status.STOPPED,
                        MediaPlayer.Status.READY -> _isPlaying.value = false
                        MediaPlayer.Status.STALLED -> _isBuffering.value = true
                        else -> Unit
                    }
                }

                player.currentTimeProperty().addListener { _, _, newTime ->
                    if (newTime != null && !newTime.isUnknown) {
                        val ms = newTime.toMillis().toLong().coerceAtLeast(0L)
                        _positionMs.value = ms
                        _positionSeconds.value = (ms / 1000L).toInt()
                    }
                }

                player.setOnEndOfMedia {
                    _isPlaying.value = false
                    onTrackEnded?.invoke()
                }
            }.onFailure { err ->
                _isBuffering.value = false
                _isPlaying.value = false
                _lastError.value = "Không thể phát audio trên Desktop: ${err.message}"
            }
        }
    }

    actual fun pause() {
        vlcPlayer?.let { mp ->
            scope.launch(Dispatchers.IO) { runCatching { mp.controls().setPause(true) } }
            _isPlaying.value = false
            return
        }
        _isPlaying.value = false
        if (!fxReady) return
        Platform.runLater {
            runCatching { fxPlayer?.pause() }
        }
    }

    actual fun resume() {
        if (System.getProperty("ytmkmp.test.disableAudioBackend") == "true") {
            if (currentMediaId != null) {
                _isPlaying.value = true
            } else {
                onPlayRequestedWhenIdle?.invoke()
            }
            return
        }
        vlcPlayer?.let { mp ->
            scope.launch(Dispatchers.IO) {
                val ok = runCatching {
                    val state = mp.status().state()
                    val canResumeDirect = state == uk.co.caprica.vlcj.player.base.State.PAUSED ||
                        state == uk.co.caprica.vlcj.player.base.State.PLAYING
                    if (canResumeDirect) {
                        mp.controls().play()
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)
                if (!ok) {
                    onStreamPlaybackFailed?.invoke("Luồng vlcj đã dừng, đang nạp lại...")
                }
            }
            return
        }
        if (!fxReady) {
            onStreamPlaybackFailed?.invoke("Trình phát chưa sẵn sàng, đang nạp lại...")
            return
        }
        Platform.runLater {
            val p = fxPlayer
            if (p == null) {
                onStreamPlaybackFailed?.invoke("MediaPlayer đã giải phóng, đang nạp lại...")
            } else {
                runCatching { p.play() }.onFailure { err ->
                    onStreamPlaybackFailed?.invoke(err.message ?: "Lỗi tiếp tục phát")
                }
            }
        }
    }

    actual fun seekTo(seconds: Int) = seekToMs(seconds.coerceAtLeast(0) * 1000L)

    actual fun seekToMs(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _positionMs.value = clamped
        _positionSeconds.value = (clamped / 1000L).toInt()

        vlcPlayer?.let { mp ->
            scope.launch(Dispatchers.IO) { runCatching { mp.controls().setTime(clamped) } }
            return
        }
        if (!fxReady) return
        Platform.runLater {
            runCatching { fxPlayer?.seek(Duration.millis(clamped.toDouble())) }
        }
    }

    actual fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _volume.value = clamped
        val vlcVol = (clamped * 100f).roundToInt().coerceIn(0, 100)
        vlcPlayer?.let { mp ->
            scope.launch(Dispatchers.IO) {
                runCatching { mp.audio().setVolume(vlcVol) }
            }
        }
        if (fxReady) {
            Platform.runLater { runCatching { fxPlayer?.volume = clamped.toDouble() } }
        }
    }

    actual fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        currentPlaybackSpeed = clamped
        vlcPlayer?.let { mp ->
            scope.launch(Dispatchers.IO) {
                runCatching { mp.controls().setRate(clamped) }
            }
        }
        if (fxReady) {
            Platform.runLater { runCatching { fxPlayer?.rate = clamped.toDouble() } }
        }
    }

    actual fun getCurrentPositionMs(): Long {
        val vlcPos = runCatching { vlcPlayer?.status()?.time() }.getOrNull()
        if (vlcPos != null && vlcPos >= 0L) return vlcPos
        return _positionMs.value
    }

    actual fun refreshPlaybackState() {
        val playingNow = runCatching { vlcPlayer?.status()?.isPlaying }.getOrNull()
            ?: _isPlaying.value
        if (playingNow != _isPlaying.value) {
            _isPlaying.value = playingNow
        }
        val pos = getCurrentPositionMs()
        val dur = _durationMs.value
        _liveSnapshot.value = EngineLiveSnapshot(
            mediaId = currentMediaId,
            isPlaying = playingNow,
            isBuffering = _isBuffering.value,
            isReady = !currentMediaId.isNullOrBlank() && !_isBuffering.value && dur > 0L,
            positionMs = pos,
            durationMs = dur,
        )
    }

    actual fun stop() {
        currentMediaId = null
        _isPlaying.value = false
        _isBuffering.value = false
        renderVideoFrames.set(false)
        _videoFrame.value = null
        vlcTickerJob?.cancel()
        vlcPlayer?.let { mp ->
            scope.launch(Dispatchers.IO) { runCatching { mp.controls().stop() } }
        }
        if (fxReady) {
            Platform.runLater { disposeCurrentFxPlayer() }
        }
    }

    actual fun scheduleSleepTimer(durationMs: Long) {
        cancelSleepTimer()
        val safeMs = durationMs.coerceAtLeast(1_000L)
        val endAt = currentElapsedRealtimeMs() + safeMs
        sleepTimerJob = scope.launch {
            while (isActive) {
                val remaining = endAt - currentElapsedRealtimeMs()
                if (remaining <= 0L) {
                    pause()
                    onSleepTimerExpired?.invoke()
                    break
                }
                delay(minOf(500L, remaining))
            }
        }
    }

    actual fun setSleepAfterCurrentTrack(enabled: Boolean) {
        if (enabled) {
            sleepTimerJob?.cancel()
            sleepTimerJob = null
            sleepAfterTrack = true
        } else {
            sleepAfterTrack = false
        }
    }

    actual fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepAfterTrack = false
    }

    actual fun getCacheSizeBytes(): Long =
        audioCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    actual fun clearCache(): Long {
        val freed = getCacheSizeBytes()
        audioCacheDir.listFiles()?.forEach { it.deleteRecursively() }
        return freed
    }

    actual fun release() {
        renderVideoFrames.set(false)
        _videoFrame.value = null
        _isPlaying.value = false
        _isBuffering.value = false
        vlcTickerJob?.cancel()

        val playerToRelease = vlcPlayer
        val factoryToRelease = vlcFactory
        vlcPlayer = null
        vlcFactory = null

        scope.cancel()
        proxy.shutdown()

        if (fxReady) {
            runCatching { Platform.runLater { disposeCurrentFxPlayer() } }
        }

        if (playerToRelease != null || factoryToRelease != null) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { playerToRelease?.controls()?.stop() }
                runCatching { playerToRelease?.release() }
                runCatching { factoryToRelease?.release() }
            }
        }
    }

    private fun disposeCurrentFxPlayer() {
        fxPlayer?.let { p ->
            runCatching { p.stop() }
            runCatching { p.dispose() }
        }
        fxPlayer = null
    }
}

@Composable
actual fun PlatformVideoSurface(
    engine: PlatformAudioEngine,
    modifier: Modifier,
) {
    val frame by engine.videoFrame.collectAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.background(Color(0xFF09090B)),
    ) {
        val currentFrame = frame
        if (currentFrame != null) {
            Image(
                bitmap = currentFrame,
                contentDescription = "Khung hình Video",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = "Đang tải khung hình Video...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Lightweight loopback HTTP Range proxy so vlcj / JavaFX MediaPlayer receives proper
 * User-Agent/Cookie headers, follows redirects, and supports Range seeking.
 */
private class LocalAudioStreamProxy(
    private val cacheDir: File,
) {
    private data class StreamEntry(
        val videoId: String,
        val remoteUrl: String,
        val headers: Map<String, String>,
        val cacheable: Boolean,
    )

    private val entries = ConcurrentHashMap<String, StreamEntry>()
    private val tokenCounter = AtomicLong(0L)
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "ycube-audio-proxy").apply { isDaemon = true }
    }
    @Volatile
    private var serverStarted = false

    private val server: HttpServer? by lazy {
        serverStarted = true
        runCatching {
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/stream/") { exchange -> handleExchange(exchange) }
                this.executor = this@LocalAudioStreamProxy.executor
                start()
            }
        }.getOrNull()
    }

    fun registerStream(
        videoId: String,
        remoteUrl: String,
        headers: Map<String, String>,
        cacheable: Boolean = true,
        extension: String = "m4a",
    ): String {
        val s = server ?: return remoteUrl
        val token = "${tokenCounter.incrementAndGet()}_${videoId.replace(Regex("[^a-zA-Z0-9_-]"), "")}"
        entries[token] = StreamEntry(videoId, remoteUrl, headers, cacheable)
        return "http://127.0.0.1:${s.address.port}/stream/$token.$extension"
    }

    private fun handleExchange(exchange: HttpExchange) {
        try {
            val path = exchange.requestURI.path.removePrefix("/stream/")
            val token = path.substringBefore(".")
            val entry = entries[token]
            if (entry == null) {
                exchange.sendResponseHeaders(404, -1)
                exchange.close()
                return
            }

            val cachedFile = File(cacheDir, "${entry.videoId}.m4a")
            if (entry.cacheable && cachedFile.isFile && cachedFile.length() > 1024L) {
                serveFromCacheFile(exchange, cachedFile)
                return
            }

            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            val conn = (URI(entry.remoteUrl).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = exchange.requestMethod
                instanceFollowRedirects = true
                connectTimeout = 8_000
                readTimeout = 20_000
                val hasCustomUa = entry.headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
                if (!hasCustomUa) {
                    setRequestProperty(
                        "User-Agent",
                        "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                    )
                }
                entry.headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (!rangeHeader.isNullOrBlank()) {
                    setRequestProperty("Range", rangeHeader)
                }
            }

            try {
                val status = conn.responseCode
                val contentType = conn.contentType ?: if (entry.cacheable) "audio/mp4" else "video/mp4"
                val contentLength = conn.contentLengthLong
                val contentRange = conn.getHeaderField("Content-Range")
                val acceptRanges = conn.getHeaderField("Accept-Ranges") ?: "bytes"

                exchange.responseHeaders.set("Content-Type", contentType)
                exchange.responseHeaders.set("Accept-Ranges", acceptRanges)
                if (!contentRange.isNullOrBlank()) {
                    exchange.responseHeaders.set("Content-Range", contentRange)
                }

                if (exchange.requestMethod.equals("HEAD", ignoreCase = true) || status !in 200..299) {
                    exchange.sendResponseHeaders(status, -1)
                    exchange.close()
                    return
                }

                val respLen = if (contentLength >= 0) contentLength else 0L
                exchange.sendResponseHeaders(status, respLen)

                val canCacheFull = entry.cacheable && status == 200 && rangeHeader.isNullOrBlank()
                val tempCache = if (canCacheFull) File(cacheDir, "${entry.videoId}.part") else null
                val cacheOut = tempCache?.outputStream()?.buffered()
                var completed = false

                try {
                    val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                    stream.use { input ->
                        exchange.responseBody.use { output ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                cacheOut?.write(buf, 0, read)
                            }
                            output.flush()
                        }
                    }
                    completed = true
                } finally {
                    runCatching { cacheOut?.close() }
                    if (completed && tempCache != null && tempCache.isFile && tempCache.length() > 1024L) {
                        tempCache.renameTo(cachedFile)
                    } else {
                        tempCache?.delete()
                    }
                }
            } finally {
                conn.disconnect()
            }
        } catch (_: Throwable) {
            runCatching { exchange.close() }
        }
    }

    private fun serveFromCacheFile(exchange: HttpExchange, file: File) {
        val total = file.length()
        val range = exchange.requestHeaders.getFirst("Range")
        exchange.responseHeaders.set("Content-Type", "audio/mp4")
        exchange.responseHeaders.set("Accept-Ranges", "bytes")

        var start = 0L
        var end = total - 1L
        var status = 200
        if (!range.isNullOrBlank() && range.startsWith("bytes=")) {
            val spec = range.removePrefix("bytes=").substringBefore(",")
            val sStr = spec.substringBefore("-")
            val eStr = spec.substringAfter("-", "")
            start = sStr.toLongOrNull() ?: 0L
            end = eStr.toLongOrNull()?.coerceAtMost(total - 1L) ?: (total - 1L)
            if (start <= end && start < total) {
                status = 206
                exchange.responseHeaders.set("Content-Range", "bytes $start-$end/$total")
            }
        }
        val len = (end - start + 1L).coerceAtLeast(0L)
        if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
            exchange.sendResponseHeaders(status, -1)
            exchange.close()
            return
        }
        exchange.sendResponseHeaders(status, len)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            exchange.responseBody.use { out ->
                val buf = ByteArray(32 * 1024)
                var remaining = len
                while (remaining > 0) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val r = raf.read(buf, 0, toRead)
                    if (r <= 0) break
                    out.write(buf, 0, r)
                    remaining -= r
                }
                out.flush()
            }
        }
    }

    fun shutdown() {
        if (serverStarted) {
            runCatching { server?.stop(0) }
        }
        runCatching { executor.shutdownNow() }
    }
}
