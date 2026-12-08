package com.ytmkmp.player

import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.PlaybackInfo
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.StreamCipherResolver
import com.ytmkmp.api.YouTubeHistoryItem
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.auth.currentUnixMillis
import com.ytmkmp.auth.currentUnixSeconds
import com.ytmkmp.data.MarkPreviousWatchedResult
import com.ytmkmp.data.PlaylistRepository
import com.ytmkmp.data.YouTubePlaylistTrack
import com.ytmkmp.data.findLatestWatchedTrackInPlaylist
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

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
    return (durationMs - positionMs) > WATCHED_END_TOLERANCE_MS
}

data class ResumePositionResult(
    val positionMs: Long,
    val rewoundByMs: Long,
) {
    val didRewind: Boolean get() = rewoundByMs > 0L
}

internal fun computeSmartResumePosition(
    positionMs: Long,
    durationMs: Long,
    lastActivityAtMs: Long,
    nowMs: Long = currentUnixMillis(),
    idleThresholdMs: Long = PlaybackController.SMART_REWIND_IDLE_THRESHOLD_MS,
    rewindMs: Long = PlaybackController.SMART_REWIND_DURATION_MS,
): ResumePositionResult {
    if (!shouldAutoResumeProgress(positionMs, durationMs)) {
        return ResumePositionResult(0L, 0L)
    }
    if (lastActivityAtMs > 0L && (nowMs - lastActivityAtMs) >= idleThresholdMs) {
        val rewound = maxOf(0L, positionMs - rewindMs)
        return ResumePositionResult(
            positionMs = rewound,
            rewoundByMs = (positionMs - rewound).coerceAtLeast(0L),
        )
    }
    return ResumePositionResult(positionMs = positionMs, rewoundByMs = 0L)
}

/**
 * Coordinates the playback queue, InnerTube audio/video stream extraction,
 * per-playlist resume & Cycle state, playback speed, SleepTimerManager,
 * 3-second & synchronous background persistence, cold start restore, chapters, and lyrics.
 */
class PlaybackController(
    private val engine: PlatformAudioEngine,
    private val repository: PlaylistRepository,
    private val scope: CoroutineScope,
    private val onNotify: (String) -> Unit,
    private val onTrackCompletedInPlaylist: suspend (QueueTrack) -> Unit,
    private val onProgressPersisted: (suspend () -> Unit)? = null,
    private val clockMsProvider: () -> Long = { currentUnixMillis() },
    private val streamResolverOverride: (suspend (AuthSession?, String, Boolean) -> PlaybackInfo)? = null,
    private val onTrackPlaybackStabilized: ((QueueTrack) -> Unit)? = null,
    private val upNextResolverOverride: (suspend (AuthSession?, String, String?, Int) -> List<RemoteTrack>)? = null,
) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val _progress = MutableStateFlow(PlaybackProgressState())
    val progress: StateFlow<PlaybackProgressState> = _progress.asStateFlow()

    private val sleepTimerManager = SleepTimerManager(
        scope = scope,
        onSchedulePlatformTimer = { ms -> engine.scheduleSleepTimer(ms) },
        onSetPlatformEndOfTrack = { enabled -> engine.setSleepAfterCurrentTrack(enabled) },
        onCancelPlatformTimer = { engine.cancelSleepTimer() },
        onFadeScaleChanged = { scale ->
            sleepFadeScale = scale.coerceIn(0f, 1f)
            applyEffectiveEngineVolume()
        },
        onPausePlayback = { pauseFromSleepTimer() },
        onNotify = onNotify,
    )
    val sleepTimer: StateFlow<SleepTimerState> = sleepTimerManager.state

    private var activeSession: AuthSession? = null
    private var activeShuffleRules: ShuffleRuleConfig = ShuffleRuleConfig()
    private var activeCycleStartedAt: Long = 0L
    private var sleepFadeScale: Float = 1.0f
    private var loadTrackJob: Job? = null
    private var upNextJob: Job? = null
    private var prefetchJob: Job? = null
    private var chaptersJob: Job? = null
    private var progressSaveJob: Job? = null
    private var demoTimerJob: Job? = null
    private var lyricsJob: Job? = null
    private var bufferingWatchdogJob: Job? = null
    private var seqCounter = 0L
    private var lastPauseTimestampMs: Long = 0L
    private var currentPlayGeneration: Long = 0L
    private var handledEndedGeneration: Long = -1L
    private var streamRecoveryRetries: Int = 0
    private var streamNeedsRecovery: Boolean = false
    private var activeTrackingVideoId: String? = null
    private var activePlaybackCpn: String? = null
    private var activePlaybackTrackingUrl: String? = null
    private var activeWatchtimeTrackingUrl: String? = null
    private var activeTrackingUserAgent: String? = null
    private var playbackStartReported: Boolean = false
    private var lastReportedWatchtimeSec: Int = 0
    private var optimisticHistoryPushedVideoId: String? = null
    private var activePlayStartedClockMs: Long = 0L

    private val streamCache = LinkedHashMap<String, CachedStreamEntry>(64, 0.75f, true)
    private val inFlightFetches = mutableMapOf<String, Deferred<PlaybackInfo>>()
    private val previousTracksStack = ArrayDeque<QueueTrack>()
    private val sessionJson = Json { ignoreUnknownKeys = true }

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
            scope.launch { sleepTimerManager.handlePlatformTimerExpired() }
        }
        engine.onStreamPlaybackFailed = { reason ->
            scope.launch { handleStreamPlaybackFailed(reason) }
        }
        engine.onPlayRequestedWhenIdle = {
            scope.launch { recoverOrResumeFromIdle() }
        }
        engine.onServiceStartedRestoreQueue = {
            scope.launch { restoreQueueFromSqliteForService() }
        }

        scope.launch {
            engine.isPlaying.collect { playing ->
                if (_state.value.streamResolved) {
                    val wasPlaying = _state.value.isPlaying
                    _state.update { cur ->
                        val nextNote = if (playing && cur.statusNote?.startsWith("Đang lấy luồng") == true) {
                            "Đang phát đồng bộ"
                        } else {
                            cur.statusNote
                        }
                        cur.copy(
                            isPlaying = playing,
                            isBuffering = if (playing) false else cur.isBuffering,
                            isLoadingStream = if (playing) false else cur.isLoadingStream,
                            statusNote = nextNote,
                        )
                    }
                    if (playing) {
                        lastPauseTimestampMs = 0L
                        streamRecoveryRetries = 0
                        streamNeedsRecovery = false
                        startPeriodicProgressSaver()
                    } else {
                        if (wasPlaying) {
                            lastPauseTimestampMs = clockMsProvider()
                        }
                        stopPeriodicProgressSaverAndFlush()
                    }
                }
            }
        }
        scope.launch {
            engine.liveSnapshot.collect { snapshot ->
                syncFromEngineSnapshot(snapshot)
            }
        }
        scope.launch {
            engine.isBuffering.collect { buf ->
                _state.update { it.copy(isBuffering = buf) }
                if (!buf || !_state.value.streamResolved || _state.value.isPlaying) {
                    bufferingWatchdogJob?.cancel()
                } else {
                    val track = _state.value.currentTrack
                    if (track != null && !track.isDemoTrack && !engine.usesWebViewPlayer) {
                        val gen = currentPlayGeneration
                        val startPosMs = engine.getCurrentPositionMs().coerceAtLeast(0L)
                        bufferingWatchdogJob?.cancel()
                        bufferingWatchdogJob = scope.launch {
                            delay(STUCK_BUFFERING_RETRY_MS)
                            val cur = _state.value
                            if (gen == currentPlayGeneration &&
                                cur.isBuffering &&
                                !cur.isPlaying &&
                                cur.streamResolved &&
                                cur.currentTrack?.videoId == track.videoId &&
                                engine.getCurrentPositionMs().coerceAtLeast(0L) == startPosMs
                            ) {
                                handleStreamPlaybackFailed("Buffering kẹt > 3.5s")
                            }
                        }
                    }
                }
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
                    if (_state.value.isPlaying) {
                        maybeReportYouTubeTracking(posMs)
                        maybePushOptimisticRealtimeHistory(posMs)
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
            engine.lastError.collect { err ->
                if (!err.isNullOrBlank()) {
                    _state.update { it.copy(statusNote = err) }
                    val st = _state.value
                    runCatching {
                        repository.logPlaybackEvent(
                            eventType = "STREAM_ERROR",
                            playlistId = st.activePlaylistId,
                            videoId = st.currentTrack?.videoId,
                            positionMs = _progress.value.positionMs,
                            detail = err,
                        )
                    }
                }
            }
        }
    }

    private fun applyEffectiveEngineVolume() {
        val st = _state.value
        val effective = (st.volume * st.preGainVolume * sleepFadeScale).coerceIn(0f, 1f)
        engine.setVolume(effective)
    }

    fun updateSession(session: AuthSession?) {
        if (activeSession?.toCookieHeader() != session?.toCookieHeader()) {
            streamCache.clear()
        }
        activeSession = session
        engine.updateSession(session)
    }

    fun updateShuffleRules(rules: ShuffleRuleConfig) {
        activeShuffleRules = rules
    }

    suspend fun restoreSavedAudioSettings() {
        val saved = runCatching { repository.getAppPlaybackSession() }.getOrNull() ?: return
        val savedSpeed = saved.playbackSpeed.toFloat().coerceIn(0.5f, 2.0f)
        val savedPreGain = saved.preGainVolume.toFloat().coerceIn(PRE_GAIN_MIN, PRE_GAIN_MAX)
        val savedRepeat = runCatching { RepeatMode.valueOf(saved.repeatMode) }.getOrDefault(RepeatMode.OFF)
        val savedQuality = PlaybackQuality.fromKey(saved.videoQuality)
        engine.setPlaybackSpeed(savedSpeed)
        engine.setPlaybackQuality(savedQuality)
        _state.update {
            it.copy(
                playbackSpeed = savedSpeed,
                preGainVolume = savedPreGain,
                repeatMode = savedRepeat,
                playbackQuality = savedQuality,
            )
        }
        applyEffectiveEngineVolume()
    }

    /**
     * Restores the last active queue, track, Cycle state, playback speed, and position
     * from SQLite on Cold Start in PAUSED state (never auto-plays unexpectedly).
     * Falls back seamlessly to the latest [PlaylistResumeState] or [PlaybackHistory] if
     * [AppPlaybackSession] is absent.
     */
    suspend fun restoreQueueFromSqliteForService(): Boolean {
        if (_state.value.queue.isNotEmpty()) return false
        return restoreColdStartSession()
    }

    suspend fun restoreColdStartSession(): Boolean {
        val saved = runCatching { repository.getAppPlaybackSession() }.getOrNull()
        val savedSpeed = saved?.playbackSpeed?.toFloat()?.coerceIn(0.5f, 2.0f) ?: 1.0f
        val savedPreGain = saved?.preGainVolume?.toFloat()?.coerceIn(PRE_GAIN_MIN, PRE_GAIN_MAX) ?: 1.0f
        val savedRepeat = saved?.repeatMode?.let {
            runCatching { RepeatMode.valueOf(it) }.getOrDefault(RepeatMode.OFF)
        } ?: RepeatMode.OFF
        val savedQuality = PlaybackQuality.fromKey(saved?.videoQuality)

        engine.setPlaybackSpeed(savedSpeed)
        engine.setPlaybackQuality(savedQuality)
        _state.update {
            it.copy(
                playbackSpeed = savedSpeed,
                preGainVolume = savedPreGain,
                repeatMode = savedRepeat,
                playbackQuality = savedQuality,
            )
        }
        applyEffectiveEngineVolume()

        // If background Service / ExoPlayer already holds an active track, sync directly from it
        // instead of overwriting live state with SQLite Cold Start Restore.
        engine.refreshPlaybackState()
        val liveActive = engine.liveSnapshot.value
        if (liveActive != null && !liveActive.mediaId.isNullOrBlank() && liveActive.durationMs > 0L) {
            if (_state.value.queue.isEmpty() && saved != null) {
                val restoredQueue = runCatching {
                    sessionJson.decodeFromString<List<QueueTrack>>(saved.queueJson)
                }.getOrDefault(emptyList())
                if (restoredQueue.any { it.videoId == liveActive.mediaId }) {
                    activeCycleStartedAt = saved.cycleStartedAt
                    _state.update {
                        it.copy(
                            queue = restoredQueue,
                            activePlaylistId = saved.playlistId,
                            activeCycle = saved.currentCycle.toInt().coerceAtLeast(1),
                            activeCompletedCycles = saved.completedCycles.toInt().coerceAtLeast(0),
                        )
                    }
                }
            }
            syncFromEngineSnapshot(liveActive)
            return false
        }

        if (_state.value.queue.isNotEmpty()) {
            syncFromEngineSnapshot(engine.liveSnapshot.value)
            return false
        }

        val savedQueue = saved?.takeIf { it.videoId.isNotBlank() }?.let { session ->
            runCatching {
                sessionJson.decodeFromString<List<QueueTrack>>(session.queueJson)
            }.getOrDefault(emptyList())
        }.orEmpty()

        if (saved != null && saved.videoId.isNotBlank() && savedQueue.isNotEmpty()) {
            val idx = savedQueue.indexOfFirst { it.videoId == saved.videoId }
                .takeIf { it >= 0 }
                ?: saved.trackIndex.toInt().coerceIn(0, savedQueue.lastIndex)
            val track = savedQueue[idx]
            val playlistResume = saved.playlistId?.let { pid ->
                runCatching { repository.getPlaylistResume(pid) }.getOrNull()
            }
            val usePlaylistResume = playlistResume != null &&
                playlistResume.videoId == track.videoId &&
                playlistResume.updatedAt > saved.updatedAt
            val durMs = (if (usePlaylistResume) playlistResume!!.durationMs else saved.durationMs)
                .takeIf { it > 0L }
                ?: (track.durationSeconds.coerceAtLeast(1) * 1000L)
            val rawPosMs = (if (usePlaylistResume) playlistResume!!.positionMs else saved.positionMs)
                .coerceIn(0L, durMs)
            val activityAt = if (usePlaylistResume) playlistResume!!.updatedAt else saved.updatedAt
            val smart = computeSmartResumePosition(
                positionMs = rawPosMs,
                durationMs = durMs,
                lastActivityAtMs = activityAt,
                nowMs = clockMsProvider(),
            )
            val posMs = if (shouldAutoResumeProgress(rawPosMs, durMs)) smart.positionMs else rawPosMs
            val cycle = maxOf(
                saved.currentCycle.toInt().coerceAtLeast(1),
                playlistResume?.currentCycle?.toInt() ?: 1,
            )
            val completedCycles = maxOf(
                saved.completedCycles.toInt().coerceAtLeast(0),
                playlistResume?.completedCycles?.toInt() ?: 0,
            )
            val startedAt = playlistResume?.cycleStartedAt?.takeIf { it > 0L } ?: saved.cycleStartedAt
            return applyColdStartRestore(
                restoredQueue = savedQueue,
                idx = idx,
                playlistId = saved.playlistId,
                posMs = posMs,
                durMs = durMs,
                cycle = cycle,
                completedCycles = completedCycles,
                cycleStartedAt = startedAt,
                savedSpeed = savedSpeed,
                savedPreGain = savedPreGain,
                savedRepeat = savedRepeat,
                rewoundByMs = if (smart.didRewind) smart.rewoundByMs else 0L,
            )
        }

        // Fallback 1: latest PlaylistResumeState
        val latestResume = runCatching { repository.getLatestPlaylistResume() }.getOrNull()
        if (latestResume != null && latestResume.videoId.isNotBlank()) {
            val plTracks = runCatching { repository.getTracks(latestResume.playlistId) }.getOrDefault(emptyList())
            if (plTracks.isNotEmpty()) {
                val queue = plTracks.map { it.toQueueTrack((++seqCounter).toString()) }
                val idx = queue.indexOfFirst { it.videoId == latestResume.videoId }
                    .takeIf { it >= 0 }
                    ?: latestResume.trackIndex.toInt().coerceIn(0, queue.lastIndex)
                val track = queue[idx]
                val durMs = latestResume.durationMs.takeIf { it > 0L }
                    ?: (track.durationSeconds.coerceAtLeast(1) * 1000L)
                val rawPosMs = latestResume.positionMs.coerceIn(0L, durMs)
                val smart = computeSmartResumePosition(
                    positionMs = rawPosMs,
                    durationMs = durMs,
                    lastActivityAtMs = latestResume.updatedAt,
                    nowMs = clockMsProvider(),
                )
                val posMs = if (shouldAutoResumeProgress(rawPosMs, durMs)) smart.positionMs else rawPosMs
                return applyColdStartRestore(
                    restoredQueue = queue,
                    idx = idx,
                    playlistId = latestResume.playlistId,
                    posMs = posMs,
                    durMs = durMs,
                    cycle = latestResume.currentCycle.toInt().coerceAtLeast(1),
                    completedCycles = latestResume.completedCycles.toInt().coerceAtLeast(0),
                    cycleStartedAt = latestResume.cycleStartedAt,
                    savedSpeed = savedSpeed,
                    savedPreGain = savedPreGain,
                    savedRepeat = savedRepeat,
                    rewoundByMs = if (smart.didRewind) smart.rewoundByMs else 0L,
                )
            }
        }

        // Fallback 2: latest PlaybackHistory + PlaybackProgress
        val latestHist = runCatching { repository.getPlaybackHistory(limit = 1L) }.getOrDefault(emptyList()).firstOrNull()
        if (latestHist != null && latestHist.videoId.isNotBlank()) {
            val prog = runCatching { repository.getPlaybackProgress(latestHist.videoId) }.getOrNull()
            val durMs = maxOf(latestHist.durationMs, prog?.durationMs ?: 0L).coerceAtLeast(1_000L)
            val rawPosMs = (prog?.takeIf { it.updatedAt >= latestHist.lastPlayedAt }?.positionMs ?: latestHist.positionMs)
                .coerceIn(0L, durMs)
            val activityAt = maxOf(latestHist.lastPlayedAt, prog?.updatedAt ?: 0L)
            val smart = computeSmartResumePosition(
                positionMs = rawPosMs,
                durationMs = durMs,
                lastActivityAtMs = activityAt,
                nowMs = clockMsProvider(),
            )
            val posMs = if (shouldAutoResumeProgress(rawPosMs, durMs)) smart.positionMs else rawPosMs
            val durSec = (durMs / 1000L).toInt().coerceAtLeast(1)
            val mins = durSec / 60
            val secs = durSec % 60
            val track = QueueTrack(
                queueKey = "cold_${++seqCounter}_${latestHist.videoId}",
                localTrackId = -1L,
                playlistId = "REMOTE",
                videoId = latestHist.videoId,
                setVideoId = null,
                title = latestHist.title,
                artistName = latestHist.artist,
                duration = "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}",
                durationSeconds = durSec,
                thumbnailUrl = latestHist.thumbnailUrl,
            )
            return applyColdStartRestore(
                restoredQueue = listOf(track),
                idx = 0,
                playlistId = null,
                posMs = posMs,
                durMs = durMs,
                cycle = 1,
                completedCycles = 0,
                cycleStartedAt = 0L,
                savedSpeed = savedSpeed,
                savedPreGain = savedPreGain,
                savedRepeat = savedRepeat,
                rewoundByMs = if (smart.didRewind) smart.rewoundByMs else 0L,
            )
        }

        syncFromEngineSnapshot(engine.liveSnapshot.value)
        return false
    }

    private fun applyColdStartRestore(
        restoredQueue: List<QueueTrack>,
        idx: Int,
        playlistId: String?,
        posMs: Long,
        durMs: Long,
        cycle: Int,
        completedCycles: Int,
        cycleStartedAt: Long,
        savedSpeed: Float,
        savedPreGain: Float,
        savedRepeat: RepeatMode,
        rewoundByMs: Long,
    ): Boolean {
        val track = restoredQueue[idx]
        lastPauseTimestampMs = 0L
        activeCycleStartedAt = cycleStartedAt
        _progress.value = PlaybackProgressState(
            positionMs = posMs,
            durationMs = durMs,
            positionSeconds = (posMs / 1000L).toInt(),
            durationSeconds = (durMs / 1000L).toInt().coerceAtLeast(1),
        )
        _state.update {
            it.copy(
                queue = restoredQueue,
                currentIndex = idx,
                isPlaying = false,
                isBuffering = false,
                isLoadingStream = false,
                streamResolved = false,
                activePlaylistId = playlistId,
                activeCycle = cycle,
                activeCompletedCycles = completedCycles,
                playbackSpeed = savedSpeed,
                preGainVolume = savedPreGain,
                repeatMode = savedRepeat,
                statusNote = when {
                    rewoundByMs > 0L ->
                        "Đã khôi phục (tự lùi ${rewoundByMs / 1000L}s) @ ${formatTimeMmSs((posMs / 1000L).toInt())} · Bấm Phát để nghe tiếp"
                    posMs > 0L ->
                        "Đã khôi phục @ ${formatTimeMmSs((posMs / 1000L).toInt())} · Bấm Phát để nghe tiếp"
                    else -> "Đã khôi phục hàng đợi · Bấm Phát để nghe tiếp"
                },
            )
        }
        runCatching {
            repository.logPlaybackEventSync(
                eventType = "COLD_RESTORE",
                playlistId = playlistId,
                videoId = track.videoId,
                positionMs = posMs,
                detail = "cycle=$cycle, speed=$savedSpeed, preGain=$savedPreGain, repeat=${savedRepeat.name}, rewind=$rewoundByMs",
            )
        }
        syncFromEngineSnapshot(engine.liveSnapshot.value)
        return true
    }

    fun reconcileWithEngineState() {
        engine.refreshPlaybackState()
        syncFromEngineSnapshot(engine.liveSnapshot.value)
    }

    fun syncFromEngineSnapshot(snapshot: EngineLiveSnapshot?) {
        if (snapshot == null) return
        val cur = _state.value
        if (snapshot.mediaId.isNullOrBlank()) {
            if (cur.streamResolved || cur.isLoadingStream) {
                demoTimerJob?.cancel()
                progressSaveJob?.cancel()
                streamNeedsRecovery = true
                if (lastPauseTimestampMs <= 0L) {
                    lastPauseTimestampMs = clockMsProvider()
                }
                val bestPosMs = maxOf(snapshot.positionMs, _progress.value.positionMs).coerceAtLeast(0L)
                val bestDurMs = snapshot.durationMs.takeIf { it > 0L } ?: _progress.value.durationMs
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        isLoadingStream = false,
                        streamResolved = false,
                        statusNote = "Tiến trình phát nền đã dừng · Bấm Phát để nghe tiếp",
                    )
                }
                flushSnapshotSync(
                    overridePositionMs = bestPosMs,
                    overrideDurationMs = bestDurMs,
                    reason = "SERVICE_LOST_SYNC",
                )
            }
            return
        }

        val matchingIdx = cur.queue.indexOfFirst { it.videoId == snapshot.mediaId }
        val resolvedQueue = if (matchingIdx >= 0) {
            cur.queue
        } else {
            val durSec = (snapshot.durationMs / 1000L).toInt().coerceAtLeast(1)
            val mins = durSec / 60
            val secs = durSec % 60
            val adopted = QueueTrack(
                queueKey = "svc_${++seqCounter}_${snapshot.mediaId}",
                localTrackId = -1L,
                playlistId = cur.activePlaylistId ?: "REMOTE",
                videoId = snapshot.mediaId,
                setVideoId = null,
                title = snapshot.title?.takeIf { it.isNotBlank() } ?: snapshot.mediaId,
                artistName = snapshot.artistName?.takeIf { it.isNotBlank() } ?: "YCube Music",
                duration = "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}",
                durationSeconds = durSec,
                thumbnailUrl = snapshot.thumbnailUrl,
            )
            cur.queue + adopted
        }
        val targetIdx = if (matchingIdx >= 0) matchingIdx else resolvedQueue.lastIndex
        val durMs = snapshot.durationMs.takeIf { it > 0L } ?: _progress.value.durationMs
        val posMs = snapshot.positionMs.coerceAtLeast(0L)
        val clearLoading = snapshot.isPlaying || snapshot.isReady || !snapshot.isBuffering
        _progress.update {
            it.copy(
                positionMs = posMs,
                durationMs = durMs,
                positionSeconds = (posMs / 1000L).toInt(),
                durationSeconds = if (durMs > 0L) (durMs / 1000L).toInt() else it.durationSeconds,
            )
        }
        _state.update {
            it.copy(
                queue = resolvedQueue,
                currentIndex = targetIdx,
                streamResolved = true,
                isPlaying = snapshot.isPlaying,
                isBuffering = if (snapshot.isPlaying || snapshot.isReady) false else snapshot.isBuffering,
                isLoadingStream = if (clearLoading) false else it.isLoadingStream,
                statusNote = if (snapshot.isPlaying) {
                    "Đang phát đồng bộ"
                } else if (snapshot.isReady) {
                    "Đang tạm dừng"
                } else {
                    it.statusNote ?: "Đang tạm dừng"
                },
            )
        }
        if (snapshot.isPlaying) {
            lastPauseTimestampMs = 0L
            streamRecoveryRetries = 0
            streamNeedsRecovery = false
            startPeriodicProgressSaver()
        } else {
            if (cur.isPlaying || lastPauseTimestampMs <= 0L) {
                lastPauseTimestampMs = clockMsProvider()
            }
            stopPeriodicProgressSaverAndFlush()
        }
    }

    /**
     * Opens or resumes a specific playlist (`playlistId`), restoring its independent
     * `PlaylistResumeState` (track + positionMs + currentCycle + completedCycles) if valid,
     * applying Smart Rewind when resumed after >= 10 minutes idle.
     */
    suspend fun playPlaylistWithResume(
        playlistId: String,
        tracks: List<YouTubePlaylistTrack>,
        forceTrack: YouTubePlaylistTrack? = null,
        explicitStartPositionMs: Long? = null,
        feHistoryOverride: List<YouTubeHistoryItem>? = null,
    ) {
        if (tracks.isEmpty()) return
        val pl = runCatching { repository.getPlaylistById(playlistId) }.getOrNull()
        val resume = runCatching { repository.getPlaylistResume(playlistId) }.getOrNull()

        val cycle = maxOf(pl?.currentCycle?.toInt() ?: 1, resume?.currentCycle?.toInt() ?: 1)
        val completedCycles = maxOf(pl?.completedCycles?.toInt() ?: 0, resume?.completedCycles?.toInt() ?: 0)
        val startedAt = resume?.cycleStartedAt?.takeIf { it > 0L }
            ?: pl?.cycleStartedAt?.takeIf { it > 0L }
            ?: clockMsProvider()

        val feMatch = if (forceTrack == null) {
            val feItems = feHistoryOverride
                ?: runCatching { repository.getOrFetchFeHistory(activeSession, forceRefresh = false) }
                    .getOrDefault(emptyList())
            findLatestWatchedTrackInPlaylist(feItems, tracks)
        } else {
            null
        }

        val hasLocalResumeTarget = forceTrack == null &&
            resume != null &&
            resume.videoId.isNotBlank()

        val targetTrack = when {
            forceTrack != null -> forceTrack
            feMatch != null -> feMatch.first
            hasLocalResumeTarget -> {
                tracks.firstOrNull { it.videoId == resume!!.videoId }
                    ?: tracks.getOrNull(resume!!.trackIndex.toInt())
                    ?: tracks.first()
            }
            else -> tracks.first()
        }

        val targetLocalProgress = if (explicitStartPositionMs == null) {
            runCatching { repository.getPlaybackProgress(targetTrack.videoId) }.getOrNull()
        } else {
            null
        }
        val targetDurationMs = maxOf(
            targetLocalProgress?.durationMs ?: 0L,
            feMatch?.second?.durationMs ?: 0L,
            targetTrack.durationSeconds.coerceAtLeast(0L) * 1000L,
            if (resume?.videoId == targetTrack.videoId) resume.durationMs else 0L,
        )
        val candidatePosMs = when {
            targetLocalProgress != null && targetLocalProgress.positionMs > 0L -> targetLocalProgress.positionMs
            resume?.videoId == targetTrack.videoId && resume.positionMs > 0L -> resume.positionMs
            feMatch != null && feMatch.second.watchedPositionMs > 0L -> feMatch.second.watchedPositionMs
            else -> 0L
        }
        val candidateLastActivityAt = maxOf(
            targetLocalProgress?.updatedAt ?: 0L,
            if (resume?.videoId == targetTrack.videoId) resume.updatedAt else 0L,
        ).takeIf { it > 0L } ?: clockMsProvider()

        val resumePositionValid = explicitStartPositionMs == null &&
            forceTrack == null &&
            shouldAutoResumeProgress(candidatePosMs, targetDurationMs)

        val startMs = when {
            explicitStartPositionMs != null -> explicitStartPositionMs.coerceAtLeast(0L)
            resumePositionValid -> {
                val smart = computeSmartResumePosition(
                    positionMs = candidatePosMs,
                    durationMs = targetDurationMs,
                    lastActivityAtMs = candidateLastActivityAt,
                    nowMs = clockMsProvider(),
                )
                if (smart.didRewind) {
                    val rewindSec = smart.rewoundByMs / 1000L
                    onNotify("Tự lùi ${rewindSec}s để bắt lại mạch truyện")
                    runCatching {
                        repository.logPlaybackEvent(
                            eventType = "SMART_REWIND",
                            playlistId = playlistId,
                            videoId = targetTrack.videoId,
                            positionMs = smart.positionMs,
                            detail = "from=${candidatePosMs}ms rewoundBy=${smart.rewoundByMs}ms",
                        )
                    }
                }
                smart.positionMs
            }
            else -> if (feMatch != null || hasLocalResumeTarget) 0L else null
        }

        activeCycleStartedAt = startedAt
        _state.update {
            it.copy(
                activePlaylistId = playlistId,
                activeCycle = cycle,
                activeCompletedCycles = completedCycles,
            )
        }
        playFromPlaylist(
            tracks = tracks,
            startTrack = targetTrack,
            startPositionMs = startMs,
            playlistIdOverride = playlistId,
            cycle = cycle,
            completedCycles = completedCycles,
            cycleStartedAt = startedAt,
        )
    }

    /**
     * Resolves the latest watched episode from [feHistoryOverride] / YouTube `FEhistory` ∩ [tracks]
     * and stages it in the player in PAUSED state when opening a specific playlist.
     */
    suspend fun preparePlaylistResumePaused(
        playlistId: String,
        tracks: List<YouTubePlaylistTrack>,
        feHistoryOverride: List<YouTubeHistoryItem>? = null,
    ): Boolean {
        if (tracks.isEmpty()) return false
        val pl = runCatching { repository.getPlaylistById(playlistId) }.getOrNull()
        val resume = runCatching { repository.getPlaylistResume(playlistId) }.getOrNull()
        val cycle = maxOf(pl?.currentCycle?.toInt() ?: 1, resume?.currentCycle?.toInt() ?: 1)
        val completedCycles = maxOf(pl?.completedCycles?.toInt() ?: 0, resume?.completedCycles?.toInt() ?: 0)
        val startedAt = resume?.cycleStartedAt?.takeIf { it > 0L }
            ?: pl?.cycleStartedAt?.takeIf { it > 0L }
            ?: clockMsProvider()

        val feItems = feHistoryOverride
            ?: runCatching { repository.getOrFetchFeHistory(activeSession, forceRefresh = false) }
                .getOrDefault(emptyList())
        val feMatch = findLatestWatchedTrackInPlaylist(feItems, tracks)
        val targetTrack = feMatch?.first
            ?: resume?.videoId?.takeIf { it.isNotBlank() }?.let { vid -> tracks.firstOrNull { it.videoId == vid } }
            ?: tracks.first()

        val progress = runCatching { repository.getPlaybackProgress(targetTrack.videoId) }.getOrNull()
        val durMs = maxOf(
            progress?.durationMs ?: 0L,
            feMatch?.second?.durationMs ?: 0L,
            targetTrack.durationSeconds.coerceAtLeast(0L) * 1000L,
            if (resume?.videoId == targetTrack.videoId) resume.durationMs else 0L,
        ).coerceAtLeast(1_000L)
        val rawPos = when {
            progress != null && progress.positionMs > 0L -> progress.positionMs
            resume?.videoId == targetTrack.videoId && resume.positionMs > 0L -> resume.positionMs
            feMatch != null && feMatch.second.watchedPositionMs > 0L -> feMatch.second.watchedPositionMs
            else -> 0L
        }.coerceIn(0L, durMs)
        val posMs = if (shouldAutoResumeProgress(rawPos, durMs)) rawPos else 0L

        val queueTracks = tracks.map { it.toQueueTrack((++seqCounter).toString()) }
        val idx = queueTracks.indexOfFirst { it.videoId == targetTrack.videoId }.takeIf { it >= 0 } ?: 0
        val durSec = (durMs / 1000L).toInt().coerceAtLeast(1)

        activeCycleStartedAt = startedAt
        streamNeedsRecovery = true
        _progress.value = PlaybackProgressState(
            positionSeconds = (posMs / 1000L).toInt(),
            durationSeconds = durSec,
            positionMs = posMs,
            durationMs = durMs,
        )
        _state.update { cur ->
            cur.copy(
                queue = queueTracks,
                currentIndex = idx,
                isPlaying = false,
                isBuffering = false,
                isLoadingStream = false,
                streamResolved = false,
                activePlaylistId = playlistId,
                activeCycle = cycle,
                activeCompletedCycles = completedCycles,
                statusNote = if (posMs > 0L) {
                    "Đã chọn tập gần nhất @ ${formatTimeMmSs((posMs / 1000L).toInt())}"
                } else {
                    "Sẵn sàng phát"
                },
            )
        }
        return true
    }

    /**
     * Loads an already shuffled playlist from trackIndex = 0, positionMs = 0L,
     * persists the head checkpoint immediately, and starts playing from the first track.
     */
    suspend fun playShuffledPlaylistFromStart(
        playlistId: String,
        shuffledTracks: List<YouTubePlaylistTrack>,
    ) {
        if (shuffledTracks.isEmpty()) return
        val pl = runCatching { repository.getPlaylistById(playlistId) }.getOrNull()
        val resume = runCatching { repository.getPlaylistResume(playlistId) }.getOrNull()
        val cycle = maxOf(pl?.currentCycle?.toInt() ?: 1, resume?.currentCycle?.toInt() ?: 1)
        val completedCycles = maxOf(pl?.completedCycles?.toInt() ?: 0, resume?.completedCycles?.toInt() ?: 0)
        val startedAt = resume?.cycleStartedAt?.takeIf { it > 0L }
            ?: pl?.cycleStartedAt?.takeIf { it > 0L }
            ?: clockMsProvider()

        val queueTracks = shuffledTracks.map { it.toQueueTrack((++seqCounter).toString()) }
        val firstDurSec = queueTracks.first().durationSeconds.coerceAtLeast(1)
        activeCycleStartedAt = startedAt
        _progress.value = PlaybackProgressState(
            positionMs = 0L,
            durationMs = firstDurSec * 1000L,
            positionSeconds = 0,
            durationSeconds = firstDurSec,
        )
        _state.update {
            it.copy(
                queue = queueTracks,
                currentIndex = 0,
                activePlaylistId = playlistId,
                activeCycle = cycle,
                activeCompletedCycles = completedCycles,
                smartShuffleEnabled = true,
            )
        }
        flushSnapshotSync(
            overridePositionMs = 0L,
            overrideDurationMs = firstDurSec * 1000L,
            reason = "SHUFFLE_RESET_TO_HEAD",
        )
        playAtIndex(0, explicitStartMs = 0L, flushPrevious = false)
    }

    fun playFromPlaylist(
        tracks: List<YouTubePlaylistTrack>,
        startTrack: YouTubePlaylistTrack,
        startPositionSeconds: Int? = null,
        startPositionMs: Long? = startPositionSeconds?.let { it * 1000L },
        playlistIdOverride: String? = startTrack.playlistId,
        cycle: Int? = null,
        completedCycles: Int? = null,
        cycleStartedAt: Long? = null,
    ) {
        val queueTracks = if (_state.value.smartShuffleEnabled && tracks.size > 1) {
            buildSmartShuffledQueue(tracks, startTrack)
        } else {
            tracks.map { it.toQueueTrack((++seqCounter).toString()) }
        }
        val idx = queueTracks.indexOfFirst { it.localTrackId == startTrack.id && it.videoId == startTrack.videoId }
            .takeIf { it >= 0 } ?: 0
        val pid = playlistIdOverride ?: startTrack.playlistId
        if (cycleStartedAt != null && cycleStartedAt > 0L) {
            activeCycleStartedAt = cycleStartedAt
        } else if (activeCycleStartedAt <= 0L) {
            activeCycleStartedAt = currentUnixMillis()
        }
        _state.update { cur ->
            cur.copy(
                queue = queueTracks,
                currentIndex = idx,
                activePlaylistId = pid,
                activeCycle = cycle ?: if (cur.activePlaylistId == pid) cur.activeCycle else 1,
                activeCompletedCycles = completedCycles ?: if (cur.activePlaylistId == pid) cur.activeCompletedCycles else 0,
            )
        }
        playAtIndex(idx, explicitStartMs = startPositionMs)
    }

    fun playSingleTrack(
        track: QueueTrack,
        startPositionSeconds: Int? = null,
        startPositionMs: Long? = startPositionSeconds?.let { it * 1000L },
        lastActivityAtMs: Long? = null,
    ) {
        val adjustedStartMs = if (startPositionMs != null && lastActivityAtMs != null) {
            val durMs = track.durationSeconds.coerceAtLeast(0) * 1000L
            val smart = computeSmartResumePosition(
                positionMs = startPositionMs,
                durationMs = durMs,
                lastActivityAtMs = lastActivityAtMs,
                nowMs = clockMsProvider(),
            )
            if (smart.didRewind) {
                onNotify("Tự lùi ${smart.rewoundByMs / 1000L}s để bắt lại mạch truyện")
            }
            if (shouldAutoResumeProgress(startPositionMs, durMs)) smart.positionMs else startPositionMs
        } else {
            startPositionMs
        }
        val isStandaloneTrack = track.playlistId == "REMOTE" ||
            track.playlistId == "SINGLE" ||
            track.playlistId.startsWith("HIST_")
        val resolvedPlaylistId = if (isStandaloneTrack) null else track.playlistId
        val existingIdx = _state.value.queue.indexOfFirst { it.videoId == track.videoId }
        if (existingIdx >= 0) {
            _state.update {
                it.copy(
                    activePlaylistId = resolvedPlaylistId ?: if (isStandaloneTrack) null else it.activePlaylistId,
                )
            }
            playAtIndex(existingIdx, explicitStartMs = adjustedStartMs)
        } else {
            val nextQueue = _state.value.queue + track.copy(queueKey = "single_${++seqCounter}_${track.videoId}")
            val idx = nextQueue.lastIndex
            _state.update {
                it.copy(
                    queue = nextQueue,
                    currentIndex = idx,
                    activePlaylistId = resolvedPlaylistId,
                )
            }
            playAtIndex(idx, explicitStartMs = adjustedStartMs)
        }
        if (_state.value.queue.size == 1 && !track.isDemoTrack &&
            (streamResolverOverride == null || upNextResolverOverride != null)
        ) {
            launchAutoUpNext(seedTrack = track, playlistId = resolvedPlaylistId)
        }
        flushSnapshotAsync(reason = "QUEUE_UPDATE")
    }

    fun playQueue(
        tracks: List<QueueTrack>,
        startIndex: Int = 0,
        explicitStartMs: Long? = null,
        autoFetchUpNext: Boolean = true,
    ) {
        if (tracks.isEmpty()) return
        val normalized = tracks.mapIndexed { idx, t ->
            if (t.queueKey.isBlank()) {
                t.copy(queueKey = "q_${++seqCounter}_${idx}_${t.videoId}")
            } else {
                t
            }
        }
        val safeStart = startIndex.coerceIn(0, normalized.lastIndex)
        val firstTrack = normalized[safeStart]
        val isStandalone = firstTrack.playlistId == "REMOTE" ||
            firstTrack.playlistId == "SINGLE" ||
            firstTrack.playlistId.startsWith("HIST_")
        val resolvedPlaylistId = if (isStandalone) null else firstTrack.playlistId
        previousTracksStack.clear()
        upNextJob?.cancel()
        _state.update {
            it.copy(
                queue = normalized,
                currentIndex = safeStart,
                activePlaylistId = resolvedPlaylistId,
            )
        }
        flushSnapshotAsync(reason = "QUEUE_SET")
        playAtIndex(safeStart, explicitStartMs = explicitStartMs, recordPrevious = false)
        if (autoFetchUpNext && normalized.size == 1 && !firstTrack.isDemoTrack &&
            (streamResolverOverride == null || upNextResolverOverride != null)
        ) {
            launchAutoUpNext(seedTrack = firstTrack, playlistId = resolvedPlaylistId)
        }
    }

    private fun pushPreviousTrack(track: QueueTrack) {
        if (track.videoId.isBlank()) return
        if (previousTracksStack.lastOrNull()?.videoId == track.videoId) return
        if (previousTracksStack.size >= 50) {
            previousTracksStack.removeFirst()
        }
        previousTracksStack.addLast(track)
    }

    private fun launchAutoUpNext(seedTrack: QueueTrack, playlistId: String?) {
        upNextJob?.cancel()
        upNextJob = scope.launch {
            val remoteTracks = runCatching {
                upNextResolverOverride?.invoke(activeSession, seedTrack.videoId, playlistId, 20)
                    ?: repository.fetchUpNextTracks(activeSession, seedTrack.videoId, playlistId, 20)
            }.getOrNull().orEmpty()
            if (remoteTracks.isEmpty()) return@launch
            var updatedQueue = false
            _state.update { cur ->
                val activeId = cur.currentTrack?.videoId
                if (activeId != seedTrack.videoId && cur.queue.none { it.videoId == seedTrack.videoId }) {
                    return@update cur
                }
                val existingIds = cur.queue.map { it.videoId }.toHashSet()
                val appended = remoteTracks.filter { it.videoId !in existingIds }.map { remote ->
                    QueueTrack(
                        queueKey = "upnext_${++seqCounter}_${remote.videoId}",
                        localTrackId = -1L,
                        playlistId = "REMOTE",
                        videoId = remote.videoId,
                        setVideoId = remote.setVideoId,
                        title = remote.title,
                        artistName = remote.artistName,
                        duration = remote.duration,
                        durationSeconds = remote.durationSeconds,
                        thumbnailUrl = remote.thumbnailUrl,
                    )
                }
                if (appended.isEmpty()) {
                    cur
                } else {
                    updatedQueue = true
                    cur.copy(queue = cur.queue + appended)
                }
            }
            if (updatedQueue) {
                flushSnapshotAsync(reason = "UP_NEXT_APPENDED")
            }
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

    fun playAtIndex(
        index: Int,
        explicitStartMs: Long? = null,
        forceFreshStream: Boolean = false,
        flushPrevious: Boolean = true,
        recordPrevious: Boolean = true,
    ) {
        val track = _state.value.queue.getOrNull(index) ?: return
        val curBefore = _state.value
        val previousTrackBeforeSwitch = curBefore.currentTrack
        if (recordPrevious && previousTrackBeforeSwitch != null && previousTrackBeforeSwitch.videoId != track.videoId) {
            pushPreviousTrack(previousTrackBeforeSwitch)
        }
        val snapBefore = engine.liveSnapshot.value
        val cacheKeyBefore = "${track.videoId}:${curBefore.videoMode}"
        val cachedEntry = streamCache[cacheKeyBefore]
        val streamNotExpired = cachedEntry == null || cachedEntry.isValid(currentUnixSeconds())
        val alreadyLoadedInPlayer = !track.isDemoTrack &&
            !forceFreshStream &&
            explicitStartMs == null &&
            !streamNeedsRecovery &&
            curBefore.currentTrack?.videoId == track.videoId &&
            snapBefore != null &&
            snapBefore.mediaId == track.videoId &&
            snapBefore.durationMs > 0L &&
            (snapBefore.isReady || snapBefore.isPlaying) &&
            streamNotExpired
        if (alreadyLoadedInPlayer) {
            val livePos = snapBefore!!.positionMs.takeIf { it > 0L } ?: _progress.value.positionMs.coerceAtLeast(0L)
            val liveDur = snapBefore.durationMs.takeIf { it > 0L } ?: _progress.value.durationMs
            _progress.update {
                it.copy(
                    positionMs = livePos,
                    durationMs = liveDur,
                    positionSeconds = (livePos / 1000L).toInt(),
                    durationSeconds = (liveDur / 1000L).toInt().coerceAtLeast(1),
                )
            }
            if (!snapBefore.isPlaying) {
                engine.resume()
            }
            _state.update {
                it.copy(
                    currentIndex = index,
                    streamResolved = true,
                    isLoadingStream = false,
                    isBuffering = false,
                    isPlaying = true,
                    statusNote = "Đang phát đồng bộ",
                )
            }
            return
        }

        if (flushPrevious) {
            flushWatchtimeOnPauseOrSwitch(state = "paused")
            flushSnapshotAsync()
        }

        val wantVideo = _state.value.videoMode && !track.isDemoTrack
        val generation = ++currentPlayGeneration
        lastPauseTimestampMs = 0L
        streamNeedsRecovery = false
        if (!forceFreshStream) {
            streamRecoveryRetries = 0
        }
        loadTrackJob?.cancel()
        chaptersJob?.cancel()
        demoTimerJob?.cancel()
        progressSaveJob?.cancel()
        bufferingWatchdogJob?.cancel()
        if (track.isDemoTrack) {
            engine.stop()
        } else if (_state.value.streamResolved) {
            // Pause without stopping MediaSession so lockscreen/notification stays visible while refreshing stream URL
            engine.pause()
        }

        val initialPosMs = explicitStartMs ?: 0L
        val initialDurSec = track.durationSeconds.coerceAtLeast(1)
        val initialDurMs = initialDurSec * 1000L
        _progress.value = PlaybackProgressState(
            positionMs = initialPosMs,
            durationMs = initialDurMs,
            positionSeconds = (initialPosMs / 1000L).toInt(),
            durationSeconds = initialDurSec,
        )
        _state.update {
            it.copy(
                currentIndex = index,
                isPlaying = false,
                isBuffering = !track.isDemoTrack,
                isLoadingStream = !track.isDemoTrack,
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
                val smartLocal = if (explicitStartMs != null) {
                    ResumePositionResult(explicitStartMs, 0L)
                } else {
                    resolveSavedProgressResult(track.videoId, initialDurMs)
                }
                val resumeMs = smartLocal.positionMs
                if (smartLocal.didRewind) {
                    onNotify("Tự lùi ${smartLocal.rewoundByMs / 1000L}s để bắt lại mạch truyện")
                }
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
                        statusNote = if (smartLocal.didRewind) {
                            "Demo Offline · Tự lùi ${smartLocal.rewoundByMs / 1000L}s"
                        } else {
                            "Demo Track (Offline)"
                        },
                    )
                }
                flushSnapshotSync(overridePositionMs = resumeMs, overrideDurationMs = initialDurMs)
                startDemoFallbackTimer()
                startPeriodicProgressSaver()
            }
            return
        }

        if (engine.usesWebViewPlayer && !track.isDemoTrack) {
            loadTrackJob = scope.launch {
                val initialDur = track.durationSeconds.coerceAtLeast(0) * 1000L
                val localResume = if (explicitStartMs != null) {
                    ResumePositionResult(explicitStartMs, 0L)
                } else {
                    resolveSavedProgressResult(track.videoId, initialDur)
                }
                if (generation != currentPlayGeneration || !isActive) return@launch
                val startMs = localResume.positionMs.coerceAtLeast(0L)
                if (localResume.didRewind) {
                    onNotify("Tự lùi ${localResume.rewoundByMs / 1000L}s để bắt lại mạch truyện")
                }
                val watchUrl = BackgroundWebViewSpec.buildWatchUrl(track.videoId, wantVideo)
                _progress.update {
                    it.copy(
                        positionMs = startMs,
                        positionSeconds = (startMs / 1000L).toInt(),
                    )
                }
                _state.update {
                    it.copy(
                        streamResolved = true,
                        isLoadingStream = false,
                        isBuffering = true,
                        statusNote = buildString {
                            append(if (wantVideo) "WebView Video" else "WebView Audio")
                            if (localResume.didRewind) {
                                append(" · Lùi ${localResume.rewoundByMs / 1000L}s")
                            } else if (startMs > 5_000L) {
                                append(" · Tiếp tục @ ${formatTimeMmSs((startMs / 1000L).toInt())}")
                            }
                        },
                    )
                }
                activeTrackingVideoId = null
                optimisticHistoryPushedVideoId = null
                applyEffectiveEngineVolume()
                engine.setPlaybackSpeed(_state.value.playbackSpeed)
                engine.setPlaybackQuality(_state.value.playbackQuality)
                engine.setVideoOverlayActive(wantVideo)
                engine.playStream(
                    url = watchUrl,
                    track = track,
                    startPositionMs = startMs,
                    headers = emptyMap(),
                    isVideo = wantVideo,
                )
                loadChaptersAsync(track.videoId, null)
                runCatching {
                    repository.logPlaybackEvent(
                        eventType = "PLAY_START",
                        playlistId = _state.value.activePlaylistId,
                        videoId = track.videoId,
                        positionMs = startMs,
                        detail = "${track.title} (webview ${if (wantVideo) "video" else "audio"})",
                    )
                }
                flushSnapshotSync(
                    overridePositionMs = startMs,
                    overrideDurationMs = initialDur.takeIf { d -> d > 0L },
                )
            }
            return
        }

        loadTrackJob = scope.launch {
            var result = runCatching {
                resolvePlaybackInfoCached(track.videoId, wantVideo, forceRefresh = forceFreshStream)
            }
            if (result.isFailure || result.getOrNull()?.streamUrl.isNullOrBlank()) {
                delay(350L)
                if (generation != currentPlayGeneration || !isActive) return@launch
                result = runCatching {
                    resolvePlaybackInfoCached(track.videoId, wantVideo, forceRefresh = true)
                }
            }
            if (generation != currentPlayGeneration || !isActive) return@launch
            result.onSuccess { info ->
                val resolvedUrl = info.streamUrl
                val resolvedDurationSec = if (info.durationSeconds > 0) info.durationSeconds else track.durationSeconds
                val resolvedDurationMs = resolvedDurationSec.coerceAtLeast(1) * 1000L
                val localResume = if (explicitStartMs != null) {
                    ResumePositionResult(explicitStartMs, 0L)
                } else {
                    resolveSavedProgressResult(track.videoId, resolvedDurationMs)
                }
                val usedYouTubeServerStart = explicitStartMs == null &&
                    localResume.positionMs <= 0L &&
                    shouldAutoResumeProgress(info.resumePositionMs, resolvedDurationMs)
                val startMs = if (usedYouTubeServerStart) {
                    info.resumePositionMs
                } else {
                    localResume.positionMs
                }
                if (localResume.didRewind) {
                    onNotify("Tự lùi ${localResume.rewoundByMs / 1000L}s để bắt lại mạch truyện")
                }
                if (usedYouTubeServerStart) {
                    runCatching {
                        repository.recordYouTubeStartSecondsIfNewer(
                            videoId = track.videoId,
                            startPositionMs = info.resumePositionMs,
                            durationMs = resolvedDurationMs,
                        )
                    }
                }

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
                            isLoadingStream = false,
                            isBuffering = true,
                            statusNote = buildString {
                                append(if (info.isVideoStream) "Video Muxed" else "Audio Stream")
                                info.mimeType?.substringBefore(";")?.let { m -> append(" ($m)") }
                                if (localResume.didRewind) {
                                    append(" · Lùi ${localResume.rewoundByMs / 1000L}s")
                                }
                                if (usedYouTubeServerStart) {
                                    append(" · Từ YouTube @ ${formatTimeMmSs((startMs / 1000L).toInt())}")
                                } else if (startMs > 5_000L) {
                                    append(" · Tiếp tục @ ${formatTimeMmSs((startMs / 1000L).toInt())}")
                                }
                            },
                        )
                    }
                    applyEffectiveEngineVolume()
                    engine.setPlaybackSpeed(_state.value.playbackSpeed)
                    engine.playStream(
                        url = resolvedUrl,
                        track = updatedTrack,
                        startPositionMs = startMs,
                        headers = headers,
                        isVideo = info.isVideoStream,
                    )
                    resetPlaybackTrackingSession(
                        videoId = updatedTrack.videoId,
                        playbackUrl = info.playbackTrackingUrl,
                        watchtimeUrl = info.watchtimeTrackingUrl,
                        userAgent = InnerTubeClient.DEFAULT_USER_AGENT,
                        initialPositionMs = startMs,
                    )
                    if (!updatedTrack.isDemoTrack && startMs > 0L) {
                        runCatching { repository.recordPlaybackHistoryPlay(updatedTrack, startMs, resolvedDurationMs) }
                    }
                    runCatching {
                        repository.logPlaybackEvent(
                            eventType = "PLAY_START",
                            playlistId = _state.value.activePlaylistId,
                            videoId = updatedTrack.videoId,
                            positionMs = startMs,
                            detail = "${updatedTrack.title} (${if (info.isVideoStream) "video" else "audio"})",
                        )
                    }
                    flushSnapshotSync(overridePositionMs = startMs, overrideDurationMs = resolvedDurationMs)
                    prefetchUpcomingTracks(index)
                } else {
                    _state.update {
                        it.copy(
                            streamResolved = false,
                            isLoadingStream = false,
                            isBuffering = false,
                            isPlaying = false,
                            statusNote = "Không lấy được luồng trực tiếp (hãy đăng nhập hoặc thử bài khác).",
                        )
                    }
                    runCatching {
                        repository.logPlaybackEvent(
                            eventType = "STREAM_ERROR",
                            playlistId = _state.value.activePlaylistId,
                            videoId = track.videoId,
                            positionMs = startMs,
                            detail = "Empty stream URL for ${track.title}",
                        )
                    }
                    onNotify("Không lấy được luồng cho '${track.title}'.")
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        streamResolved = false,
                        isLoadingStream = false,
                        isBuffering = false,
                        isPlaying = false,
                        statusNote = "Lỗi stream: ${err.message}",
                    )
                }
                runCatching {
                    repository.logPlaybackEvent(
                        eventType = "STREAM_ERROR",
                        playlistId = _state.value.activePlaylistId,
                        videoId = track.videoId,
                        positionMs = _progress.value.positionMs,
                        detail = err.message ?: "Stream resolution failed",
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
        if (engine.usesWebViewPlayer) {
            engine.setVideoOverlayActive(nextVideoMode)
            return
        }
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
        if (engine.usesWebViewPlayer) {
            engine.setVideoOverlayActive(false)
            return
        }
        val track = cur.currentTrack ?: return
        if (!track.isDemoTrack && cur.currentIndex >= 0) {
            playAtIndex(cur.currentIndex, explicitStartMs = resumeMs)
        }
    }

    private suspend fun resolveSavedProgressResult(videoId: String, durationMs: Long): ResumePositionResult {
        val saved = runCatching { repository.getPlaybackProgress(videoId) }.getOrNull()
            ?: return ResumePositionResult(0L, 0L)
        val effectiveDur = if (durationMs > 0L) durationMs else saved.durationMs
        return computeSmartResumePosition(
            positionMs = saved.positionMs,
            durationMs = effectiveDur,
            lastActivityAtMs = saved.updatedAt,
            nowMs = clockMsProvider(),
        )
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

    private suspend fun resolvePlaybackInfoCached(
        videoId: String,
        videoMode: Boolean,
        forceRefresh: Boolean = false,
    ): PlaybackInfo {
        val cacheKey = "$videoId:$videoMode"
        if (forceRefresh) {
            streamCache.remove(cacheKey)
        } else {
            streamCache[cacheKey]?.let { cached ->
                if (cached.isValid()) return cached.info
                streamCache.remove(cacheKey)
            }
        }

        val existing = inFlightFetches[cacheKey]
        if (existing != null) {
            return existing.await()
        }

        val deferred = scope.async {
            streamResolverOverride?.invoke(activeSession, videoId, videoMode)
                ?: repository.fetchPlaybackInfo(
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
                    expiresAtSeconds = (info.expiresAtMs / 1000L).takeIf { it > 0L }
                        ?: extractStreamExpirySeconds(info.streamUrl),
                )
            }
            info
        } finally {
            inFlightFetches.remove(cacheKey)
        }
    }

    /**
     * Pre-fetches stream URLs for the next 1-2 upcoming tracks in the queue
     * so track transitions feel instantaneous.
     */
    private fun prefetchUpcomingTracks(currentIndex: Int) {
        val cur = _state.value
        if (cur.queue.size <= 1) return

        val upcoming = buildList {
            for (offset in 1..2) {
                val idx = currentIndex + offset
                val resolvedIdx = when {
                    idx < cur.queue.size -> idx
                    cur.repeatMode == RepeatMode.ALL -> idx % cur.queue.size
                    else -> continue
                }
                if (resolvedIdx != currentIndex) {
                    cur.queue.getOrNull(resolvedIdx)?.let { add(it) }
                }
            }
        }.distinctBy { it.videoId }.filter { !it.isDemoTrack }

        if (upcoming.isEmpty()) return
        val wantVideo = cur.videoMode
        val toFetch = upcoming.filter { streamCache["${it.videoId}:$wantVideo"]?.isValid() != true }
        if (toFetch.isEmpty()) return

        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            delay(350L)
            for (track in toFetch) {
                if (!isActive) break
                runCatching { resolvePlaybackInfoCached(track.videoId, wantVideo) }
            }
        }
    }

    private fun handleStreamPlaybackFailed(reason: String) {
        val cur = _state.value
        val track = cur.currentTrack ?: return
        if (track.isDemoTrack || cur.currentIndex !in cur.queue.indices) return

        val savedPos = maxOf(_progress.value.positionMs, engine.getCurrentPositionMs()).coerceAtLeast(0L)
        streamNeedsRecovery = true
        streamCache.remove("${track.videoId}:${cur.videoMode}")

        if (streamRecoveryRetries < MAX_STREAM_RECOVERY_RETRIES) {
            streamRecoveryRetries++
            runCatching {
                repository.logPlaybackEventSync(
                    eventType = "STREAM_RECOVER",
                    playlistId = cur.activePlaylistId,
                    videoId = track.videoId,
                    positionMs = savedPos,
                    detail = "attempt=$streamRecoveryRetries reason=$reason",
                )
            }
            onNotify("Luồng phát bị gián đoạn, đang nạp lại tại vị trí cũ...")
            playAtIndex(cur.currentIndex, explicitStartMs = savedPos, forceFreshStream = true)
        } else {
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    streamResolved = false,
                    statusNote = "Mất kết nối luồng ($reason) · Bấm Phát để thử lại",
                )
            }
            flushSnapshotSync(overridePositionMs = savedPos, reason = "STREAM_RECOVERY_EXHAUSTED")
        }
    }

    private fun recoverOrResumeFromIdle() {
        val cur = _state.value
        if (cur.currentTrack == null) return
        if (!cur.isPlaying) {
            togglePlayPause()
        }
    }

    fun togglePlayPause() {
        val cur = _state.value
        val track = cur.currentTrack ?: return
        val curPosMs = _progress.value.positionMs
        val curDurMs = _progress.value.durationMs.takeIf { it > 0L }
            ?: (track.durationSeconds.coerceAtLeast(1) * 1000L)
        val pausedAt = lastPauseTimestampMs
        val pausedDurationMs = if (pausedAt > 0L) (clockMsProvider() - pausedAt).coerceAtLeast(0L) else 0L

        fun computeResumeRewindIfIdle(): Long? {
            lastPauseTimestampMs = 0L
            if (pausedAt <= 0L) return null
            val smart = computeSmartResumePosition(
                positionMs = curPosMs,
                durationMs = curDurMs,
                lastActivityAtMs = pausedAt,
                nowMs = clockMsProvider(),
            )
            if (smart.didRewind) {
                onNotify("Tự lùi ${smart.rewoundByMs / 1000L}s để bắt lại mạch truyện")
                return smart.positionMs
            }
            return null
        }

        if (!cur.streamResolved) {
            if (track.isDemoTrack) {
                val nextPlaying = !cur.isPlaying
                if (nextPlaying) {
                    val rewoundTarget = computeResumeRewindIfIdle()
                    if (rewoundTarget != null) {
                        _progress.update {
                            it.copy(
                                positionMs = rewoundTarget,
                                positionSeconds = (rewoundTarget / 1000L).toInt(),
                            )
                        }
                    }
                    _state.update { it.copy(isPlaying = true) }
                    startDemoFallbackTimer()
                    startPeriodicProgressSaver()
                } else {
                    lastPauseTimestampMs = clockMsProvider()
                    _state.update { it.copy(isPlaying = false) }
                    demoTimerJob?.cancel()
                    stopPeriodicProgressSaverAndFlush(reason = "PAUSE")
                }
            } else {
                val startTarget = computeResumeRewindIfIdle() ?: curPosMs
                streamNeedsRecovery = false
                streamRecoveryRetries = 0
                playAtIndex(cur.currentIndex, explicitStartMs = startTarget, forceFreshStream = true)
            }
            return
        }

        if (cur.isPlaying) {
            lastPauseTimestampMs = clockMsProvider()
            flushWatchtimeOnPauseOrSwitch(state = "paused", overridePositionMs = curPosMs)
            engine.pause()
            _state.update { it.copy(isPlaying = false) }
            stopPeriodicProgressSaverAndFlush(reason = "PAUSE")
        } else {
            val rewoundTarget = computeResumeRewindIfIdle()
            val targetPosMs = rewoundTarget ?: curPosMs
            val cacheKey = "${track.videoId}:${cur.videoMode}"
            val cacheValid = streamCache[cacheKey]?.isValid(currentUnixSeconds()) == true
            val liveSnap = engine.liveSnapshot.value
            val engineReadySameTrack = liveSnap != null &&
                liveSnap.mediaId == track.videoId &&
                (engine.usesWebViewPlayer || (liveSnap.durationMs > 0L && (liveSnap.isReady || liveSnap.isPlaying)))
            val needsFreshStream = !track.isDemoTrack && (
                streamNeedsRecovery ||
                    (!engine.usesWebViewPlayer && pausedDurationMs >= LONG_PAUSE_STREAM_REFRESH_MS) ||
                    (!cacheValid && !engineReadySameTrack)
                )

            if (needsFreshStream) {
                streamCache.remove(cacheKey)
                streamNeedsRecovery = false
                streamRecoveryRetries = 0
                scope.launch {
                    runCatching {
                        repository.logPlaybackEvent(
                            eventType = "RESUME_REFRESH_STREAM",
                            playlistId = cur.activePlaylistId,
                            videoId = track.videoId,
                            positionMs = targetPosMs,
                            detail = "pausedMs=$pausedDurationMs, cacheValid=$cacheValid",
                        )
                    }
                }
                playAtIndex(cur.currentIndex, explicitStartMs = targetPosMs, forceFreshStream = true)
                return
            }

            if (rewoundTarget != null) {
                seekToMs(rewoundTarget)
            }
            engine.resume()
            _state.update { it.copy(isPlaying = true, isLoadingStream = false, isBuffering = false) }
            scope.launch {
                runCatching {
                    repository.logPlaybackEvent(
                        eventType = "RESUME",
                        playlistId = cur.activePlaylistId,
                        videoId = track.videoId,
                        positionMs = targetPosMs,
                        detail = if (rewoundTarget != null) "${track.title} (smartRewind)" else track.title,
                    )
                }
            }
            startPeriodicProgressSaver()
        }
    }

    fun seekTo(seconds: Int) = seekToMs(seconds.coerceAtLeast(0) * 1000L)

    fun seekByMs(deltaMs: Long) {
        val cur = _state.value
        val track = cur.currentTrack ?: return
        val livePos = if (cur.streamResolved) engine.getCurrentPositionMs() else _progress.value.positionMs
        val maxMs = _progress.value.durationMs.takeIf { it > 0L }
            ?: (track.durationSeconds.coerceAtLeast(1) * 1000L)
        seekToMs((livePos + deltaMs).coerceIn(0L, maxMs))
    }

    fun updatePositionFromExternalSeek(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _progress.update {
            it.copy(
                positionMs = clamped,
                positionSeconds = (clamped / 1000L).toInt(),
            )
        }
        flushSnapshotAsync(overridePositionMs = clamped)
    }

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
        flushSnapshotAsync(overridePositionMs = clamped)
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _state.update { it.copy(volume = clamped) }
        applyEffectiveEngineVolume()
    }

    fun setPreGainVolume(preGain: Float) {
        val clamped = preGain.coerceIn(PRE_GAIN_MIN, PRE_GAIN_MAX)
        _state.update { it.copy(preGainVolume = clamped) }
        applyEffectiveEngineVolume()
        scope.launch {
            runCatching {
                repository.savePreGainVolume(clamped)
                repository.logPlaybackEvent(
                    eventType = "SPEED_PREGAIN",
                    playlistId = _state.value.activePlaylistId,
                    videoId = _state.value.currentTrack?.videoId,
                    positionMs = _progress.value.positionMs,
                    detail = "preGainVolume=$clamped",
                )
            }
            flushSnapshotSync()
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        engine.setPlaybackSpeed(clamped)
        _state.update { it.copy(playbackSpeed = clamped) }
        scope.launch {
            runCatching {
                repository.savePlaybackSpeed(clamped)
                repository.logPlaybackEvent(
                    eventType = "SPEED_PREGAIN",
                    playlistId = _state.value.activePlaylistId,
                    videoId = _state.value.currentTrack?.videoId,
                    positionMs = _progress.value.positionMs,
                    detail = "playbackSpeed=$clamped",
                )
            }
            flushSnapshotSync()
        }
    }

    fun setPlaybackQuality(quality: PlaybackQuality) {
        engine.setPlaybackQuality(quality)
        _state.update { it.copy(playbackQuality = quality) }
        scope.launch {
            runCatching { repository.saveVideoQuality(quality) }
            flushSnapshotSync()
        }
    }

    suspend fun advanceActivePlaylistCycle(playlistId: String) {
        val updated = repository.advanceToNextCycle(playlistId, nowMs = clockMsProvider())
        val refreshedTracks = repository.getTracks(playlistId)
        val cur = _state.value
        if (cur.activePlaylistId == playlistId || cur.currentTrack?.playlistId == playlistId) {
            activeCycleStartedAt = updated.cycleStartedAt
            val queueTracks = refreshedTracks.map { it.toQueueTrack((++seqCounter).toString()) }
            val firstDurMs = queueTracks.firstOrNull()?.durationSeconds?.coerceAtLeast(1)?.times(1000L) ?: 0L
            _progress.value = PlaybackProgressState(
                positionMs = 0L,
                durationMs = firstDurMs,
                positionSeconds = 0,
                durationSeconds = (firstDurMs / 1000L).toInt(),
            )
            _state.update {
                it.copy(
                    queue = queueTracks,
                    currentIndex = if (queueTracks.isNotEmpty()) 0 else -1,
                    activePlaylistId = playlistId,
                    activeCycle = updated.currentCycle.toInt(),
                    activeCompletedCycles = updated.completedCycles.toInt(),
                )
            }
            if (queueTracks.isNotEmpty()) {
                if (cur.isPlaying) {
                    playAtIndex(0, explicitStartMs = 0L, forceFreshStream = false, flushPrevious = false)
                } else {
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            streamResolved = false,
                            statusNote = "Đã qua Cycle #${updated.currentCycle}",
                        )
                    }
                    flushSnapshotSync(overridePositionMs = 0L, overrideDurationMs = firstDurMs.takeIf { d -> d > 0L })
                }
            }
        }
        onNotify("Đã chuyển sang Cycle #${updated.currentCycle} (đã qua ${updated.completedCycles} vòng).")
        runCatching {
            repository.logPlaybackEvent(
                eventType = "NEXT_CYCLE",
                playlistId = playlistId,
                videoId = updated.videoId,
                positionMs = 0L,
                detail = "Manual advance to Cycle #${updated.currentCycle} (completed=${updated.completedCycles})",
            )
        }
    }

    suspend fun markAllPreviousAsWatched(
        playlistId: String,
        targetTrackId: Long,
    ): MarkPreviousWatchedResult {
        val result = repository.markAllPreviousAsWatched(
            playlistId = playlistId,
            targetTrackId = targetTrackId,
            nowMs = clockMsProvider(),
        )
        val refreshedTracks = repository.getTracks(playlistId)
        val markedLocalIds = refreshedTracks.take(result.targetIndex).map { it.id }.toSet()
        val unmarkedLocalIds = refreshedTracks.drop(result.targetIndex).map { it.id }.toSet()
        val cur = _state.value

        if (cur.activePlaylistId == playlistId || cur.currentTrack?.playlistId == playlistId) {
            val targetTrack = refreshedTracks.getOrNull(result.targetIndex)
            val updatedQueue = if (cur.queue.isNotEmpty()) {
                cur.queue.map { qt ->
                    when (qt.localTrackId) {
                        in markedLocalIds -> qt.copy(
                            isPlayedInCycle = true,
                            playCount = if (qt.isPlayedInCycle) qt.playCount else qt.playCount + 1L,
                        )
                        in unmarkedLocalIds -> qt.copy(isPlayedInCycle = false)
                        else -> qt
                    }
                }
            } else {
                refreshedTracks.map { it.toQueueTrack((++seqCounter).toString()) }
            }

            val shouldMoveCursor = !cur.isPlaying
            if (shouldMoveCursor && targetTrack != null) {
                val newIdx = updatedQueue.indexOfFirst { it.localTrackId == targetTrack.id && it.videoId == targetTrack.videoId }
                    .takeIf { it >= 0 }
                    ?: result.targetIndex.coerceIn(0, updatedQueue.lastIndex)
                val posMs = 0L
                val durMs = result.resumeState.durationMs.takeIf { it > 0L }
                    ?: (targetTrack.durationSeconds.coerceAtLeast(1L) * 1000L)
                activeCycleStartedAt = result.resumeState.cycleStartedAt
                _progress.value = PlaybackProgressState(
                    positionMs = posMs,
                    durationMs = durMs,
                    positionSeconds = 0,
                    durationSeconds = (durMs / 1000L).toInt().coerceAtLeast(1),
                )
                _state.update {
                    it.copy(
                        queue = updatedQueue,
                        currentIndex = newIdx,
                        streamResolved = false,
                        isLoadingStream = false,
                        isBuffering = false,
                        activeCycle = result.resumeState.currentCycle.toInt(),
                        activeCompletedCycles = result.resumeState.completedCycles.toInt(),
                        statusNote = "Bắt đầu từ bài #${result.targetIndex + 1} · Đã đánh dấu ${result.markedCount} bài trước",
                    )
                }
                flushSnapshotSync(
                    overridePositionMs = posMs,
                    overrideDurationMs = durMs,
                    reason = "MARK_PREVIOUS_WATCHED",
                )
            } else {
                _state.update { it.copy(queue = updatedQueue) }
                runCatching {
                    repository.logPlaybackEvent(
                        eventType = "MARK_PREVIOUS_WATCHED",
                        playlistId = playlistId,
                        videoId = result.resumeState.videoId,
                        positionMs = result.resumeState.positionMs,
                        detail = "marked=${result.markedCount}, targetIndex=${result.targetIndex}, cycle=${result.resumeState.currentCycle}",
                    )
                }
            }
        } else {
            runCatching {
                repository.logPlaybackEvent(
                    eventType = "MARK_PREVIOUS_WATCHED",
                    playlistId = playlistId,
                    videoId = result.resumeState.videoId,
                    positionMs = result.resumeState.positionMs,
                    detail = "marked=${result.markedCount}, targetIndex=${result.targetIndex}, cycle=${result.resumeState.currentCycle}",
                )
            }
        }

        if (result.markedCount > 0) {
            onNotify("Bắt đầu từ bài #${result.targetIndex + 1} (đã đánh dấu ${result.markedCount} bài trước là đã nghe).")
        } else {
            onNotify("Đã đặt lại toàn bộ playlist về chưa nghe · Bắt đầu từ bài #1.")
        }
        return result
    }

    fun skipToNext() = next()

    fun next() {
        flushSnapshotAsync()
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
            flushSnapshotSync(overridePositionMs = 0L)
        }
    }

    fun skipToPrevious() = previous()

    fun previous() {
        flushSnapshotAsync()
        val cur = _state.value
        if (cur.queue.isEmpty()) return
        val popped = if (previousTracksStack.isNotEmpty()) previousTracksStack.removeLast() else null
        if (popped != null) {
            val foundIdx = cur.queue.indexOfFirst { it.queueKey == popped.queueKey }
                .takeIf { it >= 0 }
                ?: cur.queue.indexOfFirst { it.videoId == popped.videoId }
            if (foundIdx >= 0) {
                playAtIndex(foundIdx, explicitStartMs = 0L, recordPrevious = false)
                return
            }
            val insertAt = cur.currentIndex.coerceIn(0, cur.queue.size)
            val newQueue = cur.queue.toMutableList().apply { add(insertAt, popped) }
            _state.update { it.copy(queue = newQueue, currentIndex = insertAt) }
            flushSnapshotAsync(reason = "PREV_RESTORED")
            playAtIndex(insertAt, explicitStartMs = 0L, recordPrevious = false)
            return
        }
        val prevIdx = when {
            cur.currentIndex > 0 -> cur.currentIndex - 1
            cur.repeatMode == RepeatMode.ALL && cur.queue.size > 1 -> cur.queue.lastIndex
            else -> -1
        }
        if (prevIdx >= 0) {
            playAtIndex(prevIdx, explicitStartMs = 0L, recordPrevious = false)
        } else {
            seekTo(0)
        }
    }

    fun cycleRepeatMode() {
        var chosen = RepeatMode.OFF
        _state.update { cur ->
            chosen = when (cur.repeatMode) {
                RepeatMode.OFF -> RepeatMode.ONE
                RepeatMode.ONE -> RepeatMode.ALL
                RepeatMode.ALL -> RepeatMode.OFF
            }
            cur.copy(repeatMode = chosen)
        }
        scope.launch {
            runCatching {
                repository.saveRepeatMode(chosen)
                repository.logPlaybackEvent(
                    eventType = "REPEAT_MODE",
                    playlistId = _state.value.activePlaylistId,
                    videoId = _state.value.currentTrack?.videoId,
                    positionMs = _progress.value.positionMs,
                    detail = "mode=${chosen.name}",
                )
            }
            flushSnapshotSync()
        }
        onNotify("Chế độ lặp: ${chosen.label}")
    }

    fun toggleSmartShuffle() {
        val cur = _state.value
        val nextEnabled = !cur.smartShuffleEnabled
        if (!nextEnabled) {
            _state.update { it.copy(smartShuffleEnabled = false) }
            onNotify("Đã tắt Trộn bài hàng đợi.")
            return
        }
        if (cur.queue.isEmpty()) {
            _state.update { it.copy(smartShuffleEnabled = true) }
            onNotify("Đã bật Trộn bài theo luật cho hàng đợi.")
            return
        }
        val reorderedQueue = if (cur.queue.size <= 1) {
            cur.queue
        } else {
            val candidates = cur.queue.mapIndexed { idx, qt ->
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
            plan.orderedTracks.map { cand -> cur.queue[cand.id.toInt()] }
        }
        val firstTrack = reorderedQueue.first()
        val firstDurSec = firstTrack.durationSeconds.coerceAtLeast(1)
        _progress.value = PlaybackProgressState(
            positionMs = 0L,
            durationMs = firstDurSec * 1000L,
            positionSeconds = 0,
            durationSeconds = firstDurSec,
        )
        _state.update {
            it.copy(
                smartShuffleEnabled = true,
                queue = reorderedQueue,
                currentIndex = 0,
            )
        }
        flushSnapshotSync(
            overridePositionMs = 0L,
            overrideDurationMs = firstDurSec * 1000L,
            reason = "SHUFFLE_RESET_TO_HEAD",
        )
        playAtIndex(0, explicitStartMs = 0L, flushPrevious = false)
        onNotify("Đã trộn hàng đợi · Phát lại từ bài #1.")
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
            flushSnapshotSync()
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

    fun startSleepTimerMinutes(minutes: Int) = sleepTimerManager.startMinutes(minutes)

    fun startSleepTimerMs(durationMs: Long) = sleepTimerManager.startDurationMs(durationMs)

    fun extendSleepTimerMinutes(minutes: Int = 5) = sleepTimerManager.extendByMinutes(minutes)

    fun startSleepAfterCurrentTrack() {
        if (_state.value.currentTrack == null) {
            onNotify("Chưa có bài hát nào đang phát.")
            return
        }
        sleepTimerManager.startEndOfTrack()
    }

    fun cancelSleepTimer(silent: Boolean = false) = sleepTimerManager.cancel(silent)

    private fun pauseFromSleepTimer() {
        demoTimerJob?.cancel()
        flushWatchtimeOnPauseOrSwitch(state = "paused")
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
        stopPeriodicProgressSaverAndFlush(reason = "SLEEP_TIMER")
    }

    fun getAudioCacheSizeBytes(): Long = engine.getCacheSizeBytes()
    fun clearAudioCache(): Long = engine.clearCache()

    /**
     * Synchronously writes the latest track position, PlaylistResumeState, Cycle,
     * PlaybackHistory position, AppPlaybackSession, and optional diagnostic log directly to SQLite.
     * Safe to invoke from Android onTaskRemoved/onDestroy and Desktop Tray Quit / ShutdownHook.
     */
    fun flushSnapshotSync(
        overridePositionMs: Long? = null,
        overrideDurationMs: Long? = null,
        reason: String? = null,
        markCompleted: Boolean = false,
    ) {
        val snapshot = _state.value
        val prog = _progress.value
        val track = snapshot.currentTrack ?: return
        val livePos = overridePositionMs ?: if (snapshot.streamResolved) {
            engine.getCurrentPositionMs()
        } else {
            prog.positionMs
        }
        val posMs = livePos.coerceAtLeast(0L)
        val durMs = (overrideDurationMs ?: prog.durationMs)
            .takeIf { it > 0L }
            ?: (track.durationSeconds.coerceAtLeast(0) * 1000L)

        runCatching {
            val nowMs = clockMsProvider()
            repository.upsertPlaybackProgressSync(track.videoId, posMs, durMs, updatedAtMs = nowMs)
            if (posMs > 0L) {
                repository.updatePlaybackHistoryPositionSync(track.videoId, posMs, durMs, fallbackTrack = track)
            }

            val playlistId = snapshot.activePlaylistId ?: track.playlistId.takeIf {
                it != "REMOTE" && it != "SINGLE" && !it.startsWith("HIST_")
            }

            var rolledResume: com.ytmkmp.db.PlaylistResumeState? = null
            val completedNow = markCompleted || (reason == "TRACK_END" && isConsideredWatched(posMs, durMs))
            if (!track.isDemoTrack && !track.isPlayedInCycle && completedNow) {
                rolledResume = repository.markTrackWatchedAndCheckRolloverSync(playlistId, track.videoId, durMs, nowMs)
                if (rolledResume != null) {
                    activeCycleStartedAt = rolledResume.cycleStartedAt
                    _state.update { curState ->
                        curState.copy(
                            queue = curState.queue.map { it.copy(isPlayedInCycle = false) },
                            activeCycle = rolledResume.currentCycle.toInt(),
                            activeCompletedCycles = rolledResume.completedCycles.toInt(),
                        )
                    }
                    onNotify("Hoàn tất 100% playlist! Đã tự động sang Cycle #${rolledResume.currentCycle}.")
                } else {
                    _state.update { curState ->
                        val updatedQ = curState.queue.map { qt ->
                            if (qt.videoId == track.videoId) {
                                qt.copy(isPlayedInCycle = true, playCount = qt.playCount + 1L)
                            } else {
                                qt
                            }
                        }
                        curState.copy(queue = updatedQ)
                    }
                }
            }

            if (rolledResume == null && !playlistId.isNullOrBlank()) {
                repository.upsertPlaylistResumeSync(
                    playlistId = playlistId,
                    videoId = track.videoId,
                    trackIndex = snapshot.currentIndex.coerceAtLeast(0),
                    positionMs = posMs,
                    durationMs = durMs,
                    currentCycle = snapshot.activeCycle,
                    completedCycles = snapshot.activeCompletedCycles,
                    cycleStartedAt = activeCycleStartedAt,
                )
            }

            val queueJson = runCatching {
                sessionJson.encodeToString(snapshot.queue.take(2000))
            }.getOrDefault("[]")
            repository.saveAppPlaybackSessionSync(
                playlistId = playlistId,
                videoId = track.videoId,
                trackIndex = snapshot.currentIndex.coerceAtLeast(0),
                positionMs = posMs,
                durationMs = durMs,
                currentCycle = snapshot.activeCycle,
                completedCycles = snapshot.activeCompletedCycles,
                cycleStartedAt = activeCycleStartedAt,
                playbackSpeed = snapshot.playbackSpeed,
                preGainVolume = snapshot.preGainVolume,
                repeatMode = snapshot.repeatMode,
                videoQuality = snapshot.playbackQuality,
                queueJson = queueJson,
            )

            if (!reason.isNullOrBlank()) {
                repository.logPlaybackEventSync(
                    eventType = reason,
                    playlistId = playlistId,
                    videoId = track.videoId,
                    positionMs = posMs,
                    detail = "cycle=${snapshot.activeCycle}, speed=${snapshot.playbackSpeed}, preGain=${snapshot.preGainVolume}",
                )
            }
        }
    }

    fun release() {
        flushSnapshotSync(reason = "APP_RELEASE")
        loadTrackJob?.cancel()
        upNextJob?.cancel()
        prefetchJob?.cancel()
        chaptersJob?.cancel()
        progressSaveJob?.cancel()
        demoTimerJob?.cancel()
        lyricsJob?.cancel()
        bufferingWatchdogJob?.cancel()
        sleepTimerManager.release()
        engine.release()
    }

    private fun startPeriodicProgressSaver() {
        progressSaveJob?.cancel()
        progressSaveJob = scope.launch {
            while (isActive && _state.value.isPlaying) {
                delay(PERIODIC_SAVE_INTERVAL_MS)
                saveProgressSnapshot()
            }
        }
    }

    private fun stopPeriodicProgressSaverAndFlush(reason: String? = null) {
        progressSaveJob?.cancel()
        flushSnapshotAsync(reason = reason)
    }

    private fun flushSnapshotAsync(
        overridePositionMs: Long? = null,
        overrideDurationMs: Long? = null,
        reason: String? = null,
    ) {
        scope.launch {
            flushSnapshotSync(overridePositionMs, overrideDurationMs, reason)
            runCatching { onProgressPersisted?.invoke() }
        }
    }

    private suspend fun saveProgressSnapshot() {
        val snapshot = _state.value
        val track = snapshot.currentTrack ?: return
        if (!snapshot.isPlaying) return
        val livePos = if (snapshot.streamResolved) engine.getCurrentPositionMs() else _progress.value.positionMs
        if (livePos <= 0L) return
        maybeReportYouTubeTracking(livePos)
        maybePushOptimisticRealtimeHistory(livePos)
        flushSnapshotSync(overridePositionMs = livePos)
        runCatching { onProgressPersisted?.invoke() }
    }

    private fun resetPlaybackTrackingSession(
        videoId: String,
        playbackUrl: String?,
        watchtimeUrl: String?,
        userAgent: String?,
        initialPositionMs: Long,
    ) {
        activeTrackingVideoId = videoId
        activePlaybackCpn = InnerTubeClient.generateCpn()
        activePlaybackTrackingUrl = playbackUrl?.takeIf { it.isNotBlank() }
        activeWatchtimeTrackingUrl = watchtimeUrl?.takeIf { it.isNotBlank() }
        activeTrackingUserAgent = userAgent
        playbackStartReported = false
        lastReportedWatchtimeSec = (initialPositionMs / 1000L).toInt().coerceAtLeast(0)
        activePlayStartedClockMs = clockMsProvider()
        optimisticHistoryPushedVideoId = null
    }

    internal fun maybePushOptimisticRealtimeHistory(positionMs: Long) {
        val cur = _state.value
        if (!cur.isPlaying) return
        val track = cur.currentTrack ?: return
        if (track.isDemoTrack || positionMs < REALTIME_HISTORY_THRESHOLD_MS) return
        if (optimisticHistoryPushedVideoId == track.videoId) return
        optimisticHistoryPushedVideoId = track.videoId

        scope.launch {
            val durMs = _progress.value.durationMs.takeIf { it > 0L }
                ?: (track.durationSeconds.coerceAtLeast(0) * 1000L)
            runCatching { repository.recordPlaybackHistoryPlay(track, positionMs, durMs) }
            runCatching { onProgressPersisted?.invoke() }
            runCatching { onTrackPlaybackStabilized?.invoke(track) }
        }
    }

    internal fun maybeReportYouTubeTracking(positionMs: Long) {
        val cur = _state.value
        if (!cur.isPlaying) return
        val track = cur.currentTrack ?: return
        val session = activeSession ?: return
        if (!session.hasRequiredCookies && session.buildAuthorizationHeader() == null) return
        val cpn = activePlaybackCpn ?: return
        if (activeTrackingVideoId != track.videoId) return

        val currentSec = (positionMs / 1000L).toInt().coerceAtLeast(0)
        if (!playbackStartReported && positionMs >= TRACKING_START_THRESHOLD_MS) {
            playbackStartReported = true
            lastReportedWatchtimeSec = currentSec
            val playbackUrl = activePlaybackTrackingUrl
            val ua = activeTrackingUserAgent
            if (!playbackUrl.isNullOrBlank()) {
                scope.launch {
                    runCatching {
                        repository.reportPlaybackStart(
                            session = session,
                            playbackUrl = playbackUrl,
                            cpn = cpn,
                            cmtSeconds = currentSec,
                            userAgent = ua,
                        )
                    }
                }
            }
            return
        }

        if (playbackStartReported) {
            if (currentSec < lastReportedWatchtimeSec) {
                lastReportedWatchtimeSec = currentSec
                return
            }
            if (currentSec - lastReportedWatchtimeSec >= WATCHTIME_PING_INTERVAL_SECONDS) {
                val startSec = lastReportedWatchtimeSec
                val endSec = currentSec
                lastReportedWatchtimeSec = endSec
                val watchUrl = activeWatchtimeTrackingUrl
                val ua = activeTrackingUserAgent
                val lactMs = (clockMsProvider() - activePlayStartedClockMs).coerceAtLeast(0L)
                if (!watchUrl.isNullOrBlank()) {
                    scope.launch {
                        runCatching {
                            repository.reportWatchtime(
                                session = session,
                                watchtimeUrl = watchUrl,
                                cpn = cpn,
                                startSeconds = startSec,
                                endSeconds = endSec,
                                state = "playing",
                                lactMs = lactMs,
                                userAgent = ua,
                            )
                        }
                    }
                }
            }
        }
    }

    internal fun flushWatchtimeOnPauseOrSwitch(
        state: String = "paused",
        overridePositionMs: Long? = null,
    ) {
        val track = _state.value.currentTrack ?: return
        val session = activeSession ?: return
        if (!session.hasRequiredCookies && session.buildAuthorizationHeader() == null) return
        val cpn = activePlaybackCpn ?: return
        if (!playbackStartReported || activeTrackingVideoId != track.videoId) return
        val watchUrl = activeWatchtimeTrackingUrl ?: return

        val livePos = overridePositionMs ?: if (_state.value.streamResolved) {
            engine.getCurrentPositionMs()
        } else {
            _progress.value.positionMs
        }
        val currentSec = (livePos / 1000L).toInt().coerceAtLeast(0)
        if (currentSec <= lastReportedWatchtimeSec) return
        val startSec = lastReportedWatchtimeSec
        val endSec = currentSec
        lastReportedWatchtimeSec = endSec
        val ua = activeTrackingUserAgent
        val lactMs = (clockMsProvider() - activePlayStartedClockMs).coerceAtLeast(0L)
        scope.launch {
            runCatching {
                repository.reportWatchtime(
                    session = session,
                    watchtimeUrl = watchUrl,
                    cpn = cpn,
                    startSeconds = startSec,
                    endSeconds = endSec,
                    state = state,
                    lactMs = lactMs,
                    userAgent = ua,
                )
            }
        }
    }

    private suspend fun handleTrackEnded() {
        val gen = currentPlayGeneration
        if (gen == handledEndedGeneration) return
        handledEndedGeneration = gen

        val cur = _state.value
        val prog = _progress.value
        val finished = cur.currentTrack ?: return
        val endDur = prog.durationMs.takeIf { it > 0L } ?: (finished.durationSeconds.coerceAtLeast(1) * 1000L)
        val cycleBeforeFlush = cur.activeCycle
        flushWatchtimeOnPauseOrSwitch(state = "ended", overridePositionMs = endDur)
        flushSnapshotSync(overridePositionMs = endDur, overrideDurationMs = endDur, reason = "TRACK_END", markCompleted = true)
        val rolledOverDuringFlush = _state.value.activeCycle > cycleBeforeFlush
        runCatching { onProgressPersisted?.invoke() }

        if (!rolledOverDuringFlush && finished.localTrackId >= 0) {
            runCatching { onTrackCompletedInPlaylist(finished) }
        }
        if (sleepTimerManager.handleTrackEnded()) {
            return
        }
        when (cur.repeatMode) {
            RepeatMode.ONE -> {
                playAtIndex(cur.currentIndex, explicitStartMs = 0L)
            }
            RepeatMode.ALL -> {
                val activePid = cur.activePlaylistId
                val atLastInPlaylist = !activePid.isNullOrBlank() && cur.currentIndex >= cur.queue.lastIndex
                if (atLastInPlaylist) {
                    val nextResume = if (rolledOverDuringFlush) {
                        runCatching { repository.getPlaylistResume(activePid!!) }.getOrNull()
                    } else {
                        runCatching {
                            repository.advanceToNextCycle(activePid!!, nowMs = clockMsProvider())
                        }.getOrNull()
                    }
                    val refreshedTracks = runCatching { repository.getTracks(activePid!!) }.getOrDefault(emptyList())
                    if (nextResume != null && refreshedTracks.isNotEmpty()) {
                        activeCycleStartedAt = nextResume.cycleStartedAt
                        _state.update {
                            it.copy(
                                activeCycle = nextResume.currentCycle.toInt(),
                                activeCompletedCycles = nextResume.completedCycles.toInt(),
                            )
                        }
                        if (!rolledOverDuringFlush) {
                            runCatching {
                                repository.logPlaybackEvent(
                                    eventType = "NEXT_CYCLE",
                                    playlistId = activePid,
                                    videoId = nextResume.videoId,
                                    positionMs = 0L,
                                    detail = "Auto advance to Cycle #${nextResume.currentCycle}",
                                )
                            }
                            onNotify("Hoàn tất chu kỳ! Đã chuyển sang Cycle #${nextResume.currentCycle}.")
                        }
                        val nextQueue = if (cur.smartShuffleEnabled && refreshedTracks.size > 1) {
                            buildSmartShuffledQueue(refreshedTracks, refreshedTracks.first())
                        } else {
                            refreshedTracks.map { it.toQueueTrack((++seqCounter).toString()) }
                        }
                        _state.update { it.copy(queue = nextQueue, currentIndex = 0) }
                        runCatching { onProgressPersisted?.invoke() }
                        playAtIndex(0, explicitStartMs = 0L, flushPrevious = false)
                        return
                    }
                }
                next()
            }
            RepeatMode.OFF -> {
                if (cur.currentIndex + 1 < cur.queue.size) {
                    next()
                } else {
                    val activePid = cur.activePlaylistId
                    var resetQueue: List<QueueTrack> = cur.queue
                    var nextDurMs = 0L
                    if (!activePid.isNullOrBlank()) {
                        val nextResume = runCatching {
                            repository.advanceToNextCycle(activePid, nowMs = clockMsProvider())
                        }.getOrNull()
                        val refreshedTracks = runCatching { repository.getTracks(activePid) }.getOrDefault(emptyList())
                        if (refreshedTracks.isNotEmpty()) {
                            resetQueue = refreshedTracks.map { it.toQueueTrack((++seqCounter).toString()) }
                            nextDurMs = resetQueue.first().durationSeconds.coerceAtLeast(1) * 1000L
                        }
                        if (nextResume != null) {
                            activeCycleStartedAt = nextResume.cycleStartedAt
                            _state.update {
                                it.copy(
                                    queue = resetQueue,
                                    currentIndex = 0,
                                    activeCycle = nextResume.currentCycle.toInt(),
                                    activeCompletedCycles = nextResume.completedCycles.toInt(),
                                )
                            }
                            runCatching {
                                repository.logPlaybackEvent(
                                    eventType = "NEXT_CYCLE",
                                    playlistId = activePid,
                                    videoId = nextResume.videoId,
                                    positionMs = 0L,
                                    detail = "Playlist completed (RepeatMode.OFF) -> prepared Cycle #${nextResume.currentCycle}",
                                )
                            }
                        }
                    }
                    engine.stop()
                    demoTimerJob?.cancel()
                    progressSaveJob?.cancel()
                    _progress.update {
                        it.copy(
                            positionSeconds = 0,
                            positionMs = 0L,
                            durationMs = if (nextDurMs > 0L) nextDurMs else it.durationMs,
                            durationSeconds = if (nextDurMs > 0L) (nextDurMs / 1000L).toInt() else it.durationSeconds,
                        )
                    }
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            streamResolved = false,
                            statusNote = "Đã phát hết danh sách · Chế độ Không lặp",
                        )
                    }
                    flushSnapshotSync(overridePositionMs = 0L, overrideDurationMs = nextDurMs.takeIf { d -> d > 0L })
                    runCatching { onProgressPersisted?.invoke() }
                }
            }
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
        tracks: List<YouTubePlaylistTrack>,
        startTrack: YouTubePlaylistTrack,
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

    companion object {
        const val PERIODIC_SAVE_INTERVAL_MS = 3_000L
        const val SMART_REWIND_IDLE_THRESHOLD_MS = 10L * 60_000L
        const val SMART_REWIND_DURATION_MS = 7_000L
        const val LONG_PAUSE_STREAM_REFRESH_MS = 5L * 60_000L
        const val MAX_STREAM_RECOVERY_RETRIES = 2
        const val TRACKING_START_THRESHOLD_MS = 3_000L
        const val REALTIME_HISTORY_THRESHOLD_MS = 5_000L
        const val WATCHTIME_PING_INTERVAL_SECONDS = 30
        const val STUCK_BUFFERING_RETRY_MS = 3_500L
    }
}
