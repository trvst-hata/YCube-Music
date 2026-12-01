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
import kotlinx.coroutines.isActive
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

internal fun shouldAutoResumeProgress(positionMs: Long, durationMs: Long): Boolean {
    if (positionMs <= 5_000L || durationMs <= 0L) return false
    return positionMs < (durationMs * 0.95).toLong()
}

/**
 * Coordinates the playback queue, InnerTube audio/video stream extraction,
 * SQLDelight playback progress resume, chapters, Shuffle/Repeat rules, Like, and Lyrics.
 */
class PlaybackController(
    private val engine: PlatformAudioEngine,
    private val repository: PlaylistRepository,
    private val scope: CoroutineScope,
    private val onNotify: (String) -> Unit,
    private val onTrackCompletedInPlaylist: suspend (QueueTrack) -> Unit,
    private val onProgressPersisted: (suspend () -> Unit)? = null,
) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val _progress = MutableStateFlow(PlaybackProgressState())
    val progress: StateFlow<PlaybackProgressState> = _progress.asStateFlow()

    private val _sleepTimer = MutableStateFlow(SleepTimerState())
    val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()

    private var activeSession: AuthSession? = null
    private var activeShuffleRules: ShuffleRuleConfig = ShuffleRuleConfig()
    private var playJob: Job? = null
    private var prefetchJob: Job? = null
    private var chaptersJob: Job? = null
    private var progressSaveJob: Job? = null
    private var demoTimerJob: Job? = null
    private var lyricsJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var sleepTimerEndElapsedMs: Long = 0L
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
        engine.onSleepTimerExpired = {
            scope.launch { handleSleepTimerTriggered() }
        }

        scope.launch {
            engine.isPlaying.collect { playing ->
                if (_state.value.streamResolved) {
                    _state.update { it.copy(isPlaying = playing) }
                    if (playing) startPeriodicProgressSaver() else stopPeriodicProgressSaverAndFlush()
                }
            }
        }
        scope.launch {
            engine.isBuffering.collect { buf ->
                _state.update { it.copy(isBuffering = buf) }
            }
        }
        scope.launch {
            engine.positionMs.collect { posMs ->
                if (_state.value.streamResolved) {
                    _progress.update {
                        it.copy(
                            positionMs = posMs,
                            positionSeconds = (posMs / 1000L).toInt(),
                        )
                    }
                }
            }
        }
        scope.launch {
            engine.durationMs.collect { durMs ->
                if (_state.value.streamResolved && durMs > 0L) {
                    _progress.update {
                        it.copy(
                            durationMs = durMs,
                            durationSeconds = (durMs / 1000L).toInt(),
                        )
                    }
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
        startPositionSeconds: Int? = null,
    ) {
        val queueTracks = if (_state.value.smartShuffleEnabled && tracks.size > 1) {
            buildSmartShuffledQueue(tracks, startTrack)
        } else {
            tracks.map { it.toQueueTrack((++seqCounter).toString()) }
        }
        val idx = queueTracks.indexOfFirst { it.localTrackId == startTrack.id && it.videoId == startTrack.videoId }
            .takeIf { it >= 0 } ?: 0
        _state.update { it.copy(queue = queueTracks, currentIndex = idx) }
        playAtIndex(idx, explicitStartMs = startPositionSeconds?.let { it * 1000L })
    }

    fun playSingleTrack(track: QueueTrack, startPositionSeconds: Int? = null) {
        val existingIdx = _state.value.queue.indexOfFirst { it.videoId == track.videoId }
        if (existingIdx >= 0) {
            playAtIndex(existingIdx, explicitStartMs = startPositionSeconds?.let { it * 1000L })
        } else {
            val nextQueue = _state.value.queue + track.copy(queueKey = "single_${++seqCounter}_${track.videoId}")
            val idx = nextQueue.lastIndex
            _state.update { it.copy(queue = nextQueue, currentIndex = idx) }
            playAtIndex(idx, explicitStartMs = startPositionSeconds?.let { it * 1000L })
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

    fun playAtIndex(index: Int, explicitStartMs: Long? = null) {
        persistCurrentProgressAsync()

        val track = _state.value.queue.getOrNull(index) ?: return
        val wantVideo = _state.value.videoMode && !track.isDemoTrack
        playJob?.cancel()
        chaptersJob?.cancel()
        demoTimerJob?.cancel()
        progressSaveJob?.cancel()
        engine.stop()

        val initialPosMs = explicitStartMs ?: 0L
        val initialDurSec = track.durationSeconds.coerceAtLeast(1)
        _progress.value = PlaybackProgressState(
            positionMs = initialPosMs,
            durationMs = initialDurSec * 1000L,
            positionSeconds = (initialPosMs / 1000L).toInt(),
            durationSeconds = initialDurSec,
        )
        _state.update {
            it.copy(
                currentIndex = index,
                isPlaying = false,
                isBuffering = true,
                streamResolved = false,
                chapters = emptyList(),
                lyricsText = null,
                lyricsSource = null,
                statusNote = if (track.isDemoTrack) {
                    "Demo Offline Track"
                } else if (wantVideo) {
                    "Đang lấy luồng Video..."
                } else {
                    "Đang lấy luồng âm thanh..."
                },
            )
        }

        if (track.isDemoTrack) {
            scope.launch {
                val resumeMs = explicitStartMs ?: resolveSavedProgressMs(track.videoId, track.durationSeconds * 1000L)
                _progress.update {
                    it.copy(
                        positionMs = resumeMs,
                        positionSeconds = (resumeMs / 1000L).toInt(),
                    )
                }
                _state.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = true,
                        streamResolved = false,
                        statusNote = "Demo Track (Offline)",
                    )
                }
                startDemoFallbackTimer()
            }
            return
        }

        playJob = scope.launch {
            val result = runCatching { resolvePlaybackInfoCached(track.videoId, wantVideo) }
            result.onSuccess { info ->
                val resolvedUrl = info.streamUrl
                val resolvedDurationSec = if (info.durationSeconds > 0) info.durationSeconds else track.durationSeconds
                val resolvedDurationMs = resolvedDurationSec.coerceAtLeast(1) * 1000L
                val startMs = explicitStartMs ?: resolveSavedProgressMs(track.videoId, resolvedDurationMs)

                val updatedTrack = track.copy(
                    durationSeconds = resolvedDurationSec,
                    thumbnailUrl = info.thumbnailUrl ?: track.thumbnailUrl,
                )
                _progress.update {
                    it.copy(
                        durationSeconds = resolvedDurationSec.coerceAtLeast(1),
                        durationMs = resolvedDurationMs,
                        positionMs = startMs,
                        positionSeconds = (startMs / 1000L).toInt(),
                    )
                }
                _state.update { cur ->
                    val updatedQueue = cur.queue.toMutableList()
                    if (index in updatedQueue.indices) updatedQueue[index] = updatedTrack
                    cur.copy(
                        queue = updatedQueue,
                        chapters = info.chapters,
                    )
                }

                // Load rich macroMarkersListRenderer chapters from `next` in background
                loadChaptersAsync(track.videoId, info.shortDescription)

                if (!resolvedUrl.isNullOrBlank()) {
                    val headers = buildMap {
                        info.streamUserAgent?.takeIf { it.isNotBlank() }?.let { ua ->
                            put("User-Agent", ua)
                        }
                        if (info.requiresAuthHeaders) {
                            activeSession?.let { s ->
                                put("Cookie", s.toCookieHeader())
                            }
                            put("Origin", AuthSession.YTM_ORIGIN)
                            put("Referer", "${AuthSession.YTM_ORIGIN}/")
                        }
                    }
                    _state.update {
                        it.copy(
                            streamResolved = true,
                            isBuffering = true,
                            statusNote = buildString {
                                append(if (info.isVideoStream) "Video Muxed" else "Audio Stream")
                                info.mimeType?.substringBefore(";")?.let { m -> append(" ($m)") }
                                if (explicitStartMs == null && startMs > 5_000L) {
                                    append(" · Tiếp tục @ ${formatTimeMmSs((startMs / 1000L).toInt())}")
                                }
                            },
                        )
                    }
                    engine.playStream(
                        url = resolvedUrl,
                        track = updatedTrack,
                        startPositionMs = startMs,
                        headers = headers,
                        isVideo = info.isVideoStream,
                    )
                    prefetchUpcomingTrack(index)
                } else {
                    _state.update {
                        it.copy(
                            streamResolved = false,
                            isBuffering = false,
                            isPlaying = false,
                            statusNote = "Không lấy được luồng trực tiếp (hãy đăng nhập hoặc thử bài khác).",
                        )
                    }
                    onNotify("Không lấy được luồng cho '${track.title}'.")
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

    fun toggleVideoMode() {
        val cur = _state.value
        val nextVideoMode = !cur.videoMode
        val resumeMs = _progress.value.positionMs
        _state.update { it.copy(videoMode = nextVideoMode) }
        val track = cur.currentTrack ?: return
        if (!track.isDemoTrack && cur.currentIndex >= 0) {
            playAtIndex(cur.currentIndex, explicitStartMs = resumeMs)
        }
    }

    fun ensureAudioOnlyOnBackground() {
        val cur = _state.value
        if (!cur.videoMode) return
        val resumeMs = _progress.value.positionMs
        _state.update { it.copy(videoMode = false) }
        val track = cur.currentTrack ?: return
        if (!track.isDemoTrack && cur.currentIndex >= 0) {
            playAtIndex(cur.currentIndex, explicitStartMs = resumeMs)
        }
    }

    private suspend fun resolveSavedProgressMs(videoId: String, durationMs: Long): Long {
        val saved = runCatching { repository.getPlaybackProgress(videoId) }.getOrNull() ?: return 0L
        val effectiveDur = if (durationMs > 0L) durationMs else saved.durationMs
        return if (shouldAutoResumeProgress(saved.positionMs, effectiveDur)) saved.positionMs else 0L
    }

    private fun loadChaptersAsync(videoId: String, shortDescription: String?) {
        chaptersJob?.cancel()
        chaptersJob = scope.launch {
            val loaded = runCatching {
                repository.fetchChapters(activeSession, videoId, shortDescription)
            }.getOrDefault(emptyList())
            if (loaded.isNotEmpty() && _state.value.currentTrack?.videoId == videoId) {
                _state.update { it.copy(chapters = loaded) }
            }
        }
    }

    private suspend fun resolvePlaybackInfoCached(videoId: String, videoMode: Boolean): PlaybackInfo {
        val cacheKey = "$videoId:$videoMode"
        streamCache[cacheKey]?.let { cached ->
            if (cached.isValid()) return cached.info
            streamCache.remove(cacheKey)
        }

        val existing = inFlightFetches[cacheKey]
        if (existing != null) {
            return existing.await()
        }

        val deferred = scope.async {
            repository.fetchPlaybackInfo(
                session = activeSession,
                videoId = videoId,
                preferMp4Audio = preferMp4AudioForPlatform,
                videoMode = videoMode,
            )
        }
        inFlightFetches[cacheKey] = deferred
        return try {
            val info = deferred.await()
            if (!info.streamUrl.isNullOrBlank()) {
                if (streamCache.size > 120) {
                    val oldest = streamCache.keys.firstOrNull()
                    if (oldest != null) streamCache.remove(oldest)
                }
                streamCache[cacheKey] = CachedStreamEntry(
                    info = info,
                    expiresAtSeconds = extractStreamExpirySeconds(info.streamUrl),
                )
            }
            info
        } finally {
            inFlightFetches.remove(cacheKey)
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
        val wantVideo = cur.videoMode
        if (streamCache["${nextTrack.videoId}:$wantVideo"]?.isValid() == true) return

        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            delay(350L)
            runCatching { resolvePlaybackInfoCached(nextTrack.videoId, wantVideo) }
        }
    }

    fun togglePlayPause() {
        val cur = _state.value
        val track = cur.currentTrack ?: return
        if (!cur.streamResolved) {
            if (track.isDemoTrack) {
                val nextPlaying = !cur.isPlaying
                _state.update { it.copy(isPlaying = nextPlaying) }
                if (nextPlaying) {
                    startDemoFallbackTimer()
                    startPeriodicProgressSaver()
                } else {
                    demoTimerJob?.cancel()
                    stopPeriodicProgressSaverAndFlush()
                }
            } else {
                playAtIndex(cur.currentIndex, explicitStartMs = _progress.value.positionMs)
            }
            return
        }

        if (cur.isPlaying) {
            engine.pause()
            _state.update { it.copy(isPlaying = false) }
            stopPeriodicProgressSaverAndFlush()
        } else {
            engine.resume()
            _state.update { it.copy(isPlaying = true) }
            startPeriodicProgressSaver()
        }
    }

    fun seekTo(seconds: Int) = seekToMs(seconds.coerceAtLeast(0) * 1000L)

    fun seekToMs(positionMs: Long) {
        val maxMs = _progress.value.durationMs.coerceAtLeast(1000L)
        val clamped = positionMs.coerceIn(0L, maxMs)
        _progress.update {
            it.copy(
                positionMs = clamped,
                positionSeconds = (clamped / 1000L).toInt(),
            )
        }
        if (_state.value.streamResolved) {
            engine.seekToMs(clamped)
        }
        persistCurrentProgressAsync()
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        engine.setVolume(clamped)
        _state.update { it.copy(volume = clamped) }
    }

    fun next() {
        persistCurrentProgressAsync()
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
            progressSaveJob?.cancel()
            _progress.update { it.copy(positionSeconds = 0, positionMs = 0L) }
            _state.update { it.copy(isPlaying = false) }
        }
    }

    fun previous() {
        persistCurrentProgressAsync()
        val cur = _state.value
        if (cur.queue.isEmpty()) return
        if (_progress.value.positionSeconds > 4) {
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
            persistCurrentProgressAsync()
            engine.stop()
            demoTimerJob?.cancel()
            progressSaveJob?.cancel()
            _progress.value = PlaybackProgressState()
            _state.update {
                it.copy(queue = emptyList(), currentIndex = -1, isPlaying = false)
            }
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

    fun startSleepTimerMinutes(minutes: Int) {
        startSleepTimerMs(minutes.coerceAtLeast(1) * 60_000L)
    }

    fun startSleepTimerMs(durationMs: Long) {
        val safeMs = durationMs.coerceAtLeast(1_000L)
        sleepTimerJob?.cancel()
        sleepTimerEndElapsedMs = currentElapsedRealtimeMs() + safeMs
        _sleepTimer.value = SleepTimerState(
            mode = SleepTimerMode.DURATION,
            totalDurationMs = safeMs,
            remainingMs = safeMs,
        )
        engine.scheduleSleepTimer(safeMs)

        sleepTimerJob = scope.launch {
            while (isActive && _sleepTimer.value.mode == SleepTimerMode.DURATION) {
                val remaining = (sleepTimerEndElapsedMs - currentElapsedRealtimeMs()).coerceAtLeast(0L)
                if (remaining <= 0L) {
                    handleSleepTimerTriggered()
                    break
                }
                _sleepTimer.update { cur ->
                    if (cur.mode == SleepTimerMode.DURATION) cur.copy(remainingMs = remaining) else cur
                }
                delay(minOf(500L, remaining))
            }
        }
        onNotify("Đã bật hẹn giờ ngủ: ${formatSleepTimerDuration(safeMs)}.")
    }

    fun startSleepAfterCurrentTrack() {
        if (_state.value.currentTrack == null) {
            onNotify("Chưa có bài hát nào đang phát.")
            return
        }
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepTimerEndElapsedMs = 0L
        engine.setSleepAfterCurrentTrack(true)
        _sleepTimer.value = SleepTimerState(mode = SleepTimerMode.END_OF_TRACK)
        onNotify("Sẽ tự tạm dừng khi hết bài hiện tại.")
    }

    fun cancelSleepTimer(silent: Boolean = false) {
        val wasActive = _sleepTimer.value.isActive
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepTimerEndElapsedMs = 0L
        engine.cancelSleepTimer()
        _sleepTimer.value = SleepTimerState()
        if (wasActive && !silent) {
            onNotify("Đã hủy hẹn giờ ngủ.")
        }
    }

    private fun handleSleepTimerTriggered() {
        if (!_sleepTimer.value.isActive) return
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepTimerEndElapsedMs = 0L
        engine.cancelSleepTimer()
        _sleepTimer.value = SleepTimerState()
        pauseFromSleepTimer()
        onNotify("Hẹn giờ ngủ đã kết thúc — đã tạm dừng phát.")
    }

    private fun pauseFromSleepTimer() {
        demoTimerJob?.cancel()
        val cur = _state.value
        if (cur.streamResolved) {
            engine.pause()
        }
        _state.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                statusNote = "Hẹn giờ ngủ: Đã tạm dừng",
            )
        }
        stopPeriodicProgressSaverAndFlush()
    }

    fun getAudioCacheSizeBytes(): Long = engine.getCacheSizeBytes()
    fun clearAudioCache(): Long = engine.clearCache()

    fun release() {
        persistCurrentProgressAsync()
        playJob?.cancel()
        prefetchJob?.cancel()
        chaptersJob?.cancel()
        progressSaveJob?.cancel()
        demoTimerJob?.cancel()
        lyricsJob?.cancel()
        sleepTimerJob?.cancel()
        engine.release()
    }

    private fun startPeriodicProgressSaver() {
        progressSaveJob?.cancel()
        progressSaveJob = scope.launch {
            while (isActive && _state.value.isPlaying) {
                delay(5_000L)
                saveProgressSnapshot()
            }
        }
    }

    private fun stopPeriodicProgressSaverAndFlush() {
        progressSaveJob?.cancel()
        persistCurrentProgressAsync()
    }

    private fun persistCurrentProgressAsync() {
        val snapshot = _state.value
        val prog = _progress.value
        val track = snapshot.currentTrack ?: return
        val posMs = prog.positionMs
        val durMs = prog.durationMs
        if (posMs <= 0L) return
        scope.launch {
            runCatching {
                repository.upsertPlaybackProgress(track.videoId, posMs, durMs)
                onProgressPersisted?.invoke()
            }
        }
    }

    private suspend fun saveProgressSnapshot() {
        val snapshot = _state.value
        val prog = _progress.value
        val track = snapshot.currentTrack ?: return
        if (!snapshot.isPlaying || prog.positionMs <= 0L) return
        runCatching {
            repository.upsertPlaybackProgress(track.videoId, prog.positionMs, prog.durationMs)
            onProgressPersisted?.invoke()
        }
    }

    private suspend fun handleTrackEnded() {
        val cur = _state.value
        val prog = _progress.value
        val finished = cur.currentTrack ?: return
        runCatching {
            repository.upsertPlaybackProgress(finished.videoId, prog.durationMs, prog.durationMs)
            onProgressPersisted?.invoke()
        }
        if (finished.localTrackId >= 0) {
            runCatching { onTrackCompletedInPlaylist(finished) }
        }
        if (_sleepTimer.value.mode == SleepTimerMode.END_OF_TRACK) {
            handleSleepTimerTriggered()
            return
        }
        if (cur.repeatMode == RepeatMode.ONE) {
            playAtIndex(cur.currentIndex, explicitStartMs = 0L)
        } else {
            next()
        }
    }

    private fun startDemoFallbackTimer() {
        demoTimerJob?.cancel()
        demoTimerJob = scope.launch {
            while (_state.value.isPlaying && !_state.value.streamResolved) {
                delay(1000L)
                val curProg = _progress.value
                val maxSec = curProg.durationSeconds.coerceAtLeast(1)
                val nextSec = curProg.positionSeconds + 1
                if (nextSec < maxSec) {
                    _progress.update {
                        it.copy(
                            positionSeconds = nextSec,
                            positionMs = nextSec * 1000L,
                        )
                    }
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

    private fun formatTimeMmSs(totalSeconds: Int): String {
        val safe = totalSeconds.coerceAtLeast(0)
        val mins = safe / 60
        val secs = safe % 60
        return "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
    }

    private fun formatSleepTimerDuration(durationMs: Long): String {
        val totalSec = ((durationMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        return if (totalSec >= 60 && totalSec % 60 == 0) {
            "${totalSec / 60} phút"
        } else {
            formatTimeMmSs(totalSec)
        }
    }
}
