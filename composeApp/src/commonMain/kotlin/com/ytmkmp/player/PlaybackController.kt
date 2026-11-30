package com.ytmkmp.player

import com.ytmkmp.api.PlaybackInfo
import com.ytmkmp.api.StreamCipherResolver
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.auth.currentUnixSeconds
import com.ytmkmp.data.PlaylistRepository
import com.ytmkmp.db.TrackEntity
import com.ytmkmp.shuffle.ShuffleEngine
import com.ytmkmp.shuffle.ShuffleRuleConfig
import com.ytmkmp.shuffle.ShuffleTrackCandidate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class CachedStreamEntry(
    val info: PlaybackInfo,
    val expiresAtSeconds: Long,
) {
    fun isValid(nowSeconds: Long = currentUnixSeconds()): Boolean =
        !info.streamUrl.isNullOrBlank() && nowSeconds + 300L < expiresAtSeconds
}

internal fun extractStreamExpirySeconds(streamUrl: String?, fallbackNowSeconds: Long = currentUnixSeconds()): Long {
    if (streamUrl.isNullOrBlank()) return fallbackNowSeconds + 3600L
    val query = streamUrl.substringAfter('?', "")
    val exp = StreamCipherResolver.parseQueryParams(query)["expire"]?.toLongOrNull()
    return exp ?: (fallbackNowSeconds + 3600L)
}

/**
 * Coordinates the playback queue, InnerTube audio stream extraction,
 * Shuffle/Repeat rules, Like status, Lyrics fetching, and platform audio engine.
 */
class PlaybackController(
    private val engine: PlatformAudioEngine,
    private val repository: PlaylistRepository,
    private val scope: CoroutineScope,
    private val onNotify: (String) -> Unit,
    private val onTrackCompletedInPlaylist: suspend (QueueTrack) -> Unit,
) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var activeSession: AuthSession? = null
    private var activeShuffleRules: ShuffleRuleConfig = ShuffleRuleConfig()
    private var playJob: Job? = null
    private var prefetchJob: Job? = null
    private var demoTimerJob: Job? = null
    private var lyricsJob: Job? = null
    private var seqCounter = 0L

    private val streamCache = LinkedHashMap<String, CachedStreamEntry>(64, 0.75f, true)
    private val inFlightFetches = mutableMapOf<String, Deferred<PlaybackInfo>>()

    init {
        engine.onTrackEnded = {
            scope.launch { handleTrackEnded() }
        }
        engine.onMediaNextRequested = {
            next()
        }
        engine.onMediaPreviousRequested = {
            previous()
        }

        scope.launch {
            engine.isPlaying.collect { playing ->
                if (_state.value.streamResolved) {
                    _state.update { it.copy(isPlaying = playing) }
                }
            }
        }
        scope.launch {
            engine.isBuffering.collect { buf ->
                _state.update { it.copy(isBuffering = buf) }
            }
        }
        scope.launch {
            engine.positionSeconds.collect { pos ->
                if (_state.value.streamResolved) {
                    _state.update { it.copy(positionSeconds = pos) }
                }
            }
        }
        scope.launch {
            engine.durationSeconds.collect { dur ->
                if (_state.value.streamResolved && dur > 0) {
                    _state.update { it.copy(durationSeconds = dur) }
                }
            }
        }
        scope.launch {
            engine.volume.collect { vol ->
                _state.update { it.copy(volume = vol) }
            }
        }
        scope.launch {
            engine.lastError.collect { err ->
                if (!err.isNullOrBlank()) {
                    _state.update { it.copy(statusNote = err) }
                }
            }
        }
    }

    fun updateSession(session: AuthSession?) {
        if (activeSession?.toCookieHeader() != session?.toCookieHeader()) {
            streamCache.clear()
        }
        activeSession = session
    }

    fun updateShuffleRules(rules: ShuffleRuleConfig) {
        activeShuffleRules = rules
    }

    fun playFromPlaylist(
        tracks: List<TrackEntity>,
        startTrack: TrackEntity,
        startPositionSeconds: Int = 0,
    ) {
        val queueTracks = if (_state.value.smartShuffleEnabled && tracks.size > 1) {
            buildSmartShuffledQueue(tracks, startTrack)
        } else {
            tracks.map { it.toQueueTrack((++seqCounter).toString()) }
        }
        val idx = queueTracks.indexOfFirst { it.localTrackId == startTrack.id && it.videoId == startTrack.videoId }
            .takeIf { it >= 0 } ?: 0
        _state.update { it.copy(queue = queueTracks, currentIndex = idx) }
        playAtIndex(idx, startPositionSeconds)
    }

    fun playSingleTrack(track: QueueTrack, startPositionSeconds: Int = 0) {
        val existingIdx = _state.value.queue.indexOfFirst { it.videoId == track.videoId }
        if (existingIdx >= 0) {
            playAtIndex(existingIdx, startPositionSeconds)
        } else {
            val nextQueue = _state.value.queue + track.copy(queueKey = "single_${++seqCounter}_${track.videoId}")
            val idx = nextQueue.lastIndex
            _state.update { it.copy(queue = nextQueue, currentIndex = idx) }
            playAtIndex(idx, startPositionSeconds)
        }
    }

    fun enqueueTrack(track: QueueTrack) {
        val item = track.copy(queueKey = "q_${++seqCounter}_${track.videoId}")
        _state.update { cur ->
            if (cur.queue.isEmpty()) {
                cur.copy(queue = listOf(item))
            } else {
                cur.copy(queue = cur.queue + item)
            }
        }
        if (_state.value.currentIndex < 0 && _state.value.queue.isNotEmpty()) {
            playAtIndex(0)
        } else {
            onNotify("Đã thêm '${track.title}' vào hàng đợi.")
        }
    }

    fun playAtIndex(index: Int, startPositionSeconds: Int = 0) {
        val track = _state.value.queue.getOrNull(index) ?: return
        playJob?.cancel()
        demoTimerJob?.cancel()
        engine.stop()

        _state.update {
            it.copy(
                currentIndex = index,
                positionSeconds = startPositionSeconds,
                durationSeconds = track.durationSeconds.coerceAtLeast(1),
                isPlaying = false,
                isBuffering = true,
                streamResolved = false,
                lyricsText = null,
                lyricsSource = null,
                statusNote = if (track.isDemoTrack) "Demo Offline Track" else "Đang lấy luồng âm thanh...",
            )
        }

        if (track.isDemoTrack) {
            _state.update {
                it.copy(
                    isBuffering = false,
                    isPlaying = true,
                    streamResolved = false,
                    statusNote = "Demo Track (Offline)",
                )
            }
            startDemoFallbackTimer()
            return
        }

        playJob = scope.launch {
            val result = runCatching { resolvePlaybackInfoCached(track.videoId) }
            result.onSuccess { info ->
                val resolvedUrl = info.streamUrl
                val updatedTrack = track.copy(
                    durationSeconds = if (info.durationSeconds > 0) info.durationSeconds else track.durationSeconds,
                    thumbnailUrl = info.thumbnailUrl ?: track.thumbnailUrl,
                )
                _state.update { cur ->
                    val updatedQueue = cur.queue.toMutableList()
                    if (index in updatedQueue.indices) updatedQueue[index] = updatedTrack
                    cur.copy(
                        queue = updatedQueue,
                        durationSeconds = updatedTrack.durationSeconds.coerceAtLeast(1),
                    )
                }

                if (!resolvedUrl.isNullOrBlank()) {
                    val headers = buildMap {
                        activeSession?.let { s ->
                            put("Cookie", s.toCookieHeader())
                        }
                        put("Origin", AuthSession.YTM_ORIGIN)
                        put("Referer", "${AuthSession.YTM_ORIGIN}/")
                    }
                    _state.update {
                        it.copy(
                            streamResolved = true,
                            isBuffering = true,
                            statusNote = info.mimeType?.substringBefore(";") ?: "Audio Stream",
                        )
                    }
                    engine.playStream(
                        url = resolvedUrl,
                        track = updatedTrack,
                        startPositionSeconds = startPositionSeconds,
                        headers = headers,
                    )
                    prefetchUpcomingTrack(index)
                } else {
                    _state.update {
                        it.copy(
                            streamResolved = false,
                            isBuffering = false,
                            isPlaying = false,
                            statusNote = "Không lấy được luồng âm thanh trực tiếp (hãy đăng nhập hoặc thử bài khác).",
                        )
                    }
                    onNotify("Không lấy được luồng audio cho '${track.title}'.")
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        streamResolved = false,
                        isBuffering = false,
                        isPlaying = false,
                        statusNote = "Lỗi stream: ${err.message}",
                    )
                }
            }
        }
    }

    private suspend fun resolvePlaybackInfoCached(videoId: String): PlaybackInfo {
        streamCache[videoId]?.let { cached ->
            if (cached.isValid()) return cached.info
            streamCache.remove(videoId)
        }

        val existing = inFlightFetches[videoId]
        if (existing != null) {
            return existing.await()
        }

        val deferred = scope.async {
            repository.fetchPlaybackInfo(
                session = activeSession,
                videoId = videoId,
                preferMp4Audio = preferMp4AudioForPlatform,
            )
        }
        inFlightFetches[videoId] = deferred
        return try {
            val info = deferred.await()
            if (!info.streamUrl.isNullOrBlank()) {
                if (streamCache.size > 120) {
                    val oldest = streamCache.keys.firstOrNull()
                    if (oldest != null) streamCache.remove(oldest)
                }
                streamCache[videoId] = CachedStreamEntry(
                    info = info,
                    expiresAtSeconds = extractStreamExpirySeconds(info.streamUrl),
                )
            }
            info
        } finally {
            inFlightFetches.remove(videoId)
        }
    }

    private fun prefetchUpcomingTrack(currentIndex: Int) {
        val cur = _state.value
        if (cur.queue.size <= 1) return
        val nextIdx = when {
            currentIndex + 1 < cur.queue.size -> currentIndex + 1
            cur.repeatMode == RepeatMode.ALL -> 0
            else -> return
        }
        val nextTrack = cur.queue.getOrNull(nextIdx) ?: return
        if (nextTrack.isDemoTrack) return
        if (streamCache[nextTrack.videoId]?.isValid() == true) return

        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            delay(350L)
            runCatching { resolvePlaybackInfoCached(nextTrack.videoId) }
        }
    }

    fun togglePlayPause() {
        val cur = _state.value
        val track = cur.currentTrack ?: return
        if (!cur.streamResolved) {
            if (track.isDemoTrack) {
                val nextPlaying = !cur.isPlaying
                _state.update { it.copy(isPlaying = nextPlaying) }
                if (nextPlaying) startDemoFallbackTimer() else demoTimerJob?.cancel()
            } else {
                playAtIndex(cur.currentIndex, cur.positionSeconds)
            }
            return
        }

        if (cur.isPlaying) {
            engine.pause()
            _state.update { it.copy(isPlaying = false) }
        } else {
            engine.resume()
            _state.update { it.copy(isPlaying = true) }
        }
    }

    fun seekTo(seconds: Int) {
        val maxSec = _state.value.durationSeconds.coerceAtLeast(1)
        val clamped = seconds.coerceIn(0, maxSec)
        _state.update { it.copy(positionSeconds = clamped) }
        if (_state.value.streamResolved) {
            engine.seekTo(clamped)
        }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        engine.setVolume(clamped)
        _state.update { it.copy(volume = clamped) }
    }

    fun next() {
        val cur = _state.value
        if (cur.queue.isEmpty()) return
        val nextIdx = when {
            cur.currentIndex + 1 < cur.queue.size -> cur.currentIndex + 1
            cur.repeatMode == RepeatMode.ALL -> 0
            else -> -1
        }
        if (nextIdx >= 0) {
            playAtIndex(nextIdx)
        } else {
            engine.stop()
            demoTimerJob?.cancel()
            _state.update { it.copy(isPlaying = false, positionSeconds = 0) }
        }
    }

    fun previous() {
        val cur = _state.value
        if (cur.queue.isEmpty()) return
        if (cur.positionSeconds > 4) {
            seekTo(0)
            return
        }
        val prevIdx = when {
            cur.currentIndex > 0 -> cur.currentIndex - 1
            cur.repeatMode == RepeatMode.ALL -> cur.queue.lastIndex
            else -> 0
        }
        playAtIndex(prevIdx)
    }

    fun cycleRepeatMode() {
        _state.update { cur ->
            val next = when (cur.repeatMode) {
                RepeatMode.OFF -> RepeatMode.ALL
                RepeatMode.ALL -> RepeatMode.ONE
                RepeatMode.ONE -> RepeatMode.OFF
            }
            cur.copy(repeatMode = next)
        }
    }

    fun toggleSmartShuffle() {
        val nextEnabled = !_state.value.smartShuffleEnabled
        _state.update { cur ->
            if (!nextEnabled || cur.queue.size <= 2) {
                cur.copy(smartShuffleEnabled = nextEnabled)
            } else {
                val active = cur.currentTrack
                val rest = cur.queue.filterIndexed { idx, _ -> idx != cur.currentIndex }
                val candidates = rest.mapIndexed { idx, qt ->
                    ShuffleTrackCandidate(
                        id = idx.toLong(),
                        videoId = qt.videoId,
                        setVideoId = qt.setVideoId,
                        artistName = qt.artistName,
                        isPlayedInCycle = qt.isPlayedInCycle,
                        playCount = qt.playCount,
                        position = idx.toLong(),
                    )
                }
                val plan = ShuffleEngine.planShuffle(candidates, emptyList(), activeShuffleRules)
                val reorderedRest = plan.orderedTracks.map { cand -> rest[cand.id.toInt()] }
                val finalQueue = if (active != null) listOf(active) + reorderedRest else reorderedRest
                cur.copy(
                    smartShuffleEnabled = true,
                    queue = finalQueue,
                    currentIndex = if (active != null) 0 else cur.currentIndex,
                )
            }
        }
        onNotify(if (nextEnabled) "Đã bật Trộn bài theo luật cho hàng đợi." else "Đã tắt Trộn bài hàng đợi.")
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        _state.update { cur ->
            val list = cur.queue.toMutableList()
            if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) {
                return@update cur
            }
            val currentKey = cur.currentTrack?.queueKey
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            val newCurrentIndex = currentKey?.let { key -> list.indexOfFirst { it.queueKey == key } } ?: cur.currentIndex
            cur.copy(queue = list, currentIndex = newCurrentIndex)
        }
    }

    fun removeQueueItem(index: Int) {
        val cur = _state.value
        if (index !in cur.queue.indices) return
        val removingCurrent = index == cur.currentIndex
        val list = cur.queue.toMutableList()
        list.removeAt(index)

        if (list.isEmpty()) {
            engine.stop()
            demoTimerJob?.cancel()
            _state.update { it.copy(queue = emptyList(), currentIndex = -1, isPlaying = false, positionSeconds = 0) }
            return
        }

        val newIndex = when {
            index < cur.currentIndex -> cur.currentIndex - 1
            removingCurrent -> index.coerceAtMost(list.lastIndex)
            else -> cur.currentIndex
        }
        _state.update { it.copy(queue = list, currentIndex = newIndex) }
        if (removingCurrent) {
            playAtIndex(newIndex)
        }
    }

    fun toggleLikeCurrentTrack() {
        val track = _state.value.currentTrack ?: return
        val session = activeSession
        if (session == null) {
            onNotify("Vui lòng đăng nhập YouTube Music để Thả tim bài hát.")
            return
        }
        if (track.isDemoTrack) {
            onNotify("Không thể thả tim bài demo offline.")
            return
        }
        val willLike = track.videoId !in _state.value.likedVideoIds
        scope.launch {
            runCatching { repository.setLikeStatus(session, track.videoId, willLike) }
                .onSuccess {
                    _state.update { cur ->
                        val nextLikes = if (willLike) {
                            cur.likedVideoIds + track.videoId
                        } else {
                            cur.likedVideoIds - track.videoId
                        }
                        cur.copy(likedVideoIds = nextLikes)
                    }
                    onNotify(if (willLike) "Đã Thả tim '${track.title}' lên YouTube Music." else "Đã bỏ Thả tim '${track.title}'.")
                }
                .onFailure { err ->
                    onNotify("Lỗi cập nhật Like: ${err.message}")
                }
        }
    }

    fun loadLyricsForCurrentTrack(force: Boolean = false) {
        val track = _state.value.currentTrack ?: return
        if (!force && (_state.value.lyricsText != null || _state.value.loadingLyrics)) return
        if (track.isDemoTrack) {
            _state.update { it.copy(lyricsText = null, lyricsSource = "Bài demo không có lời bài hát.") }
            return
        }
        lyricsJob?.cancel()
        lyricsJob = scope.launch {
            _state.update { it.copy(loadingLyrics = true, lyricsText = null, lyricsSource = null) }
            runCatching { repository.fetchLyrics(activeSession, track.videoId) }
                .onSuccess { res ->
                    _state.update {
                        it.copy(
                            loadingLyrics = false,
                            lyricsText = res.lyrics,
                            lyricsSource = res.source ?: if (res.lyrics == null) "Bài hát này chưa có lời bài hát trên YouTube Music." else null,
                        )
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(
                            loadingLyrics = false,
                            lyricsText = null,
                            lyricsSource = "Không tải được lời bài hát: ${err.message}",
                        )
                    }
                }
        }
    }

    fun getAudioCacheSizeBytes(): Long = engine.getCacheSizeBytes()
    fun clearAudioCache(): Long = engine.clearCache()

    fun release() {
        playJob?.cancel()
        prefetchJob?.cancel()
        demoTimerJob?.cancel()
        lyricsJob?.cancel()
        engine.release()
    }

    private suspend fun handleTrackEnded() {
        val cur = _state.value
        val finished = cur.currentTrack ?: return
        if (finished.localTrackId >= 0) {
            runCatching { onTrackCompletedInPlaylist(finished) }
        }
        if (cur.repeatMode == RepeatMode.ONE) {
            playAtIndex(cur.currentIndex, 0)
        } else {
            next()
        }
    }

    private fun startDemoFallbackTimer() {
        demoTimerJob?.cancel()
        demoTimerJob = scope.launch {
            while (_state.value.isPlaying && !_state.value.streamResolved) {
                delay(1000L)
                val cur = _state.value
                val maxSec = cur.durationSeconds.coerceAtLeast(1)
                if (cur.positionSeconds + 1 < maxSec) {
                    _state.update { it.copy(positionSeconds = cur.positionSeconds + 1) }
                } else {
                    handleTrackEnded()
                    break
                }
            }
        }
    }

    private fun buildSmartShuffledQueue(
        tracks: List<TrackEntity>,
        startTrack: TrackEntity,
    ): List<QueueTrack> {
        val rest = tracks.filter { it.id != startTrack.id }
        val candidates = rest.map {
            ShuffleTrackCandidate(
                id = it.id,
                videoId = it.videoId,
                setVideoId = it.setVideoId,
                artistName = it.artistName,
                isPlayedInCycle = it.isPlayedInCycle != 0L,
                playCount = it.playCount,
                position = it.position,
            )
        }
        val plan = ShuffleEngine.planShuffle(candidates, emptyList(), activeShuffleRules)
        val byId = rest.associateBy { it.id }
        val shuffledRest = plan.orderedTracks.mapNotNull { byId[it.id]?.toQueueTrack((++seqCounter).toString()) }
        return listOf(startTrack.toQueueTrack((++seqCounter).toString())) + shuffledRest
    }
}
