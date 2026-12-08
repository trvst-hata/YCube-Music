package com.ytmkmp.data

import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.LyricsResult
import com.ytmkmp.api.PlaybackInfo
import com.ytmkmp.api.PlaylistPrivacy
import com.ytmkmp.api.RemotePlaylist
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.RemoveTrackItem
import com.ytmkmp.api.SearchFilter
import com.ytmkmp.api.SearchResponse
import com.ytmkmp.api.VideoChapter
import com.ytmkmp.api.YouTubeHistoryItem
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.auth.currentUnixMillis
import com.ytmkmp.db.AppPlaybackSession
import com.ytmkmp.db.PlayHistoryEntity
import com.ytmkmp.db.PlaybackHistory
import com.ytmkmp.db.PlaybackLog
import com.ytmkmp.db.PlaybackProgress
import com.ytmkmp.db.PlaylistCycle
import com.ytmkmp.db.PlaylistResumeState
import com.ytmkmp.db.YtmDatabase
import com.ytmkmp.player.PlaybackQuality
import com.ytmkmp.player.QueueTrack
import com.ytmkmp.player.RepeatMode
import com.ytmkmp.player.isTrackPlayedInCurrentCycle
import com.ytmkmp.shuffle.ShuffleEngine
import com.ytmkmp.shuffle.ShuffleRuleConfig
import com.ytmkmp.shuffle.ShuffleTrackCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private data class InMemoryRemoteTrack(
    val stableId: Long,
    val remote: RemoteTrack,
)

/**
 * Loads playlists & tracks 100% directly from YouTube / YouTube Music APIs (zero SQLite playlist cache),
 * while strictly persisting per-video [PlaybackProgress], per-playlist [PlaylistCycle],
 * [PlaylistResumeState], [PlaybackHistory], shuffle rules, and playback preferences in SQLite.
 */
class PlaylistRepository(
    private val db: YtmDatabase,
    private val client: InnerTubeClient = InnerTubeClient(),
) {
    private val q = db.ytmDatabaseQueries
    val historyRepository: HistoryRepository = HistoryRepository(db, client)

    private val memoryMutex = Mutex()
    private val directPlaylists = linkedMapOf<String, RemotePlaylist>()
    private val directTracksByPlaylist = linkedMapOf<String, List<InMemoryRemoteTrack>>()
    private var nextStableTrackId: Long = 1L

    private fun allocateStableId(playlistId: String, videoId: String, setVideoId: String?): Long {
        val seed = setVideoId?.takeIf { it.isNotBlank() } ?: "$playlistId:$videoId:${nextStableTrackId++}"
        val rawHash = seed.hashCode().toLong() and 0x7FFF_FFFFL
        return if (rawHash > 0L) (rawHash * 1000L + (nextStableTrackId++ % 1000L)) else nextStableTrackId++
    }

    private fun toDomainPlaylist(
        remote: RemotePlaylist,
        cycle: PlaylistCycle?,
        resume: PlaylistResumeState?,
    ): YouTubePlaylist {
        val curCycle = maxOf(cycle?.currentCycle ?: 1L, resume?.currentCycle ?: 1L)
        val compCycles = maxOf(cycle?.completedCycles ?: 0L, resume?.completedCycles ?: 0L)
        val startedAt = cycle?.cycleStartedAt?.takeIf { it > 0L }
            ?: resume?.cycleStartedAt?.takeIf { it > 0L }
            ?: 0L
        val mmSs = resume?.positionMs?.takeIf { it > 5_000L }?.let { posMs ->
            val sec = (posMs / 1000L).toInt().coerceAtLeast(0)
            "${(sec / 60).toString().padStart(2, '0')}:${(sec % 60).toString().padStart(2, '0')}"
        }
        return YouTubePlaylist(
            id = remote.id,
            title = remote.title,
            currentCycle = curCycle,
            completedCycles = compCycles,
            cycleStartedAt = startedAt,
            lastTrackId = resume?.videoId?.takeIf { it.isNotBlank() },
            lastTimestamp = mmSs,
            isEditable = remote.isEditable,
            thumbnailUrl = remote.thumbnailUrl,
            trackCountHint = remote.trackCountHint,
        )
    }

    private fun toDomainTracks(
        playlistId: String,
        items: List<InMemoryRemoteTrack>,
        progressMap: Map<String, PlaybackProgress>,
        cycleStartedAtMs: Long,
    ): List<YouTubePlaylistTrack> {
        return items.mapIndexed { idx, entry ->
            val rt = entry.remote
            val prog = progressMap[rt.videoId]
            val played = isTrackPlayedInCurrentCycle(
                isPlayedInCycleFlag = 0L,
                progress = prog,
                durationSeconds = rt.durationSeconds.toLong(),
                cycleStartedAtMs = cycleStartedAtMs,
            )
            val resolvedThumb = rt.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?: rt.videoId.takeIf { it.length >= 6 }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
            YouTubePlaylistTrack(
                id = entry.stableId,
                playlistId = playlistId,
                videoId = rt.videoId,
                setVideoId = rt.setVideoId,
                title = rt.title,
                artistName = rt.artistName,
                duration = rt.duration,
                durationSeconds = rt.durationSeconds.toLong(),
                position = idx.toLong(),
                isPlayedInCycle = if (played) 1L else 0L,
                playCount = if (played) 1L else 0L,
                lastPlayedAt = prog?.updatedAt ?: 0L,
                thumbnailUrl = resolvedThumb,
            )
        }
    }

    private fun resolveEffectiveCycleStateLocked(playlistId: String): Triple<Long, Long, Long> {
        val cycle = q.getPlaylistCycle(playlistId).executeAsOneOrNull()
        val resume = q.getPlaylistResume(playlistId).executeAsOneOrNull()
        val curCycle = maxOf(cycle?.currentCycle ?: 1L, resume?.currentCycle ?: 1L)
        val compCycles = maxOf(cycle?.completedCycles ?: 0L, resume?.completedCycles ?: 0L)
        val startedAt = cycle?.cycleStartedAt?.takeIf { it > 0L }
            ?: resume?.cycleStartedAt?.takeIf { it > 0L }
            ?: 0L
        return Triple(curCycle, compCycles, startedAt)
    }

    suspend fun getAllPlaylistsWithStats(): List<PlaylistStats> = withContext(Dispatchers.Default) {
        val (snapshotPlaylists, snapshotTracks) = memoryMutex.withLock {
            directPlaylists.values.toList() to directTracksByPlaylist.mapValues { it.value.toList() }
        }
        val cycleMap = q.selectAllPlaylistCycles().executeAsList().associateBy { it.playlistId }
        val resumeMap = q.selectAllPlaylistResumes().executeAsList().associateBy { it.playlistId }
        val progressMap = q.selectAllProgress().executeAsList().associateBy { it.videoId }

        snapshotPlaylists.map { remotePl ->
            val cycle = cycleMap[remotePl.id]
            val resume = resumeMap[remotePl.id]
            val pl = toDomainPlaylist(remotePl, cycle, resume)
            val memTracks = snapshotTracks[remotePl.id].orEmpty()
            val domainTracks = toDomainTracks(remotePl.id, memTracks, progressMap, pl.cycleStartedAt)
            val resumeTitle = resume?.let { r ->
                domainTracks.firstOrNull { it.videoId == r.videoId }?.title
                    ?: domainTracks.getOrNull(r.trackIndex.toInt())?.title
            }
            val coverUrl = remotePl.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?: (resume?.videoId ?: domainTracks.firstOrNull()?.videoId)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
            val totalCount = if (domainTracks.isNotEmpty()) domainTracks.size else remotePl.trackCountHint
            PlaylistStats(
                playlist = pl,
                totalTracks = totalCount,
                playedTracks = domainTracks.count { it.isPlayedInCycle != 0L },
                resumeState = resume,
                resumeTrackTitle = resumeTitle,
                thumbnailUrl = coverUrl,
            )
        }
    }

    suspend fun getPlaylistById(playlistId: String): YouTubePlaylist? = withContext(Dispatchers.Default) {
        val remote = memoryMutex.withLock { directPlaylists[playlistId] } ?: return@withContext null
        val cycle = q.getPlaylistCycle(playlistId).executeAsOneOrNull()
        val resume = q.getPlaylistResume(playlistId).executeAsOneOrNull()
        toDomainPlaylist(remote, cycle, resume)
    }

    suspend fun getTracks(playlistId: String): List<YouTubePlaylistTrack> = withContext(Dispatchers.Default) {
        val memTracks = memoryMutex.withLock { directTracksByPlaylist[playlistId]?.toList().orEmpty() }
        if (memTracks.isEmpty()) return@withContext emptyList()
        val (_, _, cycleStartedAt) = resolveEffectiveCycleStateLocked(playlistId)
        val progressMap = q.selectAllProgress().executeAsList().associateBy { it.videoId }
        toDomainTracks(playlistId, memTracks, progressMap, cycleStartedAt)
    }

    internal suspend fun loadDirectPlaylistForTest(
        playlist: RemotePlaylist,
        tracks: List<RemoteTrack>,
    ) {
        memoryMutex.withLock {
            directPlaylists[playlist.id] = playlist.copy(
                trackCountHint = tracks.size,
                thumbnailUrl = playlist.thumbnailUrl ?: tracks.firstOrNull()?.thumbnailUrl,
            )
            directTracksByPlaylist[playlist.id] = tracks.map { rt ->
                InMemoryRemoteTrack(
                    stableId = allocateStableId(playlist.id, rt.videoId, rt.setVideoId),
                    remote = rt,
                )
            }
        }
    }

    internal suspend fun removeDirectTracksLocallyForTest(
        playlistId: String,
        trackIds: Set<Long>,
    ): Int {
        val targetTracks = getTracks(playlistId).filter { it.id in trackIds }
        val deletedIds = targetTracks.map { it.id }.toSet()
        memoryMutex.withLock {
            val current = directTracksByPlaylist[playlistId].orEmpty()
            val remaining = current.filterNot { it.stableId in deletedIds }
            directTracksByPlaylist[playlistId] = remaining
            directPlaylists[playlistId]?.let { pl ->
                directPlaylists[playlistId] = pl.copy(trackCountHint = remaining.size)
            }
        }
        return targetTracks.size
    }

    internal suspend fun removeDirectPlaylistLocallyForTest(playlistId: String) {
        memoryMutex.withLock {
            directTracksByPlaylist.remove(playlistId)
            directPlaylists.remove(playlistId)
        }
        withContext(Dispatchers.Default) {
            db.transaction {
                q.clearPlaylistResume(playlistId)
                q.deletePlaylistCycle(playlistId)
            }
        }
    }

    suspend fun clearDirectMemoryCache() {
        memoryMutex.withLock {
            directPlaylists.clear()
            directTracksByPlaylist.clear()
        }
    }

    suspend fun fetchDirectLibraryPlaylists(session: AuthSession): List<PlaylistStats> {
        val remotePlaylists = client.fetchLibraryPlaylists(session)
        memoryMutex.withLock {
            val prev = directPlaylists.toMap()
            directPlaylists.clear()
            for (pl in remotePlaylists) {
                directPlaylists[pl.id] = pl
            }
            val validIds = remotePlaylists.map { it.id }.toSet()
            directTracksByPlaylist.keys.retainAll(validIds)
            // Keep cycle rows untouched so user cycle counts never vanish.
            prev.keys
        }
        return getAllPlaylistsWithStats()
    }

    suspend fun fetchDirectPlaylistTracks(
        session: AuthSession,
        playlistId: String,
    ): List<YouTubePlaylistTrack> {
        val (resolvedTitle, tracks) = client.fetchPlaylistTracks(session, playlistId)
        memoryMutex.withLock {
            val existingPl = directPlaylists[playlistId]
            val finalTitle = resolvedTitle.ifBlank { existingPl?.title ?: playlistId }
            directPlaylists[playlistId] = existingPl?.copy(
                title = finalTitle,
                trackCountHint = tracks.size,
                thumbnailUrl = existingPl.thumbnailUrl ?: tracks.firstOrNull()?.thumbnailUrl,
            ) ?: RemotePlaylist(
                id = playlistId,
                title = finalTitle,
                trackCountHint = tracks.size,
                thumbnailUrl = tracks.firstOrNull()?.thumbnailUrl,
                isEditable = true,
            )
            directTracksByPlaylist[playlistId] = tracks.map { rt ->
                InMemoryRemoteTrack(
                    stableId = allocateStableId(playlistId, rt.videoId, rt.setVideoId),
                    remote = rt,
                )
            }
        }
        return getTracks(playlistId)
    }

    suspend fun getRecentHistory(limit: Long = 25): List<PlayHistoryEntity> = withContext(Dispatchers.Default) {
        q.selectRecentHistory(limit).executeAsList()
    }

    suspend fun getShuffleRules(): ShuffleRuleConfig = withContext(Dispatchers.Default) {
        val row = q.selectShuffleRules().executeAsOneOrNull()
        if (row == null) {
            ShuffleRuleConfig()
        } else {
            ShuffleRuleConfig(
                cycleEnabled = row.cycleEnabled != 0L,
                recentCooldownCount = row.recentCooldownCount.toInt(),
                preferLowPlayCount = row.preferLowPlayCount != 0L,
                avoidSameArtistAdjacent = row.avoidSameArtistAdjacent != 0L,
            )
        }
    }

    suspend fun saveShuffleRules(config: ShuffleRuleConfig) = withContext(Dispatchers.Default) {
        q.upsertShuffleRules(
            cycleEnabled = if (config.cycleEnabled) 1L else 0L,
            recentCooldownCount = config.recentCooldownCount.toLong(),
            preferLowPlayCount = if (config.preferLowPlayCount) 1L else 0L,
            avoidSameArtistAdjacent = if (config.avoidSameArtistAdjacent) 1L else 0L,
        )
    }

    /**
     * Fetches playlists directly from YouTube (100% live, zero SQLite playlist cache).
     * When [preloadTracks] is true, also populates per-playlist track lists in memory.
     */
    suspend fun syncLibraryFromYouTube(
        session: AuthSession,
        preloadTracks: Boolean = true,
    ): Int {
        val remotePlaylists = client.fetchLibraryPlaylists(session)
        memoryMutex.withLock {
            directPlaylists.clear()
            for (pl in remotePlaylists) {
                directPlaylists[pl.id] = pl
            }
            directTracksByPlaylist.keys.retainAll(remotePlaylists.map { it.id }.toSet())
        }
        if (!preloadTracks) {
            return remotePlaylists.size
        }
        var loadedCount = 0
        var firstError: Throwable? = null
        for (remotePl in remotePlaylists) {
            runCatching {
                fetchDirectPlaylistTracks(session, remotePl.id)
                loadedCount++
            }.onFailure { err ->
                if (firstError == null) firstError = err
            }
        }
        if (remotePlaylists.isNotEmpty() && loadedCount == 0 && firstError != null) {
            throw firstError!!
        }
        return loadedCount
    }

    suspend fun syncSinglePlaylist(session: AuthSession, playlistId: String) {
        fetchDirectPlaylistTracks(session, playlistId)
    }

    /**
     * One-shot shuffle on live in-memory YouTube playlist tracks joined with SQLite
     * [PlaybackProgress] & [PlaylistCycle]. Never modifies or reorders YouTube's remote playlist.
     */
    suspend fun smartShuffleLocal(
        playlistId: String,
    ): SyncShuffleResult {
        val rules = getShuffleRules()
        val plan = withContext(Dispatchers.Default) {
            val tracks = getTracks(playlistId)
            if (tracks.isEmpty()) error("Playlist $playlistId trống hoặc chưa tải.")
            val recentIds = q.selectRecentHistory(rules.recentCooldownCount.toLong().coerceAtLeast(10L))
                .executeAsList()
                .map { it.videoId }

            val candidates = tracks.map {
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

            val result = ShuffleEngine.planShuffle(candidates, recentIds, rules)
            val now = currentUnixMillis()
            val tracksById = tracks.associateBy { it.id }

            val (cycle, completed, startedAt) = db.transactionWithResult {
                val (curCycle, curCompleted, curStartedAt) = resolveEffectiveCycleStateLocked(playlistId)
                if (result.cycleRolledOver) {
                    val nextCycle = curCycle + 1L
                    val nextCompleted = curCompleted + 1L
                    val maxProgUpdated = q.selectAllProgress().executeAsList().maxOfOrNull { it.updatedAt } ?: 0L
                    val effectiveNow = maxOf(now, maxProgUpdated + 1L)
                    tracks.forEach { t -> q.resetCompletedProgressByVideoId(t.videoId) }
                    q.upsertPlaylistCycle(playlistId, nextCycle, nextCompleted, effectiveNow, effectiveNow)
                    Triple(nextCycle, nextCompleted, effectiveNow)
                } else {
                    val effectiveStartedAt = curStartedAt.takeIf { it > 0L } ?: now
                    q.upsertPlaylistCycle(playlistId, curCycle, curCompleted, effectiveStartedAt, now)
                    Triple(curCycle, curCompleted, effectiveStartedAt)
                }
            }

            memoryMutex.withLock {
                val currentMem = directTracksByPlaylist[playlistId].orEmpty()
                val memById = currentMem.associateBy { it.stableId }
                val reordered = result.orderedTracks.mapNotNull { cand -> memById[cand.id] }
                if (reordered.isNotEmpty()) {
                    directTracksByPlaylist[playlistId] = reordered
                }
            }

            val firstCandidate = result.orderedTracks.firstOrNull()
            if (firstCandidate != null) {
                val firstDurationMs = (tracksById[firstCandidate.id]?.durationSeconds ?: 0L)
                    .coerceAtLeast(0L) * 1000L
                q.upsertPlaylistResume(
                    playlistId = playlistId,
                    videoId = firstCandidate.videoId,
                    trackIndex = 0L,
                    positionMs = 0L,
                    durationMs = firstDurationMs,
                    currentCycle = cycle,
                    completedCycles = completed,
                    cycleStartedAt = startedAt,
                    updatedAt = startedAt,
                )
            }
            result
        }

        return SyncShuffleResult(
            shufflePlan = plan,
            syncedToRemote = false,
            remoteMoves = 0,
        )
    }

    fun markTrackWatchedAndCheckRolloverSync(
        playlistId: String?,
        videoId: String,
        durationMs: Long = 0L,
        watchedAtMs: Long = currentUnixMillis(),
    ): PlaylistResumeState? {
        if (videoId.isBlank()) return null
        val memTracksSnapshot = if (!playlistId.isNullOrBlank()) {
            directTracksByPlaylist[playlistId]?.toList().orEmpty()
        } else {
            emptyList()
        }
        return db.transactionWithResult {
            val safeDur = durationMs.coerceAtLeast(0L)
            q.markProgressCompleted(
                videoId = videoId,
                positionMs = safeDur,
                durationMs = safeDur,
                updatedAt = watchedAtMs,
                isCompleted = 1L,
            )
            if (playlistId.isNullOrBlank() || memTracksSnapshot.isEmpty()) {
                null
            } else {
                checkAndRolloverIfAllWatchedLocked(playlistId, memTracksSnapshot, watchedAtMs)
            }
        }
    }

    private fun checkAndRolloverIfAllWatchedLocked(
        playlistId: String,
        memTracks: List<InMemoryRemoteTrack>,
        nowMs: Long,
    ): PlaylistResumeState? {
        if (memTracks.isEmpty()) return null
        val (curCycle, curCompleted, cycleStartedAt) = resolveEffectiveCycleStateLocked(playlistId)
        val progressMap = q.selectAllProgress().executeAsList().associateBy { it.videoId }
        val allWatched = memTracks.all { entry ->
            isTrackPlayedInCurrentCycle(
                isPlayedInCycleFlag = 0L,
                progress = progressMap[entry.remote.videoId],
                durationSeconds = entry.remote.durationSeconds.toLong(),
                cycleStartedAtMs = cycleStartedAt,
            )
        }
        if (!allWatched) return null

        val maxProgUpdated = progressMap.values.maxOfOrNull { it.updatedAt } ?: 0L
        val effectiveNow = maxOf(nowMs, maxProgUpdated + 1L)
        val nextCycle = curCycle + 1L
        val nextCompleted = curCompleted + 1L

        memTracks.forEach { entry -> q.resetCompletedProgressByVideoId(entry.remote.videoId) }
        q.upsertPlaylistCycle(playlistId, nextCycle, nextCompleted, effectiveNow, effectiveNow)
        val first = memTracks.first().remote
        q.upsertPlaylistResume(
            playlistId = playlistId,
            videoId = first.videoId,
            trackIndex = 0L,
            positionMs = 0L,
            durationMs = first.durationSeconds.coerceAtLeast(0) * 1000L,
            currentCycle = nextCycle,
            completedCycles = nextCompleted,
            cycleStartedAt = effectiveNow,
            updatedAt = effectiveNow,
        )
        return q.getPlaylistResume(playlistId).executeAsOne()
    }

    /**
     * Implements "Bắt đầu từ đây": marks all tracks with `orderIndex < targetIndex` as completed
     * in SQLite `PlaybackProgress` (`isCompleted = 1`), unmarks `orderIndex >= targetIndex`
     * (clearing any stale watch progress), and sets [PlaylistResumeState] to `trackIndex = targetIndex`, `positionMs = 0L`.
     */
    suspend fun markAllPreviousAsWatched(
        playlistId: String,
        targetTrackId: Long,
        nowMs: Long = currentUnixMillis(),
    ): MarkPreviousWatchedResult = withContext(Dispatchers.Default) {
        val memTracks = memoryMutex.withLock { directTracksByPlaylist[playlistId]?.toList().orEmpty() }
        if (memTracks.isEmpty()) {
            error("Playlist $playlistId chưa có danh sách bài hát.")
        }
        val targetIndex = memTracks.indexOfFirst { it.stableId == targetTrackId }
        if (targetIndex < 0) {
            error("Track $targetTrackId not found in playlist $playlistId")
        }

        db.transactionWithResult {
            val (curCycle, curCompleted, rawStartedAt) = resolveEffectiveCycleStateLocked(playlistId)
            val cycleStartedAt = rawStartedAt.takeIf { it > 0L } ?: nowMs
            val existingProg = q.selectAllProgress().executeAsList().associateBy { it.videoId }

            var newlyMarkedCount = 0
            for (i in 0 until targetIndex) {
                val prev = memTracks[i].remote
                val wasPlayed = isTrackPlayedInCurrentCycle(
                    isPlayedInCycleFlag = 0L,
                    progress = existingProg[prev.videoId],
                    durationSeconds = prev.durationSeconds.toLong(),
                    cycleStartedAtMs = cycleStartedAt,
                )
                if (!wasPlayed) newlyMarkedCount++
                val durMs = (prev.durationSeconds.coerceAtLeast(0) * 1000L)
                q.upsertProgressCompleted(
                    videoId = prev.videoId,
                    positionMs = durMs,
                    durationMs = durMs,
                    updatedAt = nowMs,
                    isCompleted = 1L,
                )
            }
            for (i in targetIndex until memTracks.size) {
                q.clearProgressByVideoId(memTracks[i].remote.videoId)
            }

            q.upsertPlaylistCycle(playlistId, curCycle, curCompleted, cycleStartedAt, nowMs)
            val targetTrack = memTracks[targetIndex].remote
            val targetDurMs = (targetTrack.durationSeconds.coerceAtLeast(0) * 1000L)
            q.upsertPlaylistResume(
                playlistId = playlistId,
                videoId = targetTrack.videoId,
                trackIndex = targetIndex.toLong(),
                positionMs = 0L,
                durationMs = targetDurMs,
                currentCycle = curCycle,
                completedCycles = curCompleted,
                cycleStartedAt = cycleStartedAt,
                updatedAt = nowMs,
            )

            val savedResume = q.getPlaylistResume(playlistId).executeAsOne()
            MarkPreviousWatchedResult(
                markedCount = targetIndex,
                newlyMarkedCount = newlyMarkedCount,
                targetIndex = targetIndex,
                resumeState = savedResume,
            )
        }
    }

    suspend fun markTrackPlayed(
        track: YouTubePlaylistTrack,
        played: Boolean,
        nowMs: Long = currentUnixMillis(),
    ): Boolean = withContext(Dispatchers.Default) {
        val memTracks = memoryMutex.withLock { directTracksByPlaylist[track.playlistId]?.toList().orEmpty() }
        var rolledOver = false
        db.transaction {
            if (played) {
                val durMs = (track.durationSeconds.coerceAtLeast(0L) * 1000L)
                q.upsertProgressCompleted(
                    videoId = track.videoId,
                    positionMs = durMs,
                    durationMs = durMs,
                    updatedAt = nowMs,
                    isCompleted = 1L,
                )
                q.insertPlayHistory(
                    playlistId = track.playlistId,
                    videoId = track.videoId,
                    title = track.title,
                    artistName = track.artistName,
                    playedAt = nowMs,
                )
                if (checkAndRolloverIfAllWatchedLocked(track.playlistId, memTracks, nowMs) != null) {
                    rolledOver = true
                }
            } else {
                q.clearProgressByVideoId(track.videoId)
            }
        }
        rolledOver
    }

    suspend fun advanceToNextCycle(
        playlistId: String,
        nowMs: Long = currentUnixMillis(),
    ): PlaylistResumeState = withContext(Dispatchers.Default) {
        val memTracks = memoryMutex.withLock { directTracksByPlaylist[playlistId]?.toList().orEmpty() }
        db.transactionWithResult {
            val (curCycle, curCompleted, _) = resolveEffectiveCycleStateLocked(playlistId)
            val maxProgUpdated = q.selectAllProgress().executeAsList().maxOfOrNull { it.updatedAt } ?: 0L
            val effectiveNow = maxOf(nowMs, maxProgUpdated + 1L)
            val nextCycle = curCycle + 1L
            val nextCompleted = curCompleted + 1L
            val firstTrack = memTracks.firstOrNull()?.remote
            val firstVideoId = firstTrack?.videoId.orEmpty()
            val firstDurMs = (firstTrack?.durationSeconds ?: 0) * 1000L

            memTracks.forEach { entry -> q.resetCompletedProgressByVideoId(entry.remote.videoId) }
            q.upsertPlaylistCycle(playlistId, nextCycle, nextCompleted, effectiveNow, effectiveNow)
            q.upsertPlaylistResume(
                playlistId = playlistId,
                videoId = firstVideoId,
                trackIndex = 0L,
                positionMs = 0L,
                durationMs = firstDurMs,
                currentCycle = nextCycle,
                completedCycles = nextCompleted,
                cycleStartedAt = effectiveNow,
                updatedAt = effectiveNow,
            )
            q.getPlaylistResume(playlistId).executeAsOne()
        }
    }

    suspend fun saveResumePoint(
        playlistId: String,
        videoId: String?,
        timestamp: String?,
    ) = withContext(Dispatchers.Default) {
        if (playlistId.isBlank() || videoId.isNullOrBlank()) return@withContext
        val now = currentUnixMillis()
        val parsedSec = timestamp?.split(':')?.let { parts ->
            if (parts.size == 2) {
                (parts[0].toLongOrNull() ?: 0L) * 60L + (parts[1].toLongOrNull() ?: 0L)
            } else {
                0L
            }
        } ?: 0L
        val existing = q.getPlaylistResume(playlistId).executeAsOneOrNull()
        val (curCycle, curCompleted, startedAt) = resolveEffectiveCycleStateLocked(playlistId)
        q.upsertPlaylistResume(
            playlistId = playlistId,
            videoId = videoId,
            trackIndex = existing?.trackIndex ?: 0L,
            positionMs = (parsedSec * 1000L).coerceAtLeast(existing?.positionMs ?: 0L),
            durationMs = existing?.durationMs ?: 0L,
            currentCycle = curCycle,
            completedCycles = curCompleted,
            cycleStartedAt = startedAt,
            updatedAt = now,
        )
    }

    fun upsertPlaylistResumeSync(
        playlistId: String,
        videoId: String,
        trackIndex: Int,
        positionMs: Long,
        durationMs: Long,
        currentCycle: Int,
        completedCycles: Int,
        cycleStartedAt: Long,
    ) {
        if (playlistId.isBlank() || videoId.isBlank()) return
        val now = currentUnixMillis()
        val (dbCycle, dbCompleted, dbStartedAt) = resolveEffectiveCycleStateLocked(playlistId)
        val safeCycle = maxOf(currentCycle.toLong(), dbCycle)
        val safeCompleted = maxOf(completedCycles.toLong(), dbCompleted)
        val safeStartedAt = cycleStartedAt.takeIf { it > 0L }
            ?: dbStartedAt.takeIf { it > 0L }
            ?: now
        val safePos = positionMs.coerceAtLeast(0L)
        val safeDur = durationMs.coerceAtLeast(0L)
        q.upsertPlaylistCycle(playlistId, safeCycle, safeCompleted, safeStartedAt, now)
        q.upsertPlaylistResume(
            playlistId = playlistId,
            videoId = videoId,
            trackIndex = trackIndex.coerceAtLeast(0).toLong(),
            positionMs = safePos,
            durationMs = safeDur,
            currentCycle = safeCycle,
            completedCycles = safeCompleted,
            cycleStartedAt = safeStartedAt,
            updatedAt = now,
        )
    }

    suspend fun upsertPlaylistResume(
        playlistId: String,
        videoId: String,
        trackIndex: Int,
        positionMs: Long,
        durationMs: Long,
        currentCycle: Int = 1,
        completedCycles: Int = 0,
        cycleStartedAt: Long = 0L,
    ) = withContext(Dispatchers.Default) {
        upsertPlaylistResumeSync(
            playlistId = playlistId,
            videoId = videoId,
            trackIndex = trackIndex,
            positionMs = positionMs,
            durationMs = durationMs,
            currentCycle = currentCycle,
            completedCycles = completedCycles,
            cycleStartedAt = cycleStartedAt,
        )
    }

    suspend fun getPlaylistResume(playlistId: String): PlaylistResumeState? = withContext(Dispatchers.Default) {
        q.getPlaylistResume(playlistId).executeAsOneOrNull()
    }

    suspend fun getLatestPlaylistResume(): PlaylistResumeState? = withContext(Dispatchers.Default) {
        q.selectAllPlaylistResumes().executeAsList().firstOrNull()
    }

    suspend fun clearPlaylistResume(playlistId: String) = withContext(Dispatchers.Default) {
        q.clearPlaylistResume(playlistId)
    }

    suspend fun searchRemoteSongs(
        session: AuthSession,
        query: String,
        filter: SearchFilter = SearchFilter.SONGS,
    ): List<RemoteTrack> = client.searchSongs(session, query, filter)

    suspend fun searchCatalog(
        session: AuthSession?,
        query: String,
        filter: SearchFilter = SearchFilter.SONGS,
        continuationToken: String? = null,
    ): SearchResponse = client.searchCatalog(session, query, filter, continuationToken)

    suspend fun fetchAutocompleteSuggestions(query: String): List<String> =
        client.fetchAutocompleteSuggestions(query)

    suspend fun getRecentSearchQueries(limit: Long = 10): List<String> = withContext(Dispatchers.Default) {
        q.selectRecentSearchQueries(limit).executeAsList()
    }

    suspend fun saveSearchQuery(query: String) = withContext(Dispatchers.Default) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext
        q.upsertSearchQuery(query = trimmed, searchedAt = currentUnixMillis())
    }

    suspend fun deleteSearchQuery(query: String) = withContext(Dispatchers.Default) {
        q.deleteSearchQuery(query)
    }

    suspend fun clearSearchHistory() = withContext(Dispatchers.Default) {
        q.clearSearchHistory()
    }

    suspend fun fetchBrowseTracks(
        session: AuthSession?,
        browseId: String,
    ): Pair<String, List<RemoteTrack>> = client.fetchBrowseTracks(session, browseId)

    suspend fun fetchHomeRecommendations(session: AuthSession?): List<RemoteTrack> =
        client.fetchHomeRecommendations(session)

    suspend fun fetchHomeFeedPage(
        session: AuthSession?,
        continuationToken: String? = null,
        preferBrowseId: String = "FEwhat_to_watch",
    ) = client.fetchHomeFeedPage(
        session = session,
        continuationToken = continuationToken,
        preferBrowseId = preferBrowseId,
    )

    suspend fun fetchUpNextTracks(
        session: AuthSession?,
        videoId: String,
        playlistId: String? = null,
        limit: Int = 20,
    ): List<RemoteTrack> = client.fetchUpNextTracks(
        session = session,
        videoId = videoId,
        playlistId = playlistId,
        limit = limit,
    )

    suspend fun fetchLyrics(session: AuthSession?, videoId: String): LyricsResult =
        client.fetchLyrics(session, videoId)

    suspend fun setLikeStatus(session: AuthSession, videoId: String, liked: Boolean) =
        client.setLikeStatus(session, videoId, liked)

    suspend fun fetchPlaybackInfo(
        session: AuthSession?,
        videoId: String,
        preferMp4Audio: Boolean = false,
        videoMode: Boolean = false,
    ): PlaybackInfo = client.fetchPlaybackStream(session, videoId, preferMp4Audio, videoMode)

    suspend fun reportPlaybackStart(
        session: AuthSession?,
        playbackUrl: String?,
        cpn: String,
        cmtSeconds: Int = 0,
        userAgent: String? = null,
    ): Boolean = client.reportPlaybackStart(
        session = session,
        playbackUrl = playbackUrl,
        cpn = cpn,
        cmtSeconds = cmtSeconds,
        userAgent = userAgent ?: InnerTubeClient.DEFAULT_USER_AGENT,
    )

    suspend fun reportWatchtime(
        session: AuthSession?,
        watchtimeUrl: String?,
        cpn: String,
        startSeconds: Int,
        endSeconds: Int,
        state: String = "playing",
        lactMs: Long? = null,
        userAgent: String? = null,
    ): Boolean = client.reportWatchtime(
        session = session,
        watchtimeUrl = watchtimeUrl,
        cpn = cpn,
        startSeconds = startSeconds,
        endSeconds = endSeconds,
        state = state,
        lactMs = lactMs,
        userAgent = userAgent ?: InnerTubeClient.DEFAULT_USER_AGENT,
    )

    suspend fun fetchChapters(
        session: AuthSession?,
        videoId: String,
        fallbackDescription: String? = null,
    ): List<VideoChapter> = client.fetchChapters(session, videoId, fallbackDescription)

    suspend fun getLastYouTubeSyncAt(): Long = historyRepository.getLastYouTubeSyncAt()

    suspend fun ensureOneTimeHistoryPurgeIfNeeded(): Boolean =
        historyRepository.ensureOneTimeHistoryPurgeIfNeeded()

    fun getCachedFeHistory(): List<YouTubeHistoryItem> =
        historyRepository.getCachedFeHistory()

    fun updateCachedFeHistory(items: List<YouTubeHistoryItem>) =
        historyRepository.updateCachedFeHistory(items)

    suspend fun fetchLiveYouTubeWebHistory(
        session: AuthSession,
        maxPages: Int = 5,
    ): List<YouTubeHistoryItem> = historyRepository.fetchLiveYouTubeWebHistory(session, maxPages)

    suspend fun getOrFetchFeHistory(
        session: AuthSession?,
        forceRefresh: Boolean = false,
        maxPages: Int = 5,
    ): List<YouTubeHistoryItem> = historyRepository.getOrFetchFeHistory(session, forceRefresh, maxPages)

    suspend fun shouldAutoSyncYouTubeHistory(
        nowMs: Long = currentUnixMillis(),
        minIntervalMs: Long = HistoryRepository.AUTO_SYNC_INTERVAL_MS,
    ): Boolean = historyRepository.shouldAutoSyncYouTubeHistory(nowMs, minIntervalMs)

    suspend fun syncYouTubeWatchHistory(
        session: AuthSession,
        maxPages: Int = 100,
        syncNowMs: Long = currentUnixMillis(),
    ): Int = historyRepository.syncYouTubeWatchHistory(session, maxPages, syncNowMs)

    suspend fun mergeYouTubeHistoryItems(
        items: List<YouTubeHistoryItem>,
        syncNowMs: Long = currentUnixMillis(),
    ): Int = historyRepository.mergeYouTubeHistoryItems(items, syncNowMs)

    suspend fun recordYouTubeStartSecondsIfNewer(
        videoId: String,
        startPositionMs: Long,
        durationMs: Long,
    ) = historyRepository.recordYouTubeStartSecondsIfNewer(videoId, startPositionMs, durationMs)

    fun upsertPlaybackProgressSync(
        videoId: String,
        positionMs: Long,
        durationMs: Long,
        updatedAtMs: Long = currentUnixMillis(),
    ) = historyRepository.upsertPlaybackProgressSync(videoId, positionMs, durationMs, updatedAtMs)

    suspend fun upsertPlaybackProgress(
        videoId: String,
        positionMs: Long,
        durationMs: Long,
        updatedAtMs: Long = currentUnixMillis(),
    ) = historyRepository.upsertPlaybackProgress(videoId, positionMs, durationMs, updatedAtMs)

    suspend fun getPlaybackProgress(videoId: String): PlaybackProgress? =
        historyRepository.getPlaybackProgress(videoId)

    suspend fun getAllPlaybackProgressMap(): Map<String, PlaybackProgress> =
        historyRepository.getAllPlaybackProgressMap()

    suspend fun recordPlaybackHistoryPlay(
        track: QueueTrack,
        positionMs: Long,
        durationMs: Long,
    ) = historyRepository.recordPlaybackHistoryPlay(track, positionMs, durationMs)

    fun updatePlaybackHistoryPositionSync(
        videoId: String,
        positionMs: Long,
        durationMs: Long,
        fallbackTrack: QueueTrack? = null,
    ) = historyRepository.updatePlaybackHistoryPositionSync(videoId, positionMs, durationMs, fallbackTrack)

    suspend fun getPlaybackHistory(limit: Long = 10_000L): List<PlaybackHistory> =
        historyRepository.getPlaybackHistory(limit)

    suspend fun getUnifiedPlaybackHistory(limit: Long = 10_000L): List<PlaybackHistory> =
        historyRepository.getUnifiedPlaybackHistory(limit)

    suspend fun deletePlaybackHistoryItem(videoId: String) =
        historyRepository.deletePlaybackHistoryItem(videoId)

    suspend fun clearAllPlaybackHistory() =
        historyRepository.clearAllPlaybackHistory()

    fun saveAppPlaybackSessionSync(
        playlistId: String?,
        videoId: String,
        trackIndex: Int,
        positionMs: Long,
        durationMs: Long,
        currentCycle: Int,
        completedCycles: Int,
        cycleStartedAt: Long,
        playbackSpeed: Float,
        preGainVolume: Float,
        repeatMode: RepeatMode = RepeatMode.OFF,
        videoQuality: PlaybackQuality = PlaybackQuality.AUTO,
        queueJson: String,
    ) {
        q.upsertAppPlaybackSession(
            playlistId = playlistId,
            videoId = videoId,
            trackIndex = trackIndex.coerceAtLeast(0).toLong(),
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            currentCycle = currentCycle.coerceAtLeast(1).toLong(),
            completedCycles = completedCycles.coerceAtLeast(0).toLong(),
            cycleStartedAt = cycleStartedAt.coerceAtLeast(0L),
            playbackSpeed = playbackSpeed.coerceIn(0.5f, 2.0f).toDouble(),
            preGainVolume = preGainVolume.coerceIn(0.0f, 1.0f).toDouble(),
            repeatMode = repeatMode.name,
            videoQuality = videoQuality.key,
            queueJson = queueJson,
            updatedAt = currentUnixMillis(),
        )
    }

    suspend fun getAppPlaybackSession(): AppPlaybackSession? = withContext(Dispatchers.Default) {
        q.selectAppPlaybackSession().executeAsOneOrNull()
    }

    suspend fun savePlaybackSpeed(speed: Float) = withContext(Dispatchers.Default) {
        q.updateAppPlaybackSpeed(
            playbackSpeed = speed.coerceIn(0.5f, 2.0f).toDouble(),
            updatedAt = currentUnixMillis(),
        )
    }

    suspend fun savePreGainVolume(preGain: Float) = withContext(Dispatchers.Default) {
        q.updateAppPreGainVolume(
            preGainVolume = preGain.coerceIn(0.0f, 1.0f).toDouble(),
            updatedAt = currentUnixMillis(),
        )
    }

    suspend fun saveRepeatMode(repeatMode: RepeatMode) = withContext(Dispatchers.Default) {
        q.updateAppRepeatMode(
            repeatMode = repeatMode.name,
            updatedAt = currentUnixMillis(),
        )
    }

    suspend fun saveVideoQuality(quality: PlaybackQuality) = withContext(Dispatchers.Default) {
        q.updateAppVideoQuality(
            videoQuality = quality.key,
            updatedAt = currentUnixMillis(),
        )
    }

    suspend fun getSavedVideoQuality(): PlaybackQuality = withContext(Dispatchers.Default) {
        PlaybackQuality.fromKey(q.selectAppPlaybackSession().executeAsOneOrNull()?.videoQuality)
    }

    fun logPlaybackEventSync(
        eventType: String,
        playlistId: String? = null,
        videoId: String? = null,
        positionMs: Long = 0L,
        detail: String = "",
        maxEntries: Long = MAX_PLAYBACK_LOG_ENTRIES,
    ) {
        val safeDetail = sanitizeLogDetail(detail).take(500)
        val safeEvent = eventType.trim().ifBlank { "INFO" }.take(40)
        val now = currentUnixMillis()
        db.transaction {
            q.insertPlaybackLog(
                eventType = safeEvent,
                playlistId = playlistId?.take(120),
                videoId = videoId?.take(64),
                positionMs = positionMs.coerceAtLeast(0L),
                detail = safeDetail,
                createdAt = now,
            )
            q.trimPlaybackLog(maxEntries.coerceAtLeast(10L))
        }
    }

    suspend fun logPlaybackEvent(
        eventType: String,
        playlistId: String? = null,
        videoId: String? = null,
        positionMs: Long = 0L,
        detail: String = "",
        maxEntries: Long = MAX_PLAYBACK_LOG_ENTRIES,
    ) = withContext(Dispatchers.Default) {
        logPlaybackEventSync(eventType, playlistId, videoId, positionMs, detail, maxEntries)
    }

    suspend fun getRecentPlaybackLogs(limit: Long = 100L): List<PlaybackLog> = withContext(Dispatchers.Default) {
        q.selectRecentPlaybackLogs(limit.coerceAtLeast(1L)).executeAsList()
    }

    suspend fun clearPlaybackLogs() = withContext(Dispatchers.Default) {
        q.clearPlaybackLogs()
    }

    suspend fun importPlaylistFromUrl(
        session: AuthSession?,
        urlOrId: String,
        saveToYouTubeAccount: Boolean,
        customTitle: String? = null,
        privacy: PlaylistPrivacy = PlaylistPrivacy.PRIVATE,
    ): Triple<String, String, Int> {
        val activeSession = session
            ?: error("Vui lòng đăng nhập tài khoản Google / YouTube Music để thao tác với playlist YouTube.")
        val (fetchedTitle, remoteTracks) = client.fetchPlaylistForImport(activeSession, urlOrId)
        val finalTitle = customTitle?.trim()?.takeIf { it.isNotBlank() } ?: fetchedTitle
        return if (saveToYouTubeAccount) {
            val newId = createAndSyncPlaylist(
                session = activeSession,
                title = finalTitle,
                description = "Imported via YCube Music",
                privacy = privacy,
                initialTracks = remoteTracks,
            )
            Triple(newId, finalTitle, remoteTracks.size)
        } else {
            val playlistId = InnerTubeClient.extractPlaylistIdFromUrl(urlOrId) ?: currentUnixMillis().toString()
            memoryMutex.withLock {
                directPlaylists[playlistId] = RemotePlaylist(
                    id = playlistId,
                    title = finalTitle,
                    trackCountHint = remoteTracks.size,
                    thumbnailUrl = remoteTracks.firstOrNull()?.thumbnailUrl,
                    isEditable = false,
                )
                directTracksByPlaylist[playlistId] = remoteTracks.map { rt ->
                    InMemoryRemoteTrack(
                        stableId = allocateStableId(playlistId, rt.videoId, rt.setVideoId),
                        remote = rt,
                    )
                }
            }
            Triple(playlistId, finalTitle, remoteTracks.size)
        }
    }

    suspend fun addRemoteTrackToPlaylist(
        session: AuthSession,
        targetPlaylistId: String,
        track: RemoteTrack,
    ) {
        client.addTracksToPlaylist(session, targetPlaylistId, listOf(track.videoId))
        runCatching { fetchDirectPlaylistTracks(session, targetPlaylistId) }
    }

    suspend fun pushTracksToPlaylist(
        sourcePlaylistId: String,
        targetPlaylistId: String,
        trackIds: Set<Long>,
        session: AuthSession?,
    ): Int {
        val activeSession = session
            ?: error("Vui lòng đăng nhập YouTube Music để thêm bài vào playlist.")
        val selected = getTracks(sourcePlaylistId).filter { it.id in trackIds }
        if (selected.isEmpty()) return 0

        val existingTargetVids = getTracks(targetPlaylistId).map { it.videoId }.toSet()
        val toAdd = selected.filter { it.videoId !in existingTargetVids }
        if (toAdd.isEmpty()) return 0

        client.addTracksToPlaylist(activeSession, targetPlaylistId, toAdd.map { it.videoId })
        runCatching { fetchDirectPlaylistTracks(activeSession, targetPlaylistId) }
        return toAdd.size
    }

    suspend fun createAndSyncPlaylist(
        session: AuthSession?,
        title: String,
        description: String = "",
        privacy: PlaylistPrivacy = PlaylistPrivacy.PRIVATE,
        initialTracks: List<RemoteTrack> = emptyList(),
    ): String {
        val activeSession = session
            ?: error("Vui lòng đăng nhập YouTube Music để tạo playlist mới trên YouTube.")
        val playlistId = client.createPlaylist(
            session = activeSession,
            title = title,
            description = description,
            privacy = privacy,
            videoIds = initialTracks.map { it.videoId },
        )
        memoryMutex.withLock {
            directPlaylists[playlistId] = RemotePlaylist(
                id = playlistId,
                title = title,
                trackCountHint = initialTracks.size,
                thumbnailUrl = initialTracks.firstOrNull()?.thumbnailUrl,
                isEditable = true,
            )
            directTracksByPlaylist[playlistId] = initialTracks.map { rt ->
                InMemoryRemoteTrack(
                    stableId = allocateStableId(playlistId, rt.videoId, rt.setVideoId),
                    remote = rt,
                )
            }
        }
        runCatching { fetchDirectLibraryPlaylists(activeSession) }
        if (initialTracks.isNotEmpty()) {
            runCatching { fetchDirectPlaylistTracks(activeSession, playlistId) }
        }
        return playlistId
    }

    /**
     * Explicit Delete (only invoked after 2-layer confirmation dialog).
     * Removes selected tracks directly on YouTube Music (via `setVideoId`) and updates in-memory view.
     */
    suspend fun deleteTracksExplicit(
        playlistId: String,
        trackIds: Set<Long>,
        session: AuthSession?,
    ): Int {
        if (trackIds.isEmpty()) return 0
        val activeSession = session
            ?: error("Vui lòng đăng nhập YouTube Music trước khi xóa bài khỏi playlist gốc.")

        var targetTracks = getTracks(playlistId).filter { it.id in trackIds }
        if (targetTracks.isEmpty()) return 0

        if (targetTracks.any { it.setVideoId.isNullOrBlank() }) {
            val targetVideoIds = targetTracks.map { it.videoId }.toSet()
            fetchDirectPlaylistTracks(activeSession, playlistId)
            targetTracks = getTracks(playlistId)
                .filter { it.id in trackIds || it.videoId in targetVideoIds }
        }

        val removeItems = targetTracks.mapNotNull { t ->
            val svid = t.setVideoId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            RemoveTrackItem(videoId = t.videoId, setVideoId = svid)
        }
        if (removeItems.isEmpty()) {
            error("Không tìm thấy setVideoId của bài hát để xóa trên YouTube Music. Hãy kéo để tải lại rồi thử lại.")
        }
        client.removeTracksFromPlaylist(activeSession, playlistId, removeItems)

        val deletedIds = targetTracks.map { it.id }.toSet()
        val deletedVideoIds = targetTracks.map { it.videoId }.toSet()
        memoryMutex.withLock {
            val current = directTracksByPlaylist[playlistId].orEmpty()
            val remaining = current.filterNot { it.stableId in deletedIds || it.remote.videoId in deletedVideoIds }
            directTracksByPlaylist[playlistId] = remaining
            directPlaylists[playlistId]?.let { pl ->
                directPlaylists[playlistId] = pl.copy(trackCountHint = remaining.size)
            }
        }
        withContext(Dispatchers.Default) {
            val resume = q.getPlaylistResume(playlistId).executeAsOneOrNull()
            if (resume != null && resume.videoId in deletedVideoIds) {
                q.clearPlaylistResume(playlistId)
            }
        }
        return targetTracks.size
    }

    /**
     * Explicit Delete (only invoked after 2-layer confirmation dialog).
     * Deletes an entire playlist from YouTube Music and cleans its cycle/resume metadata.
     */
    suspend fun deletePlaylistExplicit(
        playlistId: String,
        session: AuthSession?,
    ) {
        val activeSession = session
            ?: error("Vui lòng đăng nhập YouTube Music trước khi xóa playlist gốc.")
        client.deletePlaylist(activeSession, playlistId)
        memoryMutex.withLock {
            directTracksByPlaylist.remove(playlistId)
            directPlaylists.remove(playlistId)
        }
        withContext(Dispatchers.Default) {
            db.transaction {
                q.clearPlaylistResume(playlistId)
                q.deletePlaylistCycle(playlistId)
            }
        }
    }

    companion object {
        const val MAX_PLAYBACK_LOG_ENTRIES = 500L

        internal fun sanitizeLogDetail(raw: String): String {
            return raw
                .replace(Regex("""(?i)(SAPISID|HSID|SSID|SID|APISID|Cookie|Authorization)\s*[=:]\s*[^;\s]+"""), "$1=[REDACTED]")
        }
    }
}
