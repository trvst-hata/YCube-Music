package com.ytmkmp

import androidx.compose.ui.graphics.Color
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.PlaybackInfo
import com.ytmkmp.api.RemotePlaylist
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.data.PlaylistRepository
import com.ytmkmp.data.YouTubePlaylistTrack
import com.ytmkmp.db.PlaybackProgress
import com.ytmkmp.db.YtmDatabase
import com.ytmkmp.player.EngineLiveSnapshot
import com.ytmkmp.player.PRE_GAIN_MAX
import com.ytmkmp.player.PRE_GAIN_MIN
import com.ytmkmp.player.PRE_GAIN_PRESETS
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlaybackController
import com.ytmkmp.player.QueueTrack
import com.ytmkmp.player.RepeatMode
import com.ytmkmp.player.SUPPORTED_PLAYBACK_SPEEDS
import com.ytmkmp.player.SleepTimerManager
import com.ytmkmp.player.SleepTimerMode
import com.ytmkmp.player.computeSmartResumePosition
import com.ytmkmp.player.isConsideredWatched
import com.ytmkmp.player.isTrackPlayedInCurrentCycle
import com.ytmkmp.player.shouldAutoResumeProgress
import com.ytmkmp.shuffle.ShuffleRuleConfig
import com.ytmkmp.ui.AdvancedPlaylistFilterState
import com.ytmkmp.ui.LumenColors
import com.ytmkmp.ui.PlaylistDurationFilter
import com.ytmkmp.ui.PlaylistWatchFilter
import com.ytmkmp.ui.applyAllowAdjacentSameArtistToggle
import com.ytmkmp.ui.extractPlaylistArtistCounts
import com.ytmkmp.ui.extractPlaylistArtists
import com.ytmkmp.ui.extractPlaylistChannelCounts
import com.ytmkmp.ui.filterPlaylistTracks
import com.ytmkmp.ui.filterPlaylistTracksAdvanced
import com.ytmkmp.ui.filterPlaylistTracksMulti
import com.ytmkmp.ui.isAllowAdjacentSameArtistChecked
import com.ytmkmp.ui.orderPlaylistEntriesWatchedLast
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerLogicAaaTest {

    private fun createInMemoryDb(): YtmDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YtmDatabase.Schema.create(driver)
        return YtmDatabase(driver)
    }

    private suspend fun PlaylistRepository.createTestPlaylist(
        id: String = "TEST_PL_${System.nanoTime()}",
        title: String,
        tracks: List<RemoteTrack>,
        isEditable: Boolean = true,
    ): String {
        loadDirectPlaylistForTest(
            playlist = RemotePlaylist(id = id, title = title, trackCountHint = tracks.size, isEditable = isEditable),
            tracks = tracks,
        )
        return id
    }

    private fun sampleTrack(
        id: Long,
        videoId: String,
        title: String,
        artist: String,
        position: Long,
        durationSeconds: Long = 240L,
        isPlayedInCycle: Long = 0L,
    ) = YouTubePlaylistTrack(
        id = id,
        playlistId = "PL_TEST",
        videoId = videoId,
        setVideoId = "set_$id",
        title = title,
        artistName = artist,
        duration = "4:00",
        durationSeconds = durationSeconds,
        position = position,
        isPlayedInCycle = isPlayedInCycle,
        playCount = 0L,
        lastPlayedAt = 0L,
    )

    @Test
    fun libraryOrderPlaylistEntriesWatchedLastKeepsOriginalIndexAndResetsOnNewCycle() = runBlocking {
        // Arrange
        val repo = PlaylistRepository(createInMemoryDb())
        val pid = repo.createTestPlaylist(
            title = "Audiobook Series",
            tracks = listOf(
                RemoteTrack("v1", "s1", "Episode 1", "Author", "10:00", 600),
                RemoteTrack("v2", "s2", "Episode 2", "Author", "10:00", 600),
                RemoteTrack("v3", "s3", "Episode 3", "Author", "10:00", 600),
                RemoteTrack("v4", "s4", "Episode 4", "Author", "10:00", 600),
            ),
        )
        val initialTracks = repo.getTracks(pid)

        // Act: markAllPreviousAsWatched up to Episode 3 (#1, #2 watched), v3 at 95% (570s / 600s, still unwatched), v4 completed (599s / 600s)
        repo.markAllPreviousAsWatched(pid, targetTrackId = initialTracks[2].id, nowMs = 5_000L)
        repo.upsertPlaybackProgress("v3", positionMs = 570_000L, durationMs = 600_000L) // 95% -> still unwatched
        repo.upsertPlaybackProgress("v4", positionMs = 599_000L, durationMs = 600_000L) // <=2s -> watched
        val updatedTracks = repo.getTracks(pid)
        val progressMap = repo.getAllPlaybackProgressMap()
        val pl = repo.getPlaylistById(pid)!!
        val sortedEntries = orderPlaylistEntriesWatchedLast(
            entries = filterPlaylistTracks(updatedTracks, ""),
            trackProgressMap = progressMap,
            cycleStartedAtMs = pl.cycleStartedAt,
        )

        // Assert: Unwatched (#3) is on top, watched (#1, #2, #4) pushed to bottom with original #index intact
        assertEquals(listOf("v3", "v1", "v2", "v4"), sortedEntries.map { it.track.videoId })
        assertEquals(listOf(3, 1, 2, 4), sortedEntries.map { it.originalIndex })

        // Act: Advance to new Cycle -> watched flags reset & new cycle timestamp > old progress
        val nextResume = repo.advanceToNextCycle(pid, nowMs = System.currentTimeMillis() + 60_000L)
        val cycle2Tracks = repo.getTracks(pid)
        val cycle2Entries = orderPlaylistEntriesWatchedLast(
            entries = filterPlaylistTracks(cycle2Tracks, ""),
            trackProgressMap = repo.getAllPlaybackProgressMap(),
            cycleStartedAtMs = nextResume.cycleStartedAt,
        )

        // Assert: Full original order restored #1..#4
        assertEquals(2L, nextResume.currentCycle)
        assertEquals(listOf("v1", "v2", "v3", "v4"), cycle2Entries.map { it.track.videoId })
        assertEquals(listOf(1, 2, 3, 4), cycle2Entries.map { it.originalIndex })
    }

    @Test
    fun shuffleResetsPlaylistAndQueuePlaybackToIndexZeroAndPositionZero() = runBlocking {
        // Arrange
        val repo = PlaylistRepository(createInMemoryDb())
        val pid = repo.createTestPlaylist(
            title = "Mixtape Shuffle",
            tracks = (1..8).map { i ->
                RemoteTrack("sv_$i", "ss_$i", "Song $i", "Artist ${i % 3}", "3:20", 200)
            },
        )
        val initialTracks = repo.getTracks(pid)
        // Simulate mid-playlist resume checkpoint at track 4 @ 95s
        repo.upsertPlaylistResume(
            playlistId = pid,
            videoId = initialTracks[4].videoId,
            trackIndex = 4,
            positionMs = 95_000L,
            durationMs = 200_000L,
            currentCycle = 1,
            completedCycles = 0,
            cycleStartedAt = 1_000L,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            streamResolverOverride = { _, vid, _ ->
                PlaybackInfo(vid, "Title $vid", "Artist", "http://127.0.0.1:9/$vid.m4a", durationSeconds = 200)
            },
        )

        // Act 1: Shuffle playlist locally + playShuffledPlaylistFromStart
        repo.smartShuffleLocal(pid)
        val shuffledTracks = repo.getTracks(pid)
        val afterLocalShuffleResume = repo.getPlaylistResume(pid)!!
        controller.playShuffledPlaylistFromStart(pid, shuffledTracks)
        delay(30L)

        // Assert 1: PlaylistResumeState & controller both reset cleanly to trackIndex = 0, positionMs = 0L
        assertEquals(0L, afterLocalShuffleResume.trackIndex)
        assertEquals(0L, afterLocalShuffleResume.positionMs)
        assertEquals(shuffledTracks.first().videoId, afterLocalShuffleResume.videoId)
        assertEquals(0, controller.state.value.currentIndex)
        assertEquals(0L, controller.progress.value.positionMs)
        assertEquals(shuffledTracks.first().videoId, controller.state.value.currentTrack?.videoId)
        assertEquals(8, controller.state.value.queue.size)

        // Arrange 2: Advance to track index 3 @ 60s with smartShuffle disabled, then toggleSmartShuffle() ON
        controller.toggleSmartShuffle() // turn OFF first
        controller.playAtIndex(3, explicitStartMs = 60_000L)
        delay(30L)
        controller.seekToMs(60_000L)

        // Act 2: Turn Smart Shuffle ON -> must shuffle full queue and jump immediately to trackIndex = 0, positionMs = 0L
        controller.toggleSmartShuffle()
        delay(30L)
        val resumeAfterQueueShuffle = repo.getPlaylistResume(pid)!!

        // Assert 2
        assertTrue(controller.state.value.smartShuffleEnabled)
        assertEquals(0, controller.state.value.currentIndex)
        assertEquals(0L, controller.progress.value.positionMs)
        assertEquals(8, controller.state.value.queue.size)
        assertEquals(0L, resumeAfterQueueShuffle.trackIndex)
        assertEquals(0L, resumeAfterQueueShuffle.positionMs)
        assertEquals(controller.state.value.queue.first().videoId, resumeAfterQueueShuffle.videoId)

        controller.release()
        scope.cancel()
    }

    @Test
    fun playbackControllerColdStartAutoRestoresPausedStateWithQueueAndPosition() = runBlocking {
        // Arrange: Persist prior session state via first controller then cold-start second controller
        val db = createInMemoryDb()
        val repo1 = PlaylistRepository(db)
        val pid = repo1.createTestPlaylist(
            title = "Cold Start Series",
            tracks = listOf(
                RemoteTrack("cs_1", "s1", "Chapter 1", "Narrator", "20:00", 1200),
                RemoteTrack("cs_2", "s2", "Chapter 2", "Narrator", "20:00", 1200),
            ),
        )
        val tracks = repo1.getTracks(pid)
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val c1 = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo1,
            scope = scope1,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            streamResolverOverride = { _, vid, _ ->
                PlaybackInfo(vid, vid, "Narrator", "http://127.0.0.1:9/$vid.m4a", durationSeconds = 1200)
            },
        )
        c1.playPlaylistWithResume(pid, tracks, forceTrack = tracks[1], explicitStartPositionMs = 420_000L)
        delay(30L)
        c1.flushSnapshotSync(overridePositionMs = 420_000L, overrideDurationMs = 1_200_000L)
        c1.release()
        scope1.cancel()

        // Act: Cold start new controller reading the same SQLite database
        val repo2 = PlaylistRepository(db)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var resumedStreamFetches = 0
        val c2 = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo2,
            scope = scope2,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            streamResolverOverride = { _, vid, _ ->
                resumedStreamFetches++
                PlaybackInfo(vid, vid, "Narrator", "http://127.0.0.1:9/$vid.m4a", durationSeconds = 1200)
            },
        )
        val restored = c2.restoreColdStartSession()

        // Assert: Restored into UI cleanly in PAUSED state (no autoplay sound on startup)
        assertTrue(restored)
        assertFalse(c2.state.value.isPlaying)
        assertEquals("cs_2", c2.state.value.currentTrack?.videoId)
        assertEquals(2, c2.state.value.queue.size)
        assertEquals(420_000L, c2.progress.value.positionMs)
        assertEquals(0, resumedStreamFetches)

        // Act 2: Tapping Play immediately starts stream from saved 420s position
        c2.togglePlayPause()
        delay(40L)
        assertEquals(1, resumedStreamFetches)
        assertEquals(420_000L, c2.progress.value.positionMs)

        c2.release()
        scope2.cancel()
    }

    @Test
    fun playbackControllerSeekOffsetsPreGainVolumeSpeedAndRepeatModesBehaveAccurately() = runBlocking {
        // Arrange
        val repo = PlaylistRepository(createInMemoryDb())
        val pid = repo.createTestPlaylist(
            title = "Player Controls",
            tracks = listOf(
                RemoteTrack("ctl_1", "c1", "Track One", "Artist A", "3:00", 180),
                RemoteTrack("ctl_2", "c2", "Track Two", "Artist B", "3:00", 180),
            ),
        )
        val tracks = repo.getTracks(pid)
        val engine = PlatformAudioEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            streamResolverOverride = { _, vid, _ ->
                PlaybackInfo(vid, vid, "Artist", "http://127.0.0.1:9/$vid.m4a", durationSeconds = 180)
            },
        )
        controller.playPlaylistWithResume(pid, tracks)
        delay(30L)

        // Act: Seek offsets -10s, +10s, +30s and upper clamp
        controller.seekToMs(20_000L)
        controller.seekByMs(-10_000L)
        val afterMinus10 = controller.progress.value.positionMs
        controller.seekByMs(10_000L)
        val afterPlus10 = controller.progress.value.positionMs
        controller.seekByMs(30_000L)
        val afterPlus30 = controller.progress.value.positionMs
        controller.seekByMs(-999_000L)
        val clampedZero = controller.progress.value.positionMs

        // Act: preGainVolume (0.0f..1.0f) & playbackSpeed (0.5x..2.0x)
        controller.setPreGainVolume(-0.1f) // below min -> clamped to 0.0f
        val minGain = controller.state.value.preGainVolume
        controller.setPreGainVolume(1.8f) // above max -> clamped to 1.0f
        val maxGain = controller.state.value.preGainVolume
        controller.setPlaybackSpeed(0.2f)
        val minSpeed = controller.state.value.playbackSpeed
        controller.setPlaybackSpeed(2.0f)
        val maxSpeed = controller.state.value.playbackSpeed

        // Act: RepeatMode cycling OFF -> ALL -> ONE -> OFF (let's verify exact sequence)
        val r0 = controller.state.value.repeatMode
        controller.cycleRepeatMode()
        val r1 = controller.state.value.repeatMode
        controller.cycleRepeatMode()
        val r2 = controller.state.value.repeatMode
        controller.cycleRepeatMode()
        val r3 = controller.state.value.repeatMode

        // Assert
        assertEquals(10_000L, afterMinus10)
        assertEquals(20_000L, afterPlus10)
        assertEquals(50_000L, afterPlus30)
        assertEquals(0L, clampedZero)
        assertEquals(PRE_GAIN_MIN, minGain)
        assertEquals(PRE_GAIN_MAX, maxGain)
        assertEquals(SUPPORTED_PLAYBACK_SPEEDS.first(), minSpeed)
        assertEquals(2.0f, maxSpeed)
        assertEquals(setOf(RepeatMode.OFF, RepeatMode.ALL, RepeatMode.ONE), setOf(r0, r1, r2))
        assertEquals(r0, r3)

        controller.release()
        scope.cancel()
    }

    @Test
    fun sleepTimerManagerCountdownEndOfTrackExtendCancelAndFadeOutRestorePreGain() = runTest {
        // Arrange
        var fakeElapsedMs = 0L
        var pausedTriggered = 0
        val fadeHistory = mutableListOf<Float>()
        val manager = SleepTimerManager(
            scope = backgroundScope,
            elapsedRealtimeProvider = { fakeElapsedMs },
            onSchedulePlatformTimer = {},
            onSetPlatformEndOfTrack = {},
            onCancelPlatformTimer = {},
            onFadeScaleChanged = { fadeHistory += it },
            onPausePlayback = { pausedTriggered++ },
            onNotify = {},
        )

        // Act 1: Start 10s duration, advance halfway -> check remainingMs -> advance into 5s fade-out -> expire
        manager.startDurationMs(10_000L)
        runCurrent()
        fakeElapsedMs = 4_000L
        advanceTimeBy(4_000L)
        runCurrent()
        val remainingAt4s = manager.state.value.remainingMs

        fakeElapsedMs = 7_500L
        advanceTimeBy(3_500L)
        runCurrent()
        val fadeDuringLast3s = fadeHistory.last()

        fakeElapsedMs = 10_000L
        advanceTimeBy(2_500L)
        runCurrent()

        // Assert 1: Pause invoked on expiry & fadeScale restored cleanly to 1.0f for future playback!
        assertTrue(remainingAt4s in 5_000L..6_000L)
        assertTrue(fadeDuringLast3s < 1.0f && fadeDuringLast3s >= 0.0f)
        assertEquals(1, pausedTriggered)
        assertEquals(SleepTimerMode.OFF, manager.state.value.mode)
        assertEquals(1.0f, fadeHistory.last())

        // Act 2: Start 15m, extend +5m, then cancel()
        manager.startMinutes(15)
        runCurrent()
        manager.extendByMinutes(5)
        runCurrent()
        val extendedMs = manager.state.value.remainingMs
        manager.cancel()
        assertEquals(20L * 60_000L, extendedMs)
        assertEquals(SleepTimerMode.OFF, manager.state.value.mode)

        // Act 3: End-of-track mode triggers pause exactly when handleTrackEnded() runs
        manager.startEndOfTrack()
        assertEquals(SleepTimerMode.END_OF_TRACK, manager.state.value.mode)
        val consumedByEndOfTrack = manager.handleTrackEnded()
        assertTrue(consumedByEndOfTrack)
        assertEquals(2, pausedTriggered)
        assertEquals(SleepTimerMode.OFF, manager.state.value.mode)
    }

    @Test
    fun playlistResumeIndependenceThresholdsHistoryAndSigningConfigRemainSound() = runBlocking {
        // Arrange
        val repo = PlaylistRepository(createInMemoryDb())
        val plA = repo.createTestPlaylist(title = "List A", tracks = listOf(RemoteTrack("a1", null, "A1", "Art", "5:00", 300)))
        val plB = repo.createTestPlaylist(title = "List B", tracks = listOf(RemoteTrack("b1", null, "B1", "Art", "5:00", 300)))

        // Act: Save independent checkpoints & check Smart Rewind + thresholds
        repo.upsertPlaylistResume(plA, "a1", 0, 120_000L, 300_000L, 1, 0, 100L)
        repo.upsertPlaylistResume(plB, "b1", 0, 4_500L, 300_000L, 2, 1, 200L)
        val rewound = computeSmartResumePosition(
            positionMs = 120_000L,
            durationMs = 300_000L,
            lastActivityAtMs = 1_000L,
            nowMs = 1_000L + PlaybackController.SMART_REWIND_IDLE_THRESHOLD_MS + 1_000L,
        )

        // Assert: Resume states stay independent, <=5000ms and <=2000ms-from-end thresholds respected, persistent keystore present
        assertEquals(120_000L, repo.getPlaylistResume(plA)!!.positionMs)
        assertEquals(4_500L, repo.getPlaylistResume(plB)!!.positionMs)
        assertFalse(shouldAutoResumeProgress(5_000L, 300_000L))
        assertTrue(shouldAutoResumeProgress(5_001L, 300_000L))
        assertTrue(shouldAutoResumeProgress(285_000L, 300_000L)) // 95% -> still resumes
        assertFalse(shouldAutoResumeProgress(298_500L, 300_000L)) // <=2s from end
        assertEquals(113_000L, rewound.positionMs)
        assertFalse(isTrackPlayedInCurrentCycle(0L, PlaybackProgress("a1", 30_001L, 300_000L, 500L, 0L, 0L, 0L), 300L, 100L))
        assertFalse(isTrackPlayedInCurrentCycle(0L, PlaybackProgress("a1", 285_000L, 300_000L, 500L, 0L, 0L, 0L), 300L, 100L)) // 95% NOT watched
        assertTrue(isTrackPlayedInCurrentCycle(0L, PlaybackProgress("a1", 299_000L, 300_000L, 500L, 0L, 0L, 0L), 300L, 100L)) // 100% / <=2s
        assertFalse(isConsideredWatched(positionMs = 16_000L, durationMs = 20_000L))
        assertFalse(isConsideredWatched(positionMs = 17_900L, durationMs = 20_000L))
        assertTrue(isConsideredWatched(positionMs = 19_000L, durationMs = 20_000L)) // <=2s remaining

        // Assert release keystore integrity for Android persistent signature
        val projectRoot = File(".").absoluteFile.let { cur ->
            if (File(cur, "keystore/ycube-release.jks").isFile) cur else File(cur, "..")
        }
        val ksFile = File(projectRoot, "keystore/ycube-release.jks")
        val propsFile = File(projectRoot, "keystore/keystore.properties")
        assertTrue(ksFile.isFile, "Missing persistent release keystore: ${ksFile.path}")
        assertTrue(propsFile.isFile, "Missing keystore.properties: ${propsFile.path}")
        val props = Properties().apply { propsFile.inputStream().use { load(it) } }
        assertNotEquals("", props.getProperty("keyAlias", ""))
        assertNotNull(repo.getPlaylistById(plA))
        Unit
    }

    @Test
    fun restoreColdStartSessionSkipsOverwriteWhenServiceAlreadyHoldsActiveMedia() = runBlocking {
        // Arrange: SQLite holds stale paused track s1 @ 15s, while shared active engine is actively playing s2 @ 180s
        val db = createInMemoryDb()
        val repo = PlaylistRepository(db)
        val pid = repo.createTestPlaylist(
            title = "Notification Resume Sync",
            tracks = listOf(
                RemoteTrack("sv_stale", "s1", "Episode 1", "Author", "10:00", 600),
                RemoteTrack("sv_live", "s2", "Episode 2", "Author", "10:00", 600),
            ),
        )
        val tracks = repo.getTracks(pid)
        val sharedEngine = PlatformAudioEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val firstCtrl = PlaybackController(
            engine = sharedEngine,
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            streamResolverOverride = { _, vid, _ ->
                PlaybackInfo(vid, "Episode $vid", "Author", "http://127.0.0.1:9/$vid.m4a?expire=9999999999", durationSeconds = 600)
            },
        )
        // Save stale checkpoint for sv_stale @ 15s first
        firstCtrl.playPlaylistWithResume(pid, tracks, forceTrack = tracks[0], explicitStartPositionMs = 15_000L)
        delay(30L)
        firstCtrl.flushSnapshotSync(overridePositionMs = 15_000L, overrideDurationMs = 600_000L)
        // Now background service actually plays sv_live and advances to 180s without stale UI overwriting it
        sharedEngine.playStream(
            url = "http://127.0.0.1:9/sv_live.m4a?expire=9999999999",
            track = tracks[1].let { QueueTrack("live", it.id, pid, it.videoId, it.setVideoId, it.title, it.artistName, it.duration, it.durationSeconds.toInt(), null) },
            startPositionMs = 180_000L,
        )
        sharedEngine.seekToMs(180_000L)
        sharedEngine.refreshPlaybackState()

        // Act: Recreate controller (simulates Activity recreate while Service stays alive) & invoke Cold Start check
        val recreatedScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val recreatedCtrl = PlaybackController(
            engine = sharedEngine,
            repository = repo,
            scope = recreatedScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )
        val ranColdStartOverwrite = recreatedCtrl.restoreColdStartSession()

        // Assert: Cold Start Restore skipped; controller synced live playing state (sv_live @ 180s, isPlaying=true)
        assertFalse(ranColdStartOverwrite)
        assertTrue(recreatedCtrl.state.value.isPlaying)
        assertTrue(recreatedCtrl.state.value.streamResolved)
        assertFalse(recreatedCtrl.state.value.isLoadingStream)
        assertFalse(recreatedCtrl.state.value.isBuffering)
        assertEquals("sv_live", recreatedCtrl.state.value.currentTrack?.videoId)
        assertEquals(180_000L, recreatedCtrl.progress.value.positionMs)

        recreatedCtrl.release()
        firstCtrl.release()
        recreatedScope.cancel()
        scope.cancel()
    }

    @Test
    fun playAtIndexSkipsRedundantResolveStreamAndClearsLoadingStateWhenReadyOrPlaying() = runBlocking {
        // Arrange
        val repo = PlaylistRepository(createInMemoryDb())
        val pid = repo.createTestPlaylist(
            title = "Stream Cache Dedupe",
            tracks = listOf(
                RemoteTrack("st_1", "ss1", "Stream Track", "Artist", "5:00", 300),
            ),
        )
        val tracks = repo.getTracks(pid)
        var resolveCalls = 0
        val engine = PlatformAudioEngine()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            streamResolverOverride = { _, vid, _ ->
                resolveCalls++
                PlaybackInfo(vid, "Stream Track", "Artist", "http://127.0.0.1:9/$vid.m4a?expire=9999999999", durationSeconds = 300)
            },
        )

        // Act 1: First play resolves stream once and clears loading/buffering when STATE_READY/playing snapshot arrives
        controller.playPlaylistWithResume(pid, tracks)
        delay(40L)
        controller.syncFromEngineSnapshot(
            EngineLiveSnapshot(
                mediaId = "st_1",
                isPlaying = true,
                isBuffering = false,
                isReady = true,
                positionMs = 75_000L,
                durationMs = 300_000L,
            ),
        )

        // Assert 1: Initial resolution occurred once; isLoadingStream & isBuffering are false; no stuck loading note
        assertEquals(1, resolveCalls)
        assertFalse(controller.state.value.isLoadingStream)
        assertFalse(controller.state.value.isBuffering)
        assertFalse(controller.state.value.statusNote.orEmpty().startsWith("Đang lấy luồng"))
        assertEquals(75_000L, controller.progress.value.positionMs)

        // Act 2: Re-invoking playAtIndex(0) for same READY/playing track skips resolveStream and preserves 75s position
        controller.playAtIndex(0)
        delay(30L)

        // Assert 2
        assertEquals(1, resolveCalls)
        assertEquals(75_000L, controller.progress.value.positionMs)
        assertFalse(controller.state.value.isLoadingStream)
        assertFalse(controller.state.value.isBuffering)

        controller.release()
        scope.cancel()
    }

    @Test
    fun playbackControllerReportsStartAt3sPeriodicWatchtime30sAndFlushOnPauseWhenAuthenticated() = runBlocking {
        // Arrange: Wire MockEngine capturing /api/stats pings into InnerTubeClient -> PlaylistRepository -> PlaybackController
        val firedPings = mutableListOf<String>()
        val mockHttp = HttpClient(
            MockEngine { request ->
                val url = request.url.toString()
                if (url.contains("/api/stats/")) {
                    firedPings += url
                    respond(content = "", status = HttpStatusCode.NoContent)
                } else {
                    respond(content = "{}", status = HttpStatusCode.OK)
                }
            },
        )
        val client = InnerTubeClient(mockHttp)
        val repo = PlaylistRepository(createInMemoryDb(), client)
        val pid = repo.createTestPlaylist(
            title = "Watchtime Ping List",
            tracks = listOf(RemoteTrack("wt_1", "s1", "Tracked Song", "Artist", "5:00", 300)),
        )
        val tracks = repo.getTracks(pid)
        var fakeClockMs = 1_000_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            clockMsProvider = { fakeClockMs },
            streamResolverOverride = { _, vid, _ ->
                PlaybackInfo(
                    videoId = vid,
                    title = "Tracked Song",
                    artistName = "Artist",
                    streamUrl = "http://127.0.0.1:9/$vid.m4a?expire=9999999999",
                    durationSeconds = 300,
                    playbackTrackingUrl = "https://s.youtube.com/api/stats/playback?docid=$vid",
                    watchtimeTrackingUrl = "https://s.youtube.com/api/stats/watchtime?docid=$vid",
                )
            },
        )

        // Act 1: Play WITHOUT auth session -> 0 tracking pings emitted
        controller.playPlaylistWithResume(pid, tracks)
        delay(30L)
        controller.maybeReportYouTubeTracking(35_000L)
        controller.flushWatchtimeOnPauseOrSwitch(overridePositionMs = 35_000L)
        delay(20L)
        assertEquals(0, firedPings.size)

        // Act 2: Set authenticated session & play track -> ping at >=3s start, >=30s interval, and Pause flush
        controller.updateSession(
            AuthSession(
                cookies = mapOf("__Secure-3PAPISID" to "sap_ok", "SID" to "sid_ok", "__Secure-3PSID" to "psid_ok"),
            ),
        )
        controller.playAtIndex(0, explicitStartMs = 0L, forceFreshStream = true)
        delay(30L)

        // Below 3s -> no playback start ping yet
        controller.maybeReportYouTubeTracking(2_000L)
        delay(10L)
        assertEquals(0, firedPings.size)

        // Cross 3s -> playback start ping fires once
        fakeClockMs += 3_000L
        controller.maybeReportYouTubeTracking(3_200L)
        delay(20L)
        assertEquals(1, firedPings.size)
        assertTrue(firedPings[0].contains("/api/stats/playback"))
        assertTrue(firedPings[0].contains("cmt=3"))

        // Advance +31s -> periodic watchtime ping fires with st=3, et=34
        fakeClockMs += 31_000L
        controller.maybeReportYouTubeTracking(34_000L)
        delay(20L)
        assertEquals(2, firedPings.size)
        assertTrue(firedPings[1].contains("/api/stats/watchtime"))
        assertTrue(firedPings[1].contains("st=3"))
        assertTrue(firedPings[1].contains("et=34"))
        assertTrue(firedPings[1].contains("state=playing"))

        // Advance +14s and tap Pause -> flushes st=34, et=48, state=paused
        fakeClockMs += 14_000L
        controller.seekToMs(48_000L)
        controller.togglePlayPause()
        delay(30L)
        assertEquals(3, firedPings.size)
        assertTrue(firedPings[2].contains("/api/stats/watchtime"))
        assertTrue(firedPings[2].contains("st=34"))
        assertTrue(firedPings[2].contains("et=48"))
        assertTrue(firedPings[2].contains("state=paused"))

        controller.release()
        scope.cancel()
    }

    @Test
    fun threeDotMenuMarkWatchedUnmarkAndStartFromHereUpdateCycleSortingAndAutoRolloverOn100Percent() = runBlocking {
        // Arrange: Create 4-track playlist, track #4 gets watched >30s initially
        val repo = PlaylistRepository(createInMemoryDb())
        val pid = repo.createTestPlaylist(
            title = "3-Dot & Auto Cycle Series",
            tracks = (1..4).map { i ->
                RemoteTrack("td_$i", "st_$i", "Episode $i", "Author", "10:00", 600)
            },
        )
        val tracks = repo.getTracks(pid)

        // Act 1: "Đánh dấu là đã nghe" on Episode 2 pushes it to bottom keeping #originalIndex = 2
        val rolled1 = repo.markTrackPlayed(tracks[1], played = true, nowMs = 10_000L)
        val afterMark2 = orderPlaylistEntriesWatchedLast(
            entries = filterPlaylistTracks(repo.getTracks(pid), ""),
            trackProgressMap = repo.getAllPlaybackProgressMap(),
            cycleStartedAtMs = repo.getPlaylistById(pid)!!.cycleStartedAt,
        )

        // Assert 1
        assertFalse(rolled1)
        assertEquals(listOf("td_1", "td_3", "td_4", "td_2"), afterMark2.map { it.track.videoId })
        assertEquals(listOf(1, 3, 4, 2), afterMark2.map { it.originalIndex })

        // Act 2: Episode 4 is watched >=95% via live progress, then "Bắt đầu từ đây" at Episode 3 (index=2)
        // Must mark #1, #2 watched, UNMARK #3, #4 (clearing #4's progress!), and set resume to trackIndex=2, 0ms
        repo.upsertPlaybackProgress("td_4", positionMs = 575_000L, durationMs = 600_000L, updatedAtMs = 12_000L)
        val startHere = repo.markAllPreviousAsWatched(pid, targetTrackId = tracks[2].id, nowMs = 15_000L)
        val afterStartHereTracks = repo.getTracks(pid)
        val afterStartHereSorted = orderPlaylistEntriesWatchedLast(
            entries = filterPlaylistTracks(afterStartHereTracks, ""),
            trackProgressMap = repo.getAllPlaybackProgressMap(),
            cycleStartedAtMs = repo.getPlaylistById(pid)!!.cycleStartedAt,
        )

        // Assert 2: #3 and #4 are cleanly unmarked at the top; #1 and #2 moved to bottom; resume is at index 2 @ 0ms
        assertEquals(2L, startHere.resumeState.trackIndex)
        assertEquals(0L, startHere.resumeState.positionMs)
        assertEquals("td_3", startHere.resumeState.videoId)
        assertEquals(listOf("td_3", "td_4", "td_1", "td_2"), afterStartHereSorted.map { it.track.videoId })

        // Act 3: "Đánh dấu là chưa nghe" on Episode 1 returns it cleanly back to original position at top (#1, #3, #4, #2)
        repo.markTrackPlayed(afterStartHereTracks.first { it.videoId == "td_1" }, played = false, nowMs = 16_000L)
        val afterUnmark1 = orderPlaylistEntriesWatchedLast(
            entries = filterPlaylistTracks(repo.getTracks(pid), ""),
            trackProgressMap = repo.getAllPlaybackProgressMap(),
            cycleStartedAtMs = repo.getPlaylistById(pid)!!.cycleStartedAt,
        )
        assertEquals(listOf("td_1", "td_3", "td_4", "td_2"), afterUnmark1.map { it.track.videoId })

        // Act 4: Watch Episode 1, 3, 4 (with #2 already watched) -> 100% watched MUST auto advance to Cycle #2 & unmark all
        val curTracks = repo.getTracks(pid)
        assertFalse(repo.markTrackPlayed(curTracks[0], played = true, nowMs = 20_000L))
        assertFalse(repo.markTrackPlayed(curTracks[2], played = true, nowMs = 21_000L))
        val autoRolled = repo.markTrackPlayed(curTracks[3], played = true, nowMs = 22_000L)

        // Assert 4: Auto rollover into Cycle #2, completedCycles=1, all tracks unwatched & back in 0..3 order, resume @ index 0
        assertTrue(autoRolled)
        val plAfterRoll = repo.getPlaylistById(pid)!!
        val resumeAfterRoll = repo.getPlaylistResume(pid)!!
        val cycle2Tracks = repo.getTracks(pid)
        val cycle2Sorted = orderPlaylistEntriesWatchedLast(
            entries = filterPlaylistTracks(cycle2Tracks, ""),
            trackProgressMap = repo.getAllPlaybackProgressMap(),
            cycleStartedAtMs = resumeAfterRoll.cycleStartedAt,
        )
        assertEquals(2L, plAfterRoll.currentCycle)
        assertEquals(1L, plAfterRoll.completedCycles)
        assertEquals(0L, resumeAfterRoll.trackIndex)
        assertEquals(0L, resumeAfterRoll.positionMs)
        assertEquals("td_1", resumeAfterRoll.videoId)
        assertTrue(cycle2Tracks.all { it.isPlayedInCycle == 0L })
        assertEquals(listOf("td_1", "td_2", "td_3", "td_4"), cycle2Sorted.map { it.track.videoId })
    }

    @Test
    fun universalApkConfigDisablesResourceShrinkingAndPreservesMultiAbiAndReleaseKeystore() {
        // Arrange
        val projectRoot = File(".").absoluteFile.let { cur ->
            if (File(cur, "composeApp/build.gradle.kts").isFile) cur else File(cur, "..")
        }
        val gradleKts = File(projectRoot, "composeApp/build.gradle.kts").readText()

        // Single Universal APK config with R8, all ABIs (no abiFilters), legacy jniLibs packaging & fixed keystore + pure Android target
        assertTrue(gradleKts.contains("isShrinkResources = false"))
        assertTrue(gradleKts.contains("isMinifyEnabled = true"))
        assertTrue(gradleKts.contains("useLegacyPackaging = true"))
        assertFalse(gradleKts.contains("abiFilters"))
        assertTrue(gradleKts.contains("isEnable = false"))
        assertFalse(gradleKts.contains("""jvm("desktop")"""))
        assertFalse(gradleKts.contains("compose.desktop"))
        assertTrue(File(projectRoot, "keystore/ycube-release.jks").isFile)
    }

    @Test
    fun multiCriteriaPlaylistFilterFiltersArtistDurationAndCompletionStatus() {
        val tShortUnwatched = YouTubePlaylistTrack(1L, "PL_F", "f_1", null, "Short Solo", "Hoàng Dũng", "3:20", 200L, 0L, 0L, 0L, 0L)
        val tMediumProgress = YouTubePlaylistTrack(2L, "PL_F", "f_2", null, "Collab Mid", "Hoàng Dũng feat. Grey D", "12:00", 720L, 1L, 0L, 0L, 0L)
        val tLongDone = YouTubePlaylistTrack(3L, "PL_F", "f_3", null, "Long Story Completed", "Cậu Phát", "45:00", 2700L, 2L, 1L, 1L, 9000L)

        val tracks = listOf(tShortUnwatched, tMediumProgress, tLongDone)
        val progressMap = mapOf(
            "f_2" to PlaybackProgress("f_2", 180_000L, 720_000L, 25L, 0L, 5000L, 0L),
            "f_3" to PlaybackProgress("f_3", 2_700_000L, 2_700_000L, 100L, 1L, 9000L, 1L),
        )

        val artists = extractPlaylistArtists(tracks)
        assertEquals("Hoàng Dũng", artists.first())
        assertTrue("Grey D" in artists)
        assertTrue("Cậu Phát" in artists)

        val greyDMatches = filterPlaylistTracksMulti(
            tracks = tracks,
            selectedArtist = "Grey D",
            trackProgressMap = progressMap,
        )
        assertEquals(listOf("f_2"), greyDMatches.map { it.track.videoId })

        assertEquals(listOf("f_1"), filterPlaylistTracksMulti(tracks, durationFilter = PlaylistDurationFilter.SHORT).map { it.track.videoId })
        assertEquals(listOf("f_2"), filterPlaylistTracksMulti(tracks, durationFilter = PlaylistDurationFilter.MEDIUM).map { it.track.videoId })
        assertEquals(listOf("f_3"), filterPlaylistTracksMulti(tracks, durationFilter = PlaylistDurationFilter.LONG).map { it.track.videoId })

        assertEquals(
            listOf("f_1"),
            filterPlaylistTracksMulti(tracks, watchFilter = PlaylistWatchFilter.UNWATCHED, trackProgressMap = progressMap).map { it.track.videoId },
        )
        assertEquals(
            listOf("f_2"),
            filterPlaylistTracksMulti(tracks, watchFilter = PlaylistWatchFilter.IN_PROGRESS, trackProgressMap = progressMap).map { it.track.videoId },
        )
        assertEquals(
            listOf("f_3"),
            filterPlaylistTracksMulti(tracks, watchFilter = PlaylistWatchFilter.COMPLETED, trackProgressMap = progressMap).map { it.track.videoId },
        )
    }

    @Test
    fun advancedMultiChoiceFilterCombinesMultipleArtistsRangeChannelsAndWatchStatus() {
        val t1 = YouTubePlaylistTrack(1L, "PL_ADV", "a1", null, "Bài 1", "Hoàng Dũng", "4:00", 240L, 0L, 0L, 0L, 0L)
        val t2 = YouTubePlaylistTrack(2L, "PL_ADV", "a2", null, "Bài 2", "Hoàng Dũng feat. Grey D", "12:00", 720L, 1L, 0L, 0L, 0L)
        val t3 = YouTubePlaylistTrack(3L, "PL_ADV", "a3", null, "Bài 3", "Cậu Phát", "25:00", 1500L, 2L, 0L, 0L, 0L)
        val t4 = YouTubePlaylistTrack(4L, "PL_ADV", "a4", null, "Bài 4", "Cậu Phát", "45:00", 2700L, 3L, 1L, 1L, 9000L)
        val t5 = YouTubePlaylistTrack(5L, "PL_ADV", "a5", null, "Bài 5", "Đen Vâu", "10:00", 600L, 4L, 0L, 0L, 0L)

        val tracks = listOf(t1, t2, t3, t4, t5)
        val progressMap = mapOf(
            "a2" to PlaybackProgress("a2", 120_000L, 720_000L, 16L, 0L, 5000L, 0L),
            "a4" to PlaybackProgress("a4", 2_700_000L, 2_700_000L, 100L, 1L, 9000L, 1L),
        )

        // Artist facets split collab tokens and count accurately
        val artistCounts = extractPlaylistArtistCounts(tracks)
        assertEquals("Cậu Phát", artistCounts[0].label)
        assertEquals(2, artistCounts[0].count)
        assertEquals("Hoàng Dũng", artistCounts[1].label)
        assertEquals(2, artistCounts[1].count)

        // Channel facets count exact distinct channel names
        val channelCounts = extractPlaylistChannelCounts(tracks)
        assertEquals("Cậu Phát", channelCounts.first().label)
        assertEquals(2, channelCounts.first().count)
        assertTrue(channelCounts.any { it.label == "Hoàng Dũng feat. Grey D" && it.count == 1 })

        // Multi-choice Artist (OR across Hoàng Dũng + Cậu Phát) + Min/Max 5..30 minutes + Watch Status (Unwatched + InProgress)
        val combinedFilter = AdvancedPlaylistFilterState(
            minMinutesText = "5",
            maxMinutesText = "30",
            selectedArtists = setOf("Hoàng Dũng", "Cậu Phát"),
            watchStatuses = setOf(PlaylistWatchFilter.UNWATCHED, PlaylistWatchFilter.IN_PROGRESS),
        )
        val combinedRes = filterPlaylistTracksAdvanced(
            tracks = tracks,
            filter = combinedFilter,
            trackProgressMap = progressMap,
        )
        // t1 rejected (<5m), t4 rejected (>30m & completed), t5 rejected (artist), leaving t2 (12m, in-progress) & t3 (25m, unwatched)
        assertEquals(listOf("a2", "a3"), combinedRes.map { it.track.videoId })

        // Multi-choice Channels + Duration presets OR (< 5 phút + > 30 phút)
        val channelAndPresetFilter = AdvancedPlaylistFilterState(
            durationPresets = setOf(PlaylistDurationFilter.SHORT, PlaylistDurationFilter.LONG),
            selectedChannels = setOf("Hoàng Dũng", "Cậu Phát"),
        )
        val presetRes = filterPlaylistTracksAdvanced(
            tracks = tracks,
            filter = channelAndPresetFilter,
            trackProgressMap = progressMap,
        )
        assertEquals(listOf("a1", "a4"), presetRes.map { it.track.videoId })
    }

    @Test
    fun lumenThemeUsesBrandTealAndSettingsAllowAdjacentHelperTogglesCleanly() {
        assertEquals(Color(0xFF1FA6A0), LumenColors.Primary)

        val defaultConfig = ShuffleRuleConfig(avoidSameArtistAdjacent = true)
        assertFalse(isAllowAdjacentSameArtistChecked(defaultConfig))

        val allowed = applyAllowAdjacentSameArtistToggle(defaultConfig, allowAdjacentSameArtist = true)
        assertFalse(allowed.avoidSameArtistAdjacent)
        assertTrue(isAllowAdjacentSameArtistChecked(allowed))
    }

    @Test
    fun unifiedPreGainBoundsAndFlatLauncherVectorMatchLumenSpec() {
        assertEquals(0.0f, PRE_GAIN_MIN, 0.0001f)
        assertEquals(listOf(0.15f, 0.30f, 0.60f, 1.0f), PRE_GAIN_PRESETS)

        val projectRoot = File(".").absoluteFile.let { cur ->
            if (File(cur, "composeApp/build.gradle.kts").isFile) cur else File(cur, "..")
        }
        val fgXml = File(projectRoot, "composeApp/src/main/res/drawable/ic_launcher_foreground.xml")
        val bgXml = File(projectRoot, "composeApp/src/main/res/values/ic_launcher_background.xml")
        assertTrue(fgXml.isFile)
        assertTrue(bgXml.isFile)
        val fgContent = fgXml.readText()
        assertTrue(fgContent.contains("#1FA6A0"))
        assertFalse(fgContent.contains("gradient", ignoreCase = true))
        assertTrue(bgXml.readText().contains("#0B0F14"))
    }

    @Test
    fun shadcnComposeDependencyAndFlatPaletteTokensMatchSpec() {
        assertEquals(Color(0xFF0B0F14), LumenColors.Canvas)
        assertEquals(Color(0xFF151B23), LumenColors.SurfaceElevated)
        assertEquals(Color(0xFF1FA6A0), LumenColors.Primary)

        val projectRoot = File(".").absoluteFile.let { cur ->
            if (File(cur, "shared/build.gradle.kts").isFile) cur else File(cur, "..")
        }
        val sharedGradle = File(projectRoot, "shared/build.gradle.kts").readText()
        assertTrue(sharedGradle.contains("libs.shadcn.compose"))
        val catalogToml = File(projectRoot, "gradle/libs.versions.toml").readText()
        assertTrue(catalogToml.contains("""shadcn-compose = "0.2.13""""))
    }
}
