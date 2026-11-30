package com.ytmkmp.player

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import javafx.application.Platform
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import javafx.util.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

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

    private val _volume = MutableStateFlow(0.85f)
    actual val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    actual val lastError: StateFlow<String?> = _lastError.asStateFlow()

    actual var onTrackEnded: (() -> Unit)? = null
    actual var onMediaNextRequested: (() -> Unit)? = null
    actual var onMediaPreviousRequested: (() -> Unit)? = null

    private val audioCacheDir = File(System.getProperty("user.home"), ".ytm-kmp/cache/audio").apply { mkdirs() }
    private val proxy = LocalAudioStreamProxy(audioCacheDir)
    private var mediaPlayer: MediaPlayer? = null
    private var fxReady = false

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

    actual fun playStream(
        url: String,
        track: QueueTrack,
        startPositionSeconds: Int,
        headers: Map<String, String>,
    ) {
        _lastError.value = null
        _isBuffering.value = true

        if (!ensureJavaFxInitialized()) {
            _isBuffering.value = false
            return
        }

        val proxiedUrl = proxy.registerStream(
            videoId = track.videoId,
            remoteUrl = url,
            headers = headers,
        )

        Platform.runLater {
            runCatching {
                disposeCurrentPlayerOnFx()

                val media = Media(proxiedUrl)
                val player = MediaPlayer(media)
                player.volume = _volume.value.toDouble()
                mediaPlayer = player

                media.setOnError {
                    val msg = media.error?.message ?: "Lỗi giải mã media"
                    _lastError.value = msg
                    _isBuffering.value = false
                    _isPlaying.value = false
                }

                player.setOnError {
                    val msg = player.error?.message ?: "Lỗi phát MediaPlayer"
                    _lastError.value = msg
                    _isBuffering.value = false
                    _isPlaying.value = false
                }

                player.setOnReady {
                    val dur = media.duration?.toSeconds()?.toInt() ?: track.durationSeconds
                    if (dur > 0) _durationSeconds.value = dur
                    if (startPositionSeconds > 0) {
                        player.seek(Duration.seconds(startPositionSeconds.toDouble()))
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
                        MediaPlayer.Status.READY -> {
                            _isPlaying.value = false
                        }
                        MediaPlayer.Status.STALLED -> {
                            _isBuffering.value = true
                        }
                        else -> Unit
                    }
                }

                player.currentTimeProperty().addListener { _, _, newTime ->
                    if (newTime != null && !newTime.isUnknown) {
                        _positionSeconds.value = newTime.toSeconds().toInt().coerceAtLeast(0)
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
        if (!fxReady) return
        Platform.runLater {
            runCatching { mediaPlayer?.pause() }
            _isPlaying.value = false
        }
    }

    actual fun resume() {
        if (!fxReady) return
        Platform.runLater {
            runCatching { mediaPlayer?.play() }
        }
    }

    actual fun seekTo(seconds: Int) {
        _positionSeconds.value = seconds.coerceAtLeast(0)
        if (!fxReady) return
        Platform.runLater {
            runCatching { mediaPlayer?.seek(Duration.seconds(seconds.toDouble().coerceAtLeast(0.0))) }
        }
    }

    actual fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _volume.value = clamped
        if (!fxReady) return
        Platform.runLater {
            runCatching { mediaPlayer?.volume = clamped.toDouble() }
        }
    }

    actual fun stop() {
        _isPlaying.value = false
        _isBuffering.value = false
        if (!fxReady) return
        Platform.runLater {
            disposeCurrentPlayerOnFx()
        }
    }

    actual fun getCacheSizeBytes(): Long {
        return audioCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    actual fun clearCache(): Long {
        val freed = getCacheSizeBytes()
        audioCacheDir.listFiles()?.forEach { it.deleteRecursively() }
        return freed
    }

    actual fun release() {
        stop()
        proxy.shutdown()
    }

    private fun disposeCurrentPlayerOnFx() {
        mediaPlayer?.let { p ->
            runCatching { p.stop() }
            runCatching { p.dispose() }
        }
        mediaPlayer = null
    }
}

/**
 * Lightweight loopback HTTP Range proxy so JavaFX MediaPlayer receives proper
 * User-Agent/Cookie headers, follows redirects, and supports Range seeking.
 */
private class LocalAudioStreamProxy(
    private val cacheDir: File,
) {
    private data class StreamEntry(
        val videoId: String,
        val remoteUrl: String,
        val headers: Map<String, String>,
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
    ): String {
        val s = server ?: return remoteUrl
        val token = "${tokenCounter.incrementAndGet()}_${videoId.replace(Regex("[^a-zA-Z0-9_-]"), "")}"
        entries[token] = StreamEntry(videoId, remoteUrl, headers)
        return "http://127.0.0.1:${s.address.port}/stream/$token.m4a"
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
            if (cachedFile.isFile && cachedFile.length() > 1024L) {
                serveFromCacheFile(exchange, cachedFile)
                return
            }

            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            val conn = (URL(entry.remoteUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = exchange.requestMethod
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty(
                    "User-Agent",
                    "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14) gzip",
                )
                entry.headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (!rangeHeader.isNullOrBlank()) {
                    setRequestProperty("Range", rangeHeader)
                }
            }

            val status = conn.responseCode
            val contentType = conn.contentType ?: "audio/mp4"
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
                conn.disconnect()
                return
            }

            val respLen = if (contentLength >= 0) contentLength else 0L
            exchange.sendResponseHeaders(status, respLen)

            val canCacheFull = status == 200 && rangeHeader.isNullOrBlank()
            val tempCache = if (canCacheFull) File(cacheDir, "${entry.videoId}.part") else null
            val cacheOut = tempCache?.outputStream()?.buffered()

            conn.inputStream.use { input ->
                exchange.responseBody.use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        cacheOut?.write(buf, 0, read)
                    }
                    output.flush()
                }
            }
            cacheOut?.close()
            if (tempCache != null && tempCache.isFile && tempCache.length() > 1024L) {
                tempCache.renameTo(cachedFile)
            } else {
                tempCache?.delete()
            }
            conn.disconnect()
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
                val buf = ByteArray(16 * 1024)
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
