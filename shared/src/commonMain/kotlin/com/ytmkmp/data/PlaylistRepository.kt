package com.ytmkmp.data

import androidx.compose.runtime.Immutable
import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.LyricsResult
import com.ytmkmp.api.PlaybackInfo
import com.ytmkmp.api.PlaylistPrivacy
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
import com.ytmkmp.db.PlaylistEntity
import com.ytmkmp.db.PlaylistResumeState
import com.ytmkmp.db.TrackEntity
import com.ytmkmp.db.YtmDatabase
import com.ytmkmp.player.QueueTrack
import com.ytmkmp.player.RepeatMode
import com.ytmkmp.player.isTrackPlayedInCurrentCycle
import com.ytmkmp.player.shouldAutoResumeProgress
import com.ytmkmp.shuffle.ShuffleEngine
import com.ytmkmp.shuffle.ShufflePlanResult
import com.ytmkmp.shuffle.ShuffleRuleConfig
import com.ytmkmp.shuffle.ShuffleTrackCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Immutable
data class PlaylistStats(
    val playlist: PlaylistEntity,
    val totalTracks: Int,
    val playedTracks: Int,
    val resumeState: PlaylistResumeState? = null,
    val resumeTrackTitle: String? = null,
    val thumbnailUrl: String? = null,
)

@Immutable
data class SyncShuffleResult(
    val shufflePlan: ShufflePlanResult,
    val syncedToRemote: Boolean,
    val remoteMoves: Int,
)

@Immutable
data class MarkPreviousWatchedResult(
    val markedCount: Int,
    val newlyMarkedCount: Int,
    val targetIndex: Int,
    val resumeState: PlaylistResumeState,
)

class PlaylistRepository(
    private val db: YtmDatabase,
    private val client: InnerTubeClient = InnerTubeClient(),
) {
    private val q = db.ytmDatabaseQueries
    val historyRepository: HistoryRepository = HistoryRepository(db, client)

    suspend fun getAllPlaylistsWithStats(): List<PlaylistStats> = withContext(Dispatchers.Default) {
        val resumeMap = q.selectAllPlaylistResumes().executeAsList().associateBy { it.playlistId }
        val progressMap = q.selectAllProgress().executeAsList().associateBy { it.videoId }
        q.selectAllPlaylists().executeAsList().map { pl ->
            val tracks = q.selectTracksByPlaylist(pl.id).executeAsList()
            val resume = resumeMap[pl.id]
            val cycleStartedAt = resume?.cycleStartedAt?.takeIf { it > 0L } ?: pl.cycleStartedAt
            val resumeTitle = resume?.let { r ->
                tracks.firstOrNull { it.videoId == r.videoId }?.title
                    ?: tracks.getOrNull(r.trackIndex.toInt())?.title
            }
            val coverVid = (resume?.videoId ?: tracks.firstOrNull()?.videoId)
                ?.takeIf { it.isNotBlank() && !it.startsWith("d") }
            PlaylistStats(
                playlist = pl,
                totalTracks = tracks.size,
                playedTracks = tracks.count { track ->
                    isTrackPlayedInCurrentCycle(
                        isPlayedInCycleFlag = track.isPlayedInCycle,
                        progress = progressMap[track.videoId],
                        durationSeconds = track.durationSeconds,
                        cycleStartedAtMs = cycleStartedAt,
                    )
                },
                resumeState = resume,
                resumeTrackTitle = resumeTitle,
                thumbnailUrl = coverVid?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" },
            )
        }
    }

    suspend fun getPlaylistById(playlistId: String): PlaylistEntity? = withContext(Dispatchers.Default) {
        q.selectPlaylistById(playlistId).executeAsOneOrNull()
    }

    suspend fun getTracks(playlistId: String): List<TrackEntity> = withContext(Dispatchers.Default) {
        q.selectTracksByPlaylist(playlistId).executeAsList()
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

    suspend fun syncLibraryFromYouTube(session: AuthSession): Int {
        val remotePlaylists = client.fetchLibraryPlaylists(session)
        var syncedCount = 0
        var firstError: Throwable? = null
        for (remotePl in remotePlaylists) {
            runCatching {
                val (resolvedTitle, tracks) = client.fetchPlaylistTracks(session, remotePl.id)
                upsertRemotePlaylist(
                    playlistId = remotePl.id,
                    title = resolvedTitle.ifBlank { remotePl.title },
                    remoteTracks = tracks,
                    isEditable = remotePl.isEditable,
                )
                syncedCount++
            }.onFailure { err ->
                if (firstError == null) firstError = err
            }
        }
        if (remotePlaylists.isNotEmpty() && syncedCount == 0 && firstError != null) {
            throw firstError!!
        }
        return syncedCount
    }

    suspend fun syncSinglePlaylist(session: AuthSession, playlistId: String) {
        val existingEditable = withContext(Dispatchers.Default) {
            q.selectPlaylistById(playlistId).executeAsOneOrNull()?.isEditable != 0L
        }
        val (title, tracks) = client.fetchPlaylistTracks(session, playlistId)
        upsertRemotePlaylist(playlistId, title, tracks, isEditable = existingEditable)
    }

    private suspend fun upsertRemotePlaylist(
        playlistId: String,
        title: String,
        remoteTracks: List<RemoteTrack>,
        isEditable: Boolean = true,
    ) = withContext(Dispatchers.Default) {
        val now = currentUnixMillis()
        db.transaction {
            val existingPl = q.selectPlaylistById(playlistId).executeAsOneOrNull()
            q.upsertPlaylist(
                id = playlistId,
                title = title,
                currentCycle = existingPl?.currentCycle ?: 1L,
                completedCycles = existingPl?.completedCycles ?: 0L,
                cycleStartedAt = existingPl?.cycleStartedAt?.takeIf { it > 0L } ?: now,
                lastTrackId = existingPl?.lastTrackId,
                lastTimestamp = existingPl?.lastTimestamp,
                lastSyncedAt = now,
                isEditable = if (isEditable) 1L else 0L,
            )

            val existingTracks = q.selectTracksByPlaylist(playlistId).executeAsList()
            val bySetId = existingTracks.mapNotNull { t -> t.setVideoId?.let { it to t } }.toMap()
            val byVideoId = existingTracks.groupBy { it.videoId }.mapValues { it.value.toMutableList() }
            val matchedIds = mutableSetOf<Long>()

            remoteTracks.forEachIndexed { idx, rt ->
                val matched: TrackEntity? = rt.setVideoId?.let { bySetId[it] }
                    ?: byVideoId[rt.videoId]?.firstOrNull { it.id !in matchedIds }

                if (matched != null) {
                    matchedIds += matched.id
                    q.updateTrackFromSync(
                        setVideoId = rt.setVideoId,
                        title = rt.title,
                        artistName = rt.artistName,
                        duration = rt.duration,
                        durationSeconds = rt.durationSeconds.toLong(),
                        position = idx.toLong(),
                        id = matched.id,
                    )
                } else {
                    q.insertTrack(
                        playlistId = playlistId,
                        videoId = rt.videoId,
                        setVideoId = rt.setVideoId,
                        title = rt.title,
                        artistName = rt.artistName,
                        duration = rt.duration,
                        durationSeconds = rt.durationSeconds.toLong(),
                        position = idx.toLong(),
                        isPlayedInCycle = 0L,
                        playCount = 0L,
                        lastPlayedAt = 0L,
                    )
                }
            }

            for (old in existingTracks) {
                if (old.id !in matchedIds) {
                    q.deleteTrackById(old.id)
                }
            }
        }
    }

    /**
     * Strict Read-Only Mode: Shuffle runs 100% locally on SQLite.
     * Never calls YouTube Music API to reorder or overwrite original playlists.
     */
    suspend fun smartShuffleLocal(
        playlistId: String,
    ): SyncShuffleResult {
        val rules = getShuffleRules()
        val plan = withContext(Dispatchers.Default) {
            val playlist = q.selectPlaylistById(playlistId).executeAsOneOrNull()
                ?: error("Playlist $playlistId not found")
            val tracks = q.selectTracksByPlaylist(playlistId).executeAsList()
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
            val existingResume = q.getPlaylistResume(playlistId).executeAsOneOrNull()
            val tracksById = tracks.associateBy { it.id }
            db.transaction {
                val (cycle, completed, startedAt) = if (result.cycleRolledOver) {
                    val nextCycle = playlist.currentCycle + 1L
                    val nextCompleted = playlist.completedCycles + 1L
                    q.updatePlaylistCycle(nextCycle, nextCompleted, now, playlistId)
                    q.resetPlaylistCyclePlayed(playlistId)
                    Triple(nextCycle, nextCompleted, now)
                } else {
                    val curCycle = maxOf(playlist.currentCycle, existingResume?.currentCycle ?: 1L)
                    val curCompleted = maxOf(playlist.completedCycles, existingResume?.completedCycles ?: 0L)
                    val curStartedAt = existingResume?.cycleStartedAt?.takeIf { it > 0L }
                        ?: playlist.cycleStartedAt.takeIf { it > 0L }
                        ?: now
                    Triple(curCycle, curCompleted, curStartedAt)
                }
                result.orderedTracks.forEachIndexed { idx, candidate ->
                    q.updateTrackPosition(idx.toLong(), candidate.id)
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
                        updatedAt = now,
                    )
                    q.updatePlaylistResume(firstCandidate.videoId, "00:00", playlistId)
                }
            }
            result
        }

        return SyncShuffleResult(
            shufflePlan = plan,
            syncedToRemote = false,
            remoteMoves = 0,
        )
    }

    fun markTrackWatchedInCycleSync(
        trackId: Long,
        watchedAtMs: Long = currentUnixMillis(),
    ): Boolean {
        if (trackId < 0L) return false
        q.markTrackWatchedInCycle(lastPlayedAt = watchedAtMs, id = trackId)
        return true
    }

    fun markTrackWatchedAndCheckRolloverSync(
        playlistId: String?,
        trackId: Long,
        watchedAtMs: Long = currentUnixMillis(),
    ): PlaylistResumeState? {
        if (trackId < 0L) return null
        return db.transactionWithResult {
            q.markTrackWatchedInCycle(lastPlayedAt = watchedAtMs, id = trackId)
            if (playlistId.isNullOrBlank()) {
                null
            } else {
                checkAndRolloverIfAllWatchedLocked(playlistId, watchedAtMs)
            }
        }
    }

    private fun checkAndRolloverIfAllWatchedLocked(
        playlistId: String,
        nowMs: Long,
    ): PlaylistResumeState? {
        val pl = q.selectPlaylistById(playlistId).executeAsOneOrNull() ?: return null
        val allTracks = q.selectTracksByPlaylist(playlistId).executeAsList()
        if (allTracks.isEmpty()) return null

        val existingResume = q.getPlaylistResume(playlistId).executeAsOneOrNull()
        val cycleStartedAt = existingResume?.cycleStartedAt?.takeIf { it > 0L } ?: pl.cycleStartedAt
        val progressMap = q.selectAllProgress().executeAsList().associateBy { it.videoId }
        val allWatched = allTracks.all { t ->
            isTrackPlayedInCurrentCycle(
                isPlayedInCycleFlag = t.isPlayedInCycle,
                progress = progressMap[t.videoId],
                durationSeconds = t.durationSeconds,
                cycleStartedAtMs = cycleStartedAt,
            )
        }
        if (!allWatched) return null

        val maxProgUpdated = progressMap.values.maxOfOrNull { it.updatedAt } ?: 0L
        val effectiveNow = maxOf(nowMs, maxProgUpdated + 1L)
        val curCycle = maxOf(pl.currentCycle, existingResume?.currentCycle ?: 1L)
        val curCompleted = maxOf(pl.completedCycles, existingResume?.completedCycles ?: 0L)
        val nextCycle = curCycle + 1L
        val nextCompleted = curCompleted + 1L

        q.updatePlaylistCycle(nextCycle, nextCompleted, effectiveNow, playlistId)
        q.resetPlaylistCyclePlayed(playlistId)
        val first = allTracks.first()
        q.upsertPlaylistResume(
            playlistId = playlistId,
            videoId = first.videoId,
            trackIndex = 0L,
            positionMs = 0L,
            durationMs = first.durationSeconds * 1000L,
            currentCycle = nextCycle,
            completedCycles = nextCompleted,
            cycleStartedAt = effectiveNow,
            updatedAt = effectiveNow,
        )
        return q.getPlaylistResume(playlistId).executeAsOne()
    }

    /**
     * Implements "Bắt đầu từ đây": marks all tracks with `orderIndex < targetIndex` as watched
     * (`isPlayedInCycle = 1`), unmarks `orderIndex >= targetIndex` (clearing any stale watch
     * progress in current cycle), and sets [PlaylistResumeState] to `trackIndex = targetIndex`, `positionMs = 0L`.
     */
    suspend fun markAllPreviousAsWatched(
        playlistId: String,
        targetTrackId: Long,
        nowMs: Long = currentUnixMillis(),
    ): MarkPreviousWatchedResult = withContext(Dispatchers.Default) {
        db.transactionWithResult {
            val pl = q.selectPlaylistById(playlistId).executeAsOneOrNull()
                ?: error("Playlist $playlistId not found")
            val tracks = q.selectTracksByPlaylist(playlistId).executeAsList()
            val targetIndex = tracks.indexOfFirst { it.id == targetTrackId }
            if (targetIndex < 0) {
                error("Track $targetTrackId not found in playlist $playlistId")
            }

            val existingResume = q.getPlaylistResume(playlistId).executeAsOneOrNull()
            val curCycle = maxOf(pl.currentCycle, existingResume?.currentCycle ?: 1L)
            val curCompleted = maxOf(pl.completedCycles, existingResume?.completedCycles ?: 0L)
            val cycleStartedAt = existingResume?.cycleStartedAt?.takeIf { it > 0L }
                ?: pl.cycleStartedAt.takeIf { it > 0L }
                ?: nowMs

            var newlyMarkedCount = 0
            for (i in 0 until targetIndex) {
                val prev = tracks[i]
                if (prev.isPlayedInCycle == 0L) {
                    newlyMarkedCount++
                }
                q.markTrackWatchedInCycle(lastPlayedAt = nowMs, id = prev.id)
            }
            for (i in targetIndex until tracks.size) {
                val keepUnwatched = tracks[i]
                q.markTrackPlayed(
                    isPlayedInCycle = 0L,
                    playCount = 0L,
                    lastPlayedAt = keepUnwatched.lastPlayedAt,
                    id = keepUnwatched.id,
                )
                q.clearProgressByVideoId(keepUnwatched.videoId)
            }

            val targetTrack = tracks[targetIndex]
            val targetDurMs = (targetTrack.durationSeconds.coerceAtLeast(0L) * 1000L)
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
            q.updatePlaylistResume(targetTrack.videoId, "00:00", playlistId)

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
        track: TrackEntity,
        played: Boolean,
        nowMs: Long = currentUnixMillis(),
    ): Boolean = withContext(Dispatchers.Default) {
        val now = nowMs
        var rolledOver = false
        db.transaction {
            val shouldIncrementPlayCount = played && track.isPlayedInCycle == 0L
            q.markTrackPlayed(
                isPlayedInCycle = if (played) 1L else 0L,
                playCount = if (shouldIncrementPlayCount) 1L else 0L,
                lastPlayedAt = if (played) now else track.lastPlayedAt,
                id = track.id,
            )
            if (played) {
                q.insertPlayHistory(
                    playlistId = track.playlistId,
                    videoId = track.videoId,
                    title = track.title,
                    artistName = track.artistName,
                    playedAt = now,
                )
                val pl = q.selectPlaylistById(track.playlistId).executeAsOneOrNull()
                if (pl?.lastTrackId == track.videoId) {
                    q.updatePlaylistResume(null, null, track.playlistId)
                }
                if (checkAndRolloverIfAllWatchedLocked(track.playlistId, now) != null) {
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
        db.transactionWithResult {
            val pl = q.selectPlaylistById(playlistId).executeAsOneOrNull()
                ?: error("Playlist $playlistId not found")
            val existingResume = q.getPlaylistResume(playlistId).executeAsOneOrNull()
            val tracks = q.selectTracksByPlaylist(playlistId).executeAsList()
            val maxProgUpdated = q.selectAllProgress().executeAsList().maxOfOrNull { it.updatedAt } ?: 0L
            val effectiveNow = maxOf(nowMs, maxProgUpdated + 1L)
            val curCycle = maxOf(pl.currentCycle, existingResume?.currentCycle ?: 1L)
            val curCompleted = maxOf(pl.completedCycles, existingResume?.completedCycles ?: 0L)
            val nextCycle = curCycle + 1L
            val nextCompleted = curCompleted + 1L
            val firstTrack = tracks.firstOrNull()
            val firstVideoId = firstTrack?.videoId.orEmpty()
            val firstDurMs = (firstTrack?.durationSeconds ?: 0L) * 1000L

            q.updatePlaylistCycle(nextCycle, nextCompleted, effectiveNow, playlistId)
            q.resetPlaylistCyclePlayed(playlistId)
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
        q.updatePlaylistResume(videoId, timestamp, playlistId)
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
        val existing = q.getPlaylistResume(playlistId).executeAsOneOrNull()
        val pl = q.selectPlaylistById(playlistId).executeAsOneOrNull()
        val safeCycle = maxOf(currentCycle.toLong(), existing?.currentCycle ?: 1L, pl?.currentCycle ?: 1L)
        val safeCompleted = maxOf(completedCycles.toLong(), existing?.completedCycles ?: 0L, pl?.completedCycles ?: 0L)
        val safeStartedAt = cycleStartedAt.takeIf { it > 0L }
            ?: existing?.cycleStartedAt?.takeIf { it > 0L }
            ?: pl?.cycleStartedAt?.takeIf { it > 0L }
            ?: now
        val safePos = positionMs.coerceAtLeast(0L)
        val safeDur = durationMs.coerceAtLeast(0L)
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
        if (pl != null) {
            val sec = (safePos / 1000L).toInt().coerceAtLeast(0)
            val mmSs = "${(sec / 60).toString().padStart(2, '0')}:${(sec % 60).toString().padStart(2, '0')}"
            q.updatePlaylistResume(videoId, mmSs, playlistId)
        }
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
        db.transaction {
            q.clearPlaylistResume(playlistId)
            q.updatePlaylistResume(null, null, playlistId)
        }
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
            preGainVolume = preGainVolume.coerceIn(0.02f, 1.0f).toDouble(),
            repeatMode = repeatMode.name,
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
            preGainVolume = preGain.coerceIn(0.02f, 1.0f).toDouble(),
            updatedAt = currentUnixMillis(),
        )
    }

    suspend fun saveRepeatMode(repeatMode: RepeatMode) = withContext(Dispatchers.Default) {
        q.updateAppRepeatMode(
            repeatMode = repeatMode.name,
            updatedAt = currentUnixMillis(),
        )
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
        val (fetchedTitle, remoteTracks) = client.fetchPlaylistForImport(session, urlOrId)
        val finalTitle = customTitle?.trim()?.takeIf { it.isNotBlank() } ?: fetchedTitle

        return if (saveToYouTubeAccount) {
            val activeSession = session
                ?: error("Vui lòng đăng nhập tài khoản Google / YouTube Music để tạo bản sao lên tài khoản cá nhân.")
            val newId = createAndSyncPlaylist(
                session = activeSession,
                title = finalTitle,
                description = "Imported via YCube Music",
                privacy = privacy,
                initialTracks = remoteTracks,
            )
            Triple(newId, finalTitle, remoteTracks.size)
        } else {
            val sourceId = InnerTubeClient.extractPlaylistIdFromUrl(urlOrId) ?: currentUnixMillis().toString()
            val localId = "LOCAL_${sourceId}_${currentUnixMillis()}"
            upsertRemotePlaylist(localId, finalTitle, remoteTracks)
            Triple(localId, finalTitle, remoteTracks.size)
        }
    }

    private fun isLocalOnlyPlaylist(playlistId: String): Boolean =
        playlistId.startsWith("DEMO_") || playlistId.startsWith("LOCAL_")

    suspend fun addRemoteTrackToPlaylist(
        session: AuthSession,
        targetPlaylistId: String,
        track: RemoteTrack,
    ) {
        if (!isLocalOnlyPlaylist(targetPlaylistId)) {
            client.addTracksToPlaylist(session, targetPlaylistId, listOf(track.videoId))
            runCatching { syncSinglePlaylist(session, targetPlaylistId) }
                .onFailure {
                    insertTracksLocally(targetPlaylistId, listOf(track))
                }
        } else {
            insertTracksLocally(targetPlaylistId, listOf(track))
        }
    }

    private suspend fun insertTracksLocally(
        playlistId: String,
        tracks: List<RemoteTrack>,
    ) = withContext(Dispatchers.Default) {
        val basePos = q.selectTracksByPlaylist(playlistId).executeAsList().size
        db.transaction {
            tracks.forEachIndexed { idx, rt ->
                q.insertTrack(
                    playlistId = playlistId,
                    videoId = rt.videoId,
                    setVideoId = rt.setVideoId,
                    title = rt.title,
                    artistName = rt.artistName,
                    duration = rt.duration,
                    durationSeconds = rt.durationSeconds.toLong(),
                    position = (basePos + idx).toLong(),
                    isPlayedInCycle = 0L,
                    playCount = 0L,
                    lastPlayedAt = 0L,
                )
            }
        }
    }

    suspend fun pushTracksToPlaylist(
        sourcePlaylistId: String,
        targetPlaylistId: String,
        trackIds: Set<Long>,
        session: AuthSession?,
    ): Int {
        val selected = withContext(Dispatchers.Default) {
            q.selectTracksByPlaylist(sourcePlaylistId).executeAsList().filter { it.id in trackIds }
        }
        if (selected.isEmpty()) return 0

        val existingTargetVids = withContext(Dispatchers.Default) {
            q.selectTracksByPlaylist(targetPlaylistId).executeAsList().map { it.videoId }.toSet()
        }
        val toAdd = selected.filter { it.videoId !in existingTargetVids }
        if (toAdd.isEmpty()) return 0

        if (session != null && !isLocalOnlyPlaylist(targetPlaylistId)) {
            client.addTracksToPlaylist(session, targetPlaylistId, toAdd.map { it.videoId })
        }

        withContext(Dispatchers.Default) {
            val basePos = q.selectTracksByPlaylist(targetPlaylistId).executeAsList().size
            db.transaction {
                toAdd.forEachIndexed { idx, src ->
                    q.insertTrack(
                        playlistId = targetPlaylistId,
                        videoId = src.videoId,
                        setVideoId = null,
                        title = src.title,
                        artistName = src.artistName,
                        duration = src.duration,
                        durationSeconds = src.durationSeconds,
                        position = (basePos + idx).toLong(),
                        isPlayedInCycle = 0L,
                        playCount = 0L,
                        lastPlayedAt = 0L,
                    )
                }
            }
        }
        return toAdd.size
    }

    suspend fun createAndSyncPlaylist(
        session: AuthSession?,
        title: String,
        description: String = "",
        privacy: PlaylistPrivacy = PlaylistPrivacy.PRIVATE,
        initialTracks: List<RemoteTrack> = emptyList(),
    ): String {
        val playlistId = if (session != null) {
            client.createPlaylist(
                session = session,
                title = title,
                description = description,
                privacy = privacy,
                videoIds = initialTracks.map { it.videoId },
            )
        } else {
            "DEMO_${currentUnixMillis()}"
        }
        upsertRemotePlaylist(playlistId, title, initialTracks)
        if (session != null && initialTracks.isNotEmpty()) {
            runCatching {
                val (remoteTitle, remoteTracks) = client.fetchPlaylistTracks(session, playlistId)
                if (remoteTracks.isNotEmpty()) {
                    upsertRemotePlaylist(playlistId, remoteTitle.ifBlank { title }, remoteTracks)
                }
            }
        }
        return playlistId
    }

    /**
     * Explicit Delete (only invoked after 2-layer confirmation dialog).
     * Removes selected tracks from YouTube Music (via setVideoId) and updates local SQLite.
     */
    suspend fun deleteTracksExplicit(
        playlistId: String,
        trackIds: Set<Long>,
        session: AuthSession?,
    ): Int {
        if (trackIds.isEmpty()) return 0
        var targetTracks = withContext(Dispatchers.Default) {
            q.selectTracksByPlaylist(playlistId).executeAsList().filter { it.id in trackIds }
        }
        if (targetTracks.isEmpty()) return 0

        if (!isLocalOnlyPlaylist(playlistId)) {
            val activeSession = session
                ?: error("Vui lòng đăng nhập YouTube Music trước khi xóa bài khỏi playlist gốc.")

            if (targetTracks.any { it.setVideoId.isNullOrBlank() }) {
                val targetVideoIds = targetTracks.map { it.videoId }.toSet()
                syncSinglePlaylist(activeSession, playlistId)
                targetTracks = withContext(Dispatchers.Default) {
                    q.selectTracksByPlaylist(playlistId).executeAsList()
                        .filter { it.id in trackIds || it.videoId in targetVideoIds }
                }
            }

            val removeItems = targetTracks.mapNotNull { t ->
                val svid = t.setVideoId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                RemoveTrackItem(videoId = t.videoId, setVideoId = svid)
            }
            if (removeItems.isEmpty()) {
                error("Không tìm thấy setVideoId của bài hát để xóa trên YouTube Music. Hãy bấm Sync lại rồi thử lại.")
            }
            client.removeTracksFromPlaylist(activeSession, playlistId, removeItems)
        }

        val deletedIds = targetTracks.map { it.id }.toSet()
        val deletedVideoIds = targetTracks.map { it.videoId }.toSet()
        withContext(Dispatchers.Default) {
            db.transaction {
                for (id in deletedIds) {
                    q.deleteTrackById(id)
                }
                val pl = q.selectPlaylistById(playlistId).executeAsOneOrNull()
                if (pl?.lastTrackId != null && pl.lastTrackId in deletedVideoIds) {
                    q.updatePlaylistResume(null, null, playlistId)
                }
                val resume = q.getPlaylistResume(playlistId).executeAsOneOrNull()
                if (resume != null && resume.videoId in deletedVideoIds) {
                    q.clearPlaylistResume(playlistId)
                }
                val remaining = q.selectTracksByPlaylist(playlistId).executeAsList()
                remaining.forEachIndexed { idx, t ->
                    q.updateTrackPosition(idx.toLong(), t.id)
                }
            }
        }
        return targetTracks.size
    }

    /**
     * Explicit Delete (only invoked after 2-layer confirmation dialog).
     * Deletes an entire playlist from YouTube Music and removes it from local SQLite.
     */
    suspend fun deletePlaylistExplicit(
        playlistId: String,
        session: AuthSession?,
    ) {
        if (!isLocalOnlyPlaylist(playlistId)) {
            val activeSession = session
                ?: error("Vui lòng đăng nhập YouTube Music trước khi xóa playlist gốc.")
            client.deletePlaylist(activeSession, playlistId)
        }
        withContext(Dispatchers.Default) {
            db.transaction {
                q.clearPlaylistResume(playlistId)
                q.deleteTracksByPlaylist(playlistId)
                q.deletePlaylistById(playlistId)
            }
        }
    }

    suspend fun seedDemoDataIfEmpty() = withContext(Dispatchers.Default) {
        if (q.selectAllPlaylists().executeAsList().isNotEmpty()) return@withContext
        val now = currentUnixMillis()
        db.transaction {
            q.upsertPlaylist("DEMO_FOCUS", "Late Night Coding", 1L, 0L, now, null, null, now, 1L)
            q.upsertPlaylist("DEMO_VAULT", "Curated Favorites", 1L, 0L, now, null, null, now, 1L)

            val demoTracks = listOf(
                Triple("d1", "Aruarian Dance", "Nujabes"),
                Triple("d2", "Feather", "Nujabes"),
                Triple("d3", "Resonance", "HOME"),
                Triple("d4", "Pyxis", "HOME"),
                Triple("d5", "Dayvan Cowboy", "Boards of Canada"),
                Triple("d6", "Roygbiv", "Boards of Canada"),
                Triple("d7", "Awake", "Tycho"),
                Triple("d8", "Voyager", "Daft Punk"),
            )
            demoTracks.forEachIndexed { idx, (vid, title, artist) ->
                q.insertTrack(
                    playlistId = "DEMO_FOCUS",
                    videoId = vid,
                    setVideoId = "set_$vid",
                    title = title,
                    artistName = artist,
                    duration = "3:45",
                    durationSeconds = 225L,
                    position = idx.toLong(),
                    isPlayedInCycle = 0L,
                    playCount = 0L,
                    lastPlayedAt = 0L,
                )
            }
            q.insertTrack("DEMO_VAULT", "v1", "set_v1", "Time", "Hans Zimmer", "4:35", 275L, 0L, 0L, 0L, 0L)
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
