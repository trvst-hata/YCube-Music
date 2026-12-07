package com.ytmkmp.data

import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.YouTubeHistoryItem
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.auth.currentUnixMillis
import com.ytmkmp.auth.mergeSessionWithLiveCookies
import com.ytmkmp.auth.readLivePlatformYouTubeCookies
import com.ytmkmp.db.PlaybackHistory
import com.ytmkmp.db.PlaybackProgress
import com.ytmkmp.db.TrackEntity
import com.ytmkmp.db.YtmDatabase
import com.ytmkmp.player.QueueTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/**
 * Interleaves items from YouTube Music (`FEmusic_history`) and YouTube Web (`FEhistory`)
 * without duplicates, preserving higher completion stats so latest plays from either surface at the top.
 */
fun interleaveHistoryStreams(
    musicItems: List<YouTubeHistoryItem>,
    webItems: List<YouTubeHistoryItem>,
): List<YouTubeHistoryItem> {
    if (musicItems.isEmpty() && webItems.isEmpty()) return emptyList()
    val combined = linkedMapOf<String, YouTubeHistoryItem>()
    fun record(item: YouTubeHistoryItem) {
        val prev = combined[item.videoId]
        if (prev == null) {
            combined[item.videoId] = item
        } else {
            val effectiveDurMs = maxOf(prev.durationMs, item.durationMs)
            val effectivePct = maxOf(prev.percentDurationWatched, item.percentDurationWatched)
            val effectivePosMs = maxOf(prev.watchedPositionMs, item.watchedPositionMs)
            combined[item.videoId] = prev.copy(
                durationMs = effectiveDurMs,
                percentDurationWatched = effectivePct,
                watchedPositionMs = effectivePosMs,
            )
        }
    }
    val maxLen = maxOf(musicItems.size, webItems.size)
    for (i in 0 until maxLen) {
        if (i < musicItems.size) record(musicItems[i])
        if (i < webItems.size) record(webItems[i])
    }
    return combined.values.toList()
}

private fun isDemoHistoryVideoId(videoId: String): Boolean =
    videoId.length in 2..3 && videoId.startsWith("d") && videoId.drop(1).all { it.isDigit() }

/**
 * Returns true only for entries confirmed watched on the authenticated YouTube account.
 */
fun isActualWatchedHistoryItem(item: PlaybackHistory): Boolean =
    item.isWatchedOnYouTube != 0L

/**
 * Merges cached [PlaybackHistory] rows with local [PlaybackProgress] snapshots by `videoId`,
 * excluding unwatched 0ms local/demo entries and filling standard `hqdefault.jpg` artwork fallback.
 */
fun mergeUnifiedHistoryWithProgress(
    historyItems: List<PlaybackHistory>,
    progressMap: Map<String, PlaybackProgress>,
): List<PlaybackHistory> {
    if (historyItems.isEmpty()) return emptyList()
    return historyItems.mapNotNull { item ->
        val prog = progressMap[item.videoId]
        val merged = if (prog == null) {
            item
        } else {
            val resolvedDuration = maxOf(item.durationMs, prog.durationMs)
            val resolvedMaxPos = maxOf(item.maxPositionMs, item.positionMs, prog.positionMs)
            val resolvedPos = when {
                prog.updatedAt > item.lastPlayedAt && prog.positionMs > 0L -> prog.positionMs
                item.positionMs <= 0L && prog.positionMs > 0L -> prog.positionMs
                else -> item.positionMs
            }
            val resolvedYtWatched = if (item.isWatchedOnYouTube != 0L || prog.isWatchedOnYouTube != 0L) 1L else 0L
            val resolvedYtPct = maxOf(item.youtubePercentWatched, prog.youtubePercentWatched)
            val resolvedLastPlayed = maxOf(item.lastPlayedAt, prog.updatedAt)
            item.copy(
                durationMs = resolvedDuration,
                positionMs = resolvedPos,
                maxPositionMs = resolvedMaxPos,
                lastPlayedAt = resolvedLastPlayed,
                isWatchedOnYouTube = resolvedYtWatched,
                youtubePercentWatched = resolvedYtPct,
            )
        }
        val resolvedThumb = merged.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: "https://i.ytimg.com/vi/${merged.videoId}/hqdefault.jpg"
        merged.copy(thumbnailUrl = resolvedThumb).takeIf(::isActualWatchedHistoryItem)
    }.sortedByDescending { it.lastPlayedAt }
}

internal fun isLocalProgressNewerThanSync(
    existing: PlaybackProgress?,
    remotePositionMs: Long,
    lastYtSyncAtMs: Long,
): Boolean {
    if (existing == null || existing.positionMs <= 0L) return false
    if (lastYtSyncAtMs > 0L && existing.updatedAt > lastYtSyncAtMs && existing.positionMs > 5_000L) {
        return true
    }
    if (lastYtSyncAtMs == 0L && existing.isWatchedOnYouTube == 0L && existing.positionMs > 5_000L) {
        return true
    }
    if (remotePositionMs <= 0L && existing.positionMs > 5_000L) {
        return true
    }
    return false
}

fun findLatestWatchedTrackInPlaylist(
    feHistoryItems: List<YouTubeHistoryItem>,
    playlistTracks: List<TrackEntity>,
): Pair<TrackEntity, YouTubeHistoryItem>? {
    if (feHistoryItems.isEmpty() || playlistTracks.isEmpty()) return null
    val byVideoId = playlistTracks.associateBy { it.videoId }
    for (item in feHistoryItems) {
        val match = byVideoId[item.videoId]
        if (match != null) return match to item
    }
    return null
}

/**
 * Builds the 1:1 display list for the History tab directly from live YouTube Web (`FEhistory`) items,
 * preserving exact top-to-bottom order without reading SQLite `PlaybackHistory` or re-sorting.
 * Only attaches saved local `PlaybackProgress` (`PAUSED mm:ss`) by `videoId` and optionally prepends
 * the currently playing track if YouTube's cache hasn't surfaced it at index 0 yet.
 */
fun buildLiveHistoryDisplayList(
    feHistoryItems: List<YouTubeHistoryItem>,
    progressMap: Map<String, PlaybackProgress>,
    activeTrack: QueueTrack? = null,
    isActivelyPlaying: Boolean = false,
    activePositionMs: Long = 0L,
    activeDurationMs: Long = 0L,
    nowMs: Long = currentUnixMillis(),
): List<PlaybackHistory> {
    val result = ArrayList<PlaybackHistory>(feHistoryItems.size + 1)
    val seenVideoIds = HashSet<String>(feHistoryItems.size + 1)

    if (activeTrack != null && isActivelyPlaying && !activeTrack.isDemoTrack && activeTrack.videoId.isNotBlank()) {
        val matchingRemote = feHistoryItems.firstOrNull { it.videoId == activeTrack.videoId }
        val prog = progressMap[activeTrack.videoId]
        val resolvedDur = maxOf(
            activeDurationMs,
            activeTrack.durationSeconds.coerceAtLeast(0) * 1000L,
            matchingRemote?.durationMs ?: 0L,
            prog?.durationMs ?: 0L,
        )
        val resolvedPos = maxOf(activePositionMs, prog?.positionMs ?: 0L)
        val resolvedThumb = activeTrack.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: matchingRemote?.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: "https://i.ytimg.com/vi/${activeTrack.videoId}/hqdefault.jpg"
        seenVideoIds.add(activeTrack.videoId)
        result += PlaybackHistory(
            videoId = activeTrack.videoId,
            title = activeTrack.title,
            artist = activeTrack.artistName,
            thumbnailUrl = resolvedThumb,
            durationMs = resolvedDur,
            positionMs = resolvedPos,
            maxPositionMs = resolvedPos,
            playCount = 1L,
            lastPlayedAt = nowMs,
            isWatchedOnYouTube = 1L,
            youtubePercentWatched = (matchingRemote?.percentDurationWatched ?: 0).toLong(),
        )
    }

    feHistoryItems.forEachIndexed { idx, item ->
        if (!seenVideoIds.add(item.videoId)) return@forEachIndexed
        val prog = progressMap[item.videoId]
        val resolvedDur = maxOf(item.durationMs, prog?.durationMs ?: 0L)
        val resolvedPos = prog?.positionMs?.takeIf { it > 0L } ?: 0L
        val resolvedThumb = item.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: "https://i.ytimg.com/vi/${item.videoId}/hqdefault.jpg"
        result += PlaybackHistory(
            videoId = item.videoId,
            title = item.title,
            artist = item.artistName,
            thumbnailUrl = resolvedThumb,
            durationMs = resolvedDur,
            positionMs = resolvedPos,
            maxPositionMs = resolvedPos,
            playCount = 1L,
            lastPlayedAt = (nowMs - 1L - idx.toLong()).coerceAtLeast(1L),
            isWatchedOnYouTube = 1L,
            youtubePercentWatched = item.percentDurationWatched.coerceIn(0, 100).toLong(),
        )
    }
    return result
}

/**
 * Manages unified SQLDelight persistence and conflict-safe merge between local playback progress/history
 * and authenticated YouTube / YouTube Music watch history (`FEhistory` + `playbackStartConfig.startSeconds`).
 */
class HistoryRepository(
    private val db: YtmDatabase,
    private val client: InnerTubeClient = InnerTubeClient(),
) {
    private val q = db.ytmDatabaseQueries

    @Volatile
    private var cachedFeHistory: List<YouTubeHistoryItem> = emptyList()

    fun getCachedFeHistory(): List<YouTubeHistoryItem> = cachedFeHistory

    fun updateCachedFeHistory(items: List<YouTubeHistoryItem>) {
        cachedFeHistory = items
    }

    suspend fun fetchLiveYouTubeWebHistory(
        session: AuthSession,
        maxPages: Int = 5,
    ): List<YouTubeHistoryItem> {
        val baseSession = if (session.authUser.isBlank()) session.copy(authUser = "0") else session
        val effectiveSession = mergeSessionWithLiveCookies(baseSession, readLivePlatformYouTubeCookies())
        val items = client.fetchYouTubeWebHistoryOnly(session = effectiveSession, maxPages = maxPages)
        cachedFeHistory = items
        return items
    }

    suspend fun getOrFetchFeHistory(
        session: AuthSession?,
        forceRefresh: Boolean = false,
        maxPages: Int = 5,
    ): List<YouTubeHistoryItem> {
        if (!forceRefresh && cachedFeHistory.isNotEmpty()) {
            return cachedFeHistory
        }
        val activeSession = session ?: return cachedFeHistory
        return runCatching { fetchLiveYouTubeWebHistory(activeSession, maxPages = maxPages) }
            .getOrDefault(cachedFeHistory)
    }

    suspend fun ensureOneTimeHistoryPurgeIfNeeded(): Boolean = withContext(Dispatchers.Default) {
        db.transactionWithResult {
            val done = q.getSyncMetaInt(KEY_HISTORY_PURGE_V25).executeAsOneOrNull() == 1L
            if (done) {
                false
            } else {
                q.clearPlaybackHistory()
                q.upsertSyncMetaInt(KEY_LAST_YT_HISTORY_SYNC_AT, 0L)
                q.upsertSyncMetaInt(KEY_HISTORY_PURGE_V25, 1L)
                true
            }
        }
    }

    suspend fun getLastYouTubeSyncAt(): Long = withContext(Dispatchers.Default) {
        q.getSyncMetaInt(KEY_LAST_YT_HISTORY_SYNC_AT).executeAsOneOrNull() ?: 0L
    }

    suspend fun shouldAutoSyncYouTubeHistory(
        nowMs: Long = currentUnixMillis(),
        minIntervalMs: Long = AUTO_SYNC_INTERVAL_MS,
    ): Boolean {
        val lastSync = getLastYouTubeSyncAt()
        return lastSync <= 0L || (nowMs - lastSync) >= minIntervalMs
    }

    suspend fun syncYouTubeWatchHistory(
        session: AuthSession,
        maxPages: Int = 100,
        syncNowMs: Long = currentUnixMillis(),
    ): Int {
        val effectiveSession = mergeSessionWithLiveCookies(session, readLivePlatformYouTubeCookies())
        var musicError: Throwable? = null
        var webError: Throwable? = null
        val (musicItems, webItems) = coroutineScope {
            val musicDef = async {
                runCatching { client.fetchYouTubeMusicHistory(session = effectiveSession, maxPages = 2) }
                    .onFailure { musicError = it }
                    .getOrDefault(emptyList())
            }
            val webDef = async {
                runCatching { client.fetchYouTubeWebHistoryOnly(session = effectiveSession, maxPages = maxPages) }
                    .onFailure { webError = it }
                    .getOrDefault(emptyList())
            }
            musicDef.await() to webDef.await()
        }
        val interleaved = interleaveHistoryStreams(musicItems = musicItems, webItems = webItems)
        val finalItems = if (interleaved.isNotEmpty()) {
            interleaved
        } else {
            val fallbackError = webError ?: musicError
            runCatching { client.fetchYouTubeWatchHistory(session = effectiveSession, maxPages = maxPages) }
                .getOrElse { err -> throw (fallbackError ?: err) }
        }
        return mergeYouTubeHistoryItems(items = finalItems, syncNowMs = syncNowMs)
    }

    suspend fun mergeYouTubeHistoryItems(
        items: List<YouTubeHistoryItem>,
        syncNowMs: Long = currentUnixMillis(),
    ): Int = withContext(Dispatchers.Default) {
        if (items.isEmpty()) return@withContext 0
        db.transactionWithResult {
            val lastSyncAt = q.getSyncMetaInt(KEY_LAST_YT_HISTORY_SYNC_AT).executeAsOneOrNull() ?: 0L
            val existingHistById = items.associate { item ->
                item.videoId to q.getPlaybackHistoryByVideoId(item.videoId).executeAsOneOrNull()
            }
            // Replace cached YouTube entries strictly with the fresh YouTube snapshot on every sync.
            q.deleteYouTubePlaybackHistory()
            items.forEachIndexed { index, item ->
                val remoteWatchedAt = (syncNowMs - index.toLong()).coerceAtLeast(1L)
                val existingProg = q.getProgressByVideoId(item.videoId).executeAsOneOrNull()
                val existingHist = existingHistById[item.videoId]

                val effectiveDurMs = item.durationMs.takeIf { it > 0L }
                    ?: existingProg?.durationMs?.takeIf { it > 0L }
                    ?: existingHist?.durationMs?.takeIf { it > 0L }
                    ?: 0L
                val remotePosMs = if (item.watchedPositionMs > 0L) {
                    item.watchedPositionMs
                } else {
                    InnerTubeClient.computeWatchedPositionMs(item.percentDurationWatched, effectiveDurMs)
                }

                val keepLocalProg = isLocalProgressNewerThanSync(
                    existing = existingProg,
                    remotePositionMs = remotePosMs,
                    lastYtSyncAtMs = lastSyncAt,
                )

                val pctLong = item.percentDurationWatched.coerceIn(0, 100).toLong()
                val resolvedProgPos = if (keepLocalProg) existingProg!!.positionMs else remotePosMs

                if (keepLocalProg) {
                    q.markProgressWatchedOnYouTube(
                        percentWatched = pctLong,
                        videoId = item.videoId,
                    )
                } else {
                    q.upsertYouTubeProgress(
                        videoId = item.videoId,
                        positionMs = resolvedProgPos,
                        durationMs = effectiveDurMs,
                        updatedAt = syncNowMs,
                        isWatchedOnYouTube = 1L,
                        youtubePercentWatched = pctLong,
                    )
                }

                val keepLocalHist = existingHist != null && (
                    keepLocalProg ||
                        (lastSyncAt > 0L && existingHist.lastPlayedAt > lastSyncAt && existingHist.positionMs > 5_000L) ||
                        (remotePosMs <= 0L && existingHist.positionMs > 5_000L)
                    )

                val resolvedLastPlayed = if (
                    existingHist != null && existingHist.lastPlayedAt > (syncNowMs - 120_000L)
                ) {
                    maxOf(existingHist.lastPlayedAt, remoteWatchedAt)
                } else {
                    remoteWatchedAt
                }

                if (keepLocalHist) {
                    q.upsertYouTubeHistoryEntry(
                        videoId = item.videoId,
                        title = item.title,
                        artist = item.artistName,
                        thumbnailUrl = item.thumbnailUrl,
                        durationMs = effectiveDurMs,
                        positionMs = existingHist!!.positionMs,
                        lastPlayedAt = resolvedLastPlayed,
                        youtubePercentWatched = pctLong,
                    )
                } else {
                    q.upsertYouTubeHistoryEntry(
                        videoId = item.videoId,
                        title = item.title,
                        artist = item.artistName,
                        thumbnailUrl = item.thumbnailUrl,
                        durationMs = effectiveDurMs,
                        positionMs = resolvedProgPos,
                        lastPlayedAt = resolvedLastPlayed,
                        youtubePercentWatched = pctLong,
                    )
                }
            }
            q.deleteUnwatchedLocalPlaybackHistory()
            q.upsertSyncMetaInt(KEY_LAST_YT_HISTORY_SYNC_AT, syncNowMs)
            items.size
        }
    }

    suspend fun recordYouTubeStartSecondsIfNewer(
        videoId: String,
        startPositionMs: Long,
        durationMs: Long,
    ) = withContext(Dispatchers.Default) {
        if (videoId.isBlank() || startPositionMs <= 0L) return@withContext
        val now = currentUnixMillis()
        db.transaction {
            val existing = q.getProgressByVideoId(videoId).executeAsOneOrNull()
            val lastSyncAt = q.getSyncMetaInt(KEY_LAST_YT_HISTORY_SYNC_AT).executeAsOneOrNull() ?: 0L
            val effectiveDur = durationMs.takeIf { it > 0L } ?: existing?.durationMs ?: 0L
            val pct = if (effectiveDur > 0L) {
                ((startPositionMs.toDouble() / effectiveDur.toDouble()) * 100.0).toInt().coerceIn(0, 100).toLong()
            } else {
                0L
            }
            val keepLocal = isLocalProgressNewerThanSync(existing, startPositionMs, lastSyncAt)
            if (keepLocal) {
                q.markProgressWatchedOnYouTube(percentWatched = pct, videoId = videoId)
            } else {
                q.upsertYouTubeProgress(
                    videoId = videoId,
                    positionMs = startPositionMs,
                    durationMs = effectiveDur,
                    updatedAt = now,
                    isWatchedOnYouTube = 1L,
                    youtubePercentWatched = pct,
                )
            }
        }
    }

    fun upsertPlaybackProgressSync(
        videoId: String,
        positionMs: Long,
        durationMs: Long,
        updatedAtMs: Long = currentUnixMillis(),
    ) {
        if (videoId.isBlank()) return
        q.upsertProgress(
            videoId = videoId,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            updatedAt = updatedAtMs,
        )
    }

    suspend fun upsertPlaybackProgress(
        videoId: String,
        positionMs: Long,
        durationMs: Long,
        updatedAtMs: Long = currentUnixMillis(),
    ) = withContext(Dispatchers.Default) {
        upsertPlaybackProgressSync(videoId, positionMs, durationMs, updatedAtMs)
    }

    suspend fun getPlaybackProgress(videoId: String): PlaybackProgress? = withContext(Dispatchers.Default) {
        q.getProgressByVideoId(videoId).executeAsOneOrNull()
    }

    suspend fun getAllPlaybackProgressMap(): Map<String, PlaybackProgress> = withContext(Dispatchers.Default) {
        q.selectAllProgress().executeAsList().associateBy { it.videoId }
    }

    suspend fun recordPlaybackHistoryPlay(
        track: QueueTrack,
        positionMs: Long,
        durationMs: Long,
    ) = withContext(Dispatchers.Default) {
        if (track.videoId.isBlank()) return@withContext
        val now = currentUnixMillis()
        val safeDur = if (durationMs > 0L) durationMs else track.durationSeconds.coerceAtLeast(0) * 1000L
        q.recordPlaybackHistoryPlay(
            videoId = track.videoId,
            title = track.title,
            artist = track.artistName,
            thumbnailUrl = track.resolvedThumbnailUrl,
            durationMs = safeDur,
            positionMs = positionMs.coerceAtLeast(0L),
            lastPlayedAt = now,
        )
    }

    fun updatePlaybackHistoryPositionSync(
        videoId: String,
        positionMs: Long,
        durationMs: Long,
        fallbackTrack: QueueTrack? = null,
    ) {
        if (videoId.isBlank()) return
        val now = currentUnixMillis()
        val safePos = positionMs.coerceAtLeast(0L)
        val safeDur = durationMs.coerceAtLeast(0L)
        val existing = q.getPlaybackHistoryByVideoId(videoId).executeAsOneOrNull()
        if (existing != null) {
            q.updatePlaybackHistoryPosition(
                positionMs = safePos,
                durationMs = safeDur,
                lastPlayedAt = now,
                videoId = videoId,
            )
        } else if (fallbackTrack != null) {
            val resolvedDur = safeDur.takeIf { it > 0L }
                ?: (fallbackTrack.durationSeconds.coerceAtLeast(0) * 1000L)
            q.upsertPlaybackHistoryPosition(
                videoId = videoId,
                title = fallbackTrack.title,
                artist = fallbackTrack.artistName,
                thumbnailUrl = fallbackTrack.resolvedThumbnailUrl,
                durationMs = resolvedDur,
                positionMs = safePos,
                lastPlayedAt = now,
            )
        }
    }

    suspend fun getPlaybackHistory(limit: Long = 10_000L): List<PlaybackHistory> = withContext(Dispatchers.Default) {
        q.selectAllPlaybackHistory(limit).executeAsList()
    }

    suspend fun getUnifiedPlaybackHistory(limit: Long = 10_000L): List<PlaybackHistory> = withContext(Dispatchers.Default) {
        val historyItems = q.selectYouTubePlaybackHistory(limit).executeAsList()
        val progressMap = q.selectAllProgress().executeAsList().associateBy { it.videoId }
        mergeUnifiedHistoryWithProgress(historyItems, progressMap)
    }

    suspend fun deletePlaybackHistoryItem(videoId: String) = withContext(Dispatchers.Default) {
        q.deletePlaybackHistoryItem(videoId)
    }

    suspend fun clearAllPlaybackHistory() = withContext(Dispatchers.Default) {
        q.clearPlaybackHistory()
    }

    companion object {
        const val KEY_LAST_YT_HISTORY_SYNC_AT = "last_youtube_history_sync_at"
        const val KEY_HISTORY_PURGE_V25 = "playback_history_purged_v25"
        const val AUTO_SYNC_INTERVAL_MS = 5 * 60_000L
    }
}
