package com.ytmkmp.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import javafx.application.Platform
import javafx.embed.swing.JFXPanel
import javafx.scene.Scene
import javafx.scene.layout.StackPane
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import javafx.scene.media.MediaView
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
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.component.CallbackMediaPlayerComponent
import java.awt.Color
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

actual val preferMp4AudioForPlatform: Boolean = true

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

    actual var onTrackEnded: (() -> Unit)? = null
    actual var onMediaNextRequested: (() -> Unit)? = null
    actual var onMediaPreviousRequested: (() -> Unit)? = null

    private val audioCacheDir = File(System.getProperty("user.home"), ".ytm-kmp/cache/audio").apply { mkdirs() }
    private val proxy = LocalAudioStreamProxy(audioCacheDir)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // vlcj backend (preferred when libvlc is present)
    private var vlcChecked = false
    private var vlcAvailable = false
    private var vlcComponent: CallbackMediaPlayerComponent? = null
    private var vlcPendingSeekMs: Long = 0L
    private var vlcTickerJob: Job? = null

    // JavaFX fallback backend
    private var fxReady = false
    private var fxPlayer: MediaPlayer? = null
    private var fxVideoPanel: JFXPanel? = null
    private var fxMediaView: MediaView? = null

    @Synchronized
    private fun ensureVlcBackend(): Boolean {
        if (vlcChecked) return vlcAvailable
        vlcChecked = true
        vlcAvailable = runCatching {
            val found = NativeDiscovery().discover()
            if (!found) return@runCatching false
            val comp = CallbackMediaPlayerComponent()
            comp.mediaPlayer().events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                override fun playing(mediaPlayer: uk.co.caprica.vlcj.player.base.MediaPlayer?) {
                    _isBuffering.value = false
                    _isPlaying.value = true
                    mediaPlayer?.audio()?.setVolume((_volume.value * 100f).toInt().coerceIn(0, 100))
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
                    _lastError.value = "Lỗi phát vlcj media."
                }
            })
            vlcComponent = comp
            true
        }.getOrDefault(false)
        return vlcAvailable
    }

    private fun startVlcPositionTicker() {
        vlcTickerJob?.cancel()
        vlcTickerJob = scope.launch {
            while (isActive) {
                val mp = vlcComponent?.mediaPlayer()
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

    private fun ensureJavaFxInitialized(): Boolean {
        if (fxReady) return true
        return runCatching {
            runCatching { Platform.startup {} }
            Platform.setImplicitExit(false)
            fxReady = true
            true
        }.onFailure { err ->
            _lastError.value = "JavaFX Media chưa khả dụng trên hệ thống: ${err.message}"
        }.getOrDefault(false)
    }

    internal fun getOrCreateVideoSwingComponent(): JComponent {
        if (ensureVlcBackend()) {
            val comp = vlcComponent
            if (comp != null) {
                return comp.videoSurfaceComponent() as? JComponent ?: comp
            }
        }
        if (fxVideoPanel == null && ensureJavaFxInitialized()) {
            val panel = JFXPanel()
            fxVideoPanel = panel
            Platform.runLater {
                val mv = MediaView(fxPlayer).apply {
                    isPreserveRatio = true
                }
                fxMediaView = mv
                val root = StackPane(mv).apply {
                    style = "-fx-background-color: #09090B;"
                }
                mv.fitWidthProperty().bind(root.widthProperty())
                mv.fitHeightProperty().bind(root.heightProperty())
                panel.scene = Scene(root)
            }
        }
        return fxVideoPanel ?: JPanel().apply { background = Color(0x09, 0x09, 0x0B) }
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
        _positionMs.value = startPositionMs.coerceAtLeast(0L)
        _positionSeconds.value = (startPositionMs / 1000L).toInt().coerceAtLeast(0)

        val proxiedUrl = proxy.registerStream(
            videoId = track.videoId,
            remoteUrl = url,
            headers = headers,
            cacheable = !isVideo,
            extension = if (isVideo) "mp4" else "m4a",
        )

        if (ensureVlcBackend()) {
            val comp = vlcComponent
            if (comp != null) {
                vlcPendingSeekMs = startPositionMs.coerceAtLeast(0L)
                SwingUtilities.invokeLater {
                    runCatching {
                        val opts = if (isVideo) {
                            arrayOf(":network-caching=1200")
                        } else {
                            arrayOf(":no-video", ":network-caching=1000")
                        }
                        comp.mediaPlayer().media().play(proxiedUrl, *opts)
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
                fxPlayer = player
                fxMediaView?.mediaPlayer = player

                media.setOnError {
                    _lastError.value = media.error?.message ?: "Lỗi giải mã media"
                    _isBuffering.value = false
                    _isPlaying.value = false
                }

                player.setOnError {
                    _lastError.value = player.error?.message ?: "Lỗi phát MediaPlayer"
                    _isBuffering.value = false
                    _isPlaying.value = false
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
        vlcComponent?.let { comp ->
            SwingUtilities.invokeLater { runCatching { comp.mediaPlayer().controls().setPause(true) } }
            _isPlaying.value = false
            return
        }
        if (!fxReady) return
        Platform.runLater {
            runCatching { fxPlayer?.pause() }
            _isPlaying.value = false
        }
    }

    actual fun resume() {
        vlcComponent?.let { comp ->
            SwingUtilities.invokeLater { runCatching { comp.mediaPlayer().controls().play() } }
            return
        }
        if (!fxReady) return
        Platform.runLater {
            runCatching { fxPlayer?.play() }
        }
    }

    actual fun seekTo(seconds: Int) = seekToMs(seconds.coerceAtLeast(0) * 1000L)

    actual fun seekToMs(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _positionMs.value = clamped
        _positionSeconds.value = (clamped / 1000L).toInt()

        vlcComponent?.let { comp ->
            SwingUtilities.invokeLater { runCatching { comp.mediaPlayer().controls().setTime(clamped) } }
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
        vlcComponent?.let { comp ->
            SwingUtilities.invokeLater {
                runCatching { comp.mediaPlayer().audio().setVolume((clamped * 100f).toInt().coerceIn(0, 100)) }
            }
        }
        if (fxReady) {
            Platform.runLater { runCatching { fxPlayer?.volume = clamped.toDouble() } }
        }
    }

    actual fun stop() {
        _isPlaying.value = false
        _isBuffering.value = false
        vlcTickerJob?.cancel()
        vlcComponent?.let { comp ->
            SwingUtilities.invokeLater { runCatching { comp.mediaPlayer().controls().stop() } }
        }
        if (fxReady) {
            Platform.runLater { disposeCurrentFxPlayer() }
        }
    }

    actual fun getCacheSizeBytes(): Long =
        audioCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    actual fun clearCache(): Long {
        val freed = getCacheSizeBytes()
        audioCacheDir.listFiles()?.forEach { it.deleteRecursively() }
        return freed
    }

    actual fun release() {
        stop()
        vlcComponent?.let { comp ->
            SwingUtilities.invokeLater {
                runCatching { comp.release() }
            }
        }
        vlcComponent = null
        scope.cancel()
        proxy.shutdown()
    }

    private fun disposeCurrentFxPlayer() {
        fxMediaView?.mediaPlayer = null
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
    SwingPanel(
        factory = { engine.getOrCreateVideoSwingComponent() },
        modifier = modifier,
    )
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
    private val executor = Executors.newCachedThreadPool()

    private val server: HttpServer? = runCatching {
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/stream/") { exchange -> handleExchange(exchange) }
            this.executor = this@LocalAudioStreamProxy.executor
            start()
        }
    }.getOrNull()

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

                if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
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
        runCatching { server?.stop(0) }
        runCatching { executor.shutdownNow() }
    }
}
