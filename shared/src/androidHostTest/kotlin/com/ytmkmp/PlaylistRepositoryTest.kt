package com.ytmkmp

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.PlaybackInfo
import com.ytmkmp.api.PlaylistPrivacy
import com.ytmkmp.api.RemotePlaylist
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.YouTubeHistoryItem
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.data.HistoryRepository
import com.ytmkmp.data.PlaylistRepository
import com.ytmkmp.db.YtmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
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
import com.ytmkmp.player.toQueueTrack
import com.ytmkmp.auth.mergeSessionWithLiveCookies
import com.ytmkmp.data.buildLiveHistoryDisplayList
import com.ytmkmp.data.findLatestWatchedTrackInPlaylist
import com.ytmkmp.data.interleaveHistoryStreams
import com.ytmkmp.ui.HistoryFilterTab
import com.ytmkmp.ui.filterPlaybackHistory
import com.ytmkmp.ui.filterUnifiedHistory
import com.ytmkmp.ui.filterPlaylistTracks
import com.ytmkmp.ui.formatSleepCountdown
import com.ytmkmp.ui.isHistoryItemWatched
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaylistRepositoryTest {
    private fun createInMemoryDb(): YtmDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YtmDatabase.Schema.create(driver)
        return YtmDatabase(driver)
    }

    private fun createInMemoryRepo(): PlaylistRepository = PlaylistRepository(createInMemoryDb())

    private suspend fun PlaylistRepository.seedDemoForTest() {
        loadDirectPlaylistForTest(
            playlist = RemotePlaylist("DEMO_FOCUS", "Late Night Coding", 8, null, true),
            tracks = listOf(
                Triple("d1", "Aruarian Dance", "Nujabes"),
                Triple("d2", "Feather", "Nujabes"),
                Triple("d3", "Resonance", "HOME"),
                Triple("d4", "Pyxis", "HOME"),
                Triple("d5", "Dayvan Cowboy", "Boards of Canada"),
                Triple("d6", "Roygbiv", "Boards of Canada"),
                Triple("d7", "Awake", "Tycho"),
                Triple("d8", "Voyager", "Daft Punk"),
            ).map { (vid, title, artist) ->
                RemoteTrack(vid, "set_$vid", title, artist, "3:45", 225)
            },
        )
        loadDirectPlaylistForTest(
            playlist = RemotePlaylist("DEMO_VAULT", "Curated Favorites", 1, null, true),
            tracks = listOf(RemoteTrack("v1", "set_v1", "Time", "Hans Zimmer", "4:35", 275)),
        )
    }

    private suspend fun PlaylistRepository.createTestPlaylist(
        id: String = "TEST_PL_${System.nanoTime()}",
        title: String,
        tracks: List<RemoteTrack>,
        isEditable: Boolean = true,
    ): String {
        loadDirectPlaylistForTest(
            playlist = RemotePlaylist(id, title, tracks.size, tracks.firstOrNull()?.thumbnailUrl, isEditable),
            tracks = tracks,
        )
        return id
    }

    @Test
    fun localSmartShuffleAndExplicitDeleteWorkOnDirectMemoryWithCycleAndProgressInSqlite() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()

        val initial = repo.getTracks("DEMO_FOCUS")
        assertEquals(8, initial.size)

        val shuffleResult = repo.smartShuffleLocal("DEMO_FOCUS")
        assertFalse(shuffleResult.syncedToRemote)
        assertEquals(0, shuffleResult.remoteMoves)
        assertEquals(8, shuffleResult.shufflePlan.shuffledCount)

        val toDelete = initial.take(2).map { it.id }.toSet()
        val removed = repo.removeDirectTracksLocallyForTest("DEMO_FOCUS", toDelete)
        assertEquals(2, removed)

        val remaining = repo.getTracks("DEMO_FOCUS")
        assertEquals(6, remaining.size)
        assertEquals((0L..5L).toList(), remaining.map { it.position })

        repo.removeDirectPlaylistLocallyForTest("DEMO_VAULT")
        val playlists = repo.getAllPlaylistsWithStats()
        assertTrue(playlists.none { it.playlist.id == "DEMO_VAULT" })
    }

    @Test
    fun sqliteDropsPlaylistCacheTablesWhilePreservingPlaybackProgressAndPlaylistCycleDirectlyFromYouTube() = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YtmDatabase.Schema.create(driver)
        val db = YtmDatabase(driver)

        val tables = mutableSetOf<String>()
        driver.executeQuery(
            null,
            "SELECT name FROM sqlite_master WHERE type='table'",
            { cursor ->
                while (cursor.next().value) {
                    cursor.getString(0)?.let { tables += it }
                }
                app.cash.sqldelight.db.QueryResult.Value(Unit)
            },
            0,
        )
        assertFalse("PlaylistEntity" in tables, "SQLite MUST NOT store PlaylistEntity cache")
        assertFalse("TrackEntity" in tables, "SQLite MUST NOT store TrackEntity cache")
        assertTrue("PlaybackProgress" in tables, "PlaybackProgress MUST be preserved")
        assertTrue("PlaylistCycle" in tables, "PlaylistCycle MUST be preserved")

        val engine = MockEngine { req ->
            val bodyStr = (req.body as? io.ktor.http.content.OutgoingContent.ByteArrayContent)
                ?.bytes()?.decodeToString() ?: req.body.toString()
            val payload = when {
                bodyStr.contains("FEmusic_liked_playlists") -> """
                    {
                      "contents": {
                        "gridRenderer": {
                          "items": [
                            {
                              "musicTwoRowItemRenderer": {
                                "title": {"runs": [{"text": "Truyện Đêm Khuya Direct"}]},
                                "subtitle": {"runs": [{"text": "Playlist • 3 songs"}]},
                                "navigationEndpoint": {"browseEndpoint": {"browseId": "VLPL_DIRECT_1"}},
                                "menu": {"menuRenderer": {"items": [
                                  {"menuServiceItemRenderer": {"serviceEndpoint": {"deletePlaylistEndpoint": {"playlistId": "PL_DIRECT_1"}}}}
                                ]}}
                              }
                            }
                          ]
                        }
                      }
                    }
                """.trimIndent()
                bodyStr.contains("FEplaylist_aggregation") -> """
                    {
                      "contents": {
                        "gridRenderer": {
                          "items": [
                            {
                              "gridPlaylistRenderer": {
                                "playlistId": "PL_SAVED_2",
                                "title": {"simpleText": "Saved Web Playlist"},
                                "videoCountText": {"runs": [{"text": "1 video"}]},
                                "shortBylineText": {"runs": [{"text": "Other Channel", "navigationEndpoint": {"browseEndpoint": {"browseId": "UC_OTHER"}}}]}
                              }
                            }
                          ]
                        }
                      }
                    }
                """.trimIndent()
                bodyStr.contains("VLPL_DIRECT_1") -> """
                    {
                      "header": {
                        "musicResponsiveHeaderRenderer": {
                          "title": {"runs": [{"text": "Truyện Đêm Khuya Direct"}]}
                        }
                      },
                      "contents": {
                        "musicPlaylistShelfRenderer": {
                          "contents": [
                            {
                              "musicResponsiveListItemRenderer": {
                                "playlistItemData": {"videoId": "yt_d1", "setVideoId": "set_d1"},
                                "flexColumns": [
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Tập 1"}]}}},
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Kênh A"}]}}}
                                ],
                                "fixedColumns": [
                                  {"musicResponsiveListItemFixedColumnRenderer": {"text": {"runs": [{"text": "10:00"}]}}}
                                ]
                              }
                            },
                            {
                              "musicResponsiveListItemRenderer": {
                                "playlistItemData": {"videoId": "yt_d2", "setVideoId": "set_d2"},
                                "flexColumns": [
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Tập 2"}]}}},
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Kênh A"}]}}}
                                ],
                                "fixedColumns": [
                                  {"musicResponsiveListItemFixedColumnRenderer": {"text": {"runs": [{"text": "12:00"}]}}}
                                ]
                              }
                            },
                            {
                              "musicResponsiveListItemRenderer": {
                                "playlistItemData": {"videoId": "yt_d3", "setVideoId": "set_d3"},
                                "flexColumns": [
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Tập 3"}]}}},
                                  {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Kênh A"}]}}}
                                ],
                                "fixedColumns": [
                                  {"musicResponsiveListItemFixedColumnRenderer": {"text": {"runs": [{"text": "15:00"}]}}}
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                """.trimIndent()
                else -> "{}"
            }
            respond(
                content = payload,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val session = AuthSession(cookies = mapOf("SAPISID" to "sap_test", "SID" to "sid_test"))
        val repo1 = PlaylistRepository(db, InnerTubeClient(HttpClient(engine)))

        // 1. Load playlists directly from YouTube (both YTM + FEplaylist_aggregation)
        val initialStats = repo1.fetchDirectLibraryPlaylists(session)
        assertEquals(listOf("PL_DIRECT_1", "PL_SAVED_2"), initialStats.map { it.playlist.id })
        assertTrue(initialStats.first { it.playlist.id == "PL_DIRECT_1" }.playlist.isEditable)
        assertFalse(initialStats.first { it.playlist.id == "PL_SAVED_2" }.playlist.isEditable)

        // 2. Load tracks directly, mark track 1 completed & advance cycle in SQLite
        val loadedTracks = repo1.fetchDirectPlaylistTracks(session, "PL_DIRECT_1")
        assertEquals(listOf("yt_d1", "yt_d2", "yt_d3"), loadedTracks.map { it.videoId })
        repo1.advanceToNextCycle("PL_DIRECT_1", nowMs = 50_000L)
        repo1.markTrackPlayed(loadedTracks[0], played = true, nowMs = 60_000L)

        // 3. New repository instance (cold restart -> zero in-memory playlists) loads fresh from YouTube & restores Cycle + Progress!
        val repo2 = PlaylistRepository(db, InnerTubeClient(HttpClient(engine)))
        assertTrue(repo2.getAllPlaylistsWithStats().isEmpty(), "Fresh repo starts with empty in-memory playlist cache")
        repo2.fetchDirectLibraryPlaylists(session)
        val restoredTracks = repo2.fetchDirectPlaylistTracks(session, "PL_DIRECT_1")
        val restoredStats = repo2.getAllPlaylistsWithStats().first { it.playlist.id == "PL_DIRECT_1" }

        assertEquals(2L, restoredStats.playlist.currentCycle)
        assertEquals(1L, restoredStats.playlist.completedCycles)
        assertEquals(1, restoredStats.playedTracks)
        assertEquals(listOf(1L, 0L, 0L), restoredTracks.map { it.isPlayedInCycle })
    }

    @Test
    fun createPlaylistStoresTracksLocally() = runBlocking {
        val repo = createInMemoryRepo()
        val tracks = listOf(
            RemoteTrack("vid1", null, "Song 1", "Artist 1", "3:10", 190),
            RemoteTrack("vid2", null, "Song 2", "Artist 2", "4:05", 245),
        )
        val newId = repo.createTestPlaylist(
            title = "My New Mix",
            tracks = tracks,
        )
        val saved = repo.getTracks(newId)
        assertEquals(2, saved.size)
        assertEquals(listOf("vid1", "vid2"), saved.map { it.videoId })
    }

    @Test
    fun playbackProgressUpsertAndReadWorkOnSqlite() = runBlocking {
        val repo = createInMemoryRepo()
        repo.upsertPlaybackProgress("vid_abc", positionMs = 42_500L, durationMs = 210_000L)

        val row = repo.getPlaybackProgress("vid_abc")
        assertEquals(42_500L, row?.positionMs)
        assertEquals(210_000L, row?.durationMs)

        repo.upsertPlaybackProgress("vid_abc", positionMs = 95_000L, durationMs = 210_000L)
        val updated = repo.getAllPlaybackProgressMap()["vid_abc"]
        assertEquals(95_000L, updated?.positionMs)
    }

    @Test
    fun perPlaylistResumeStateIsIndependentAcrossPlaylistsAndRestoresExactPosition() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()

        repo.upsertPlaylistResume(
            playlistId = "DEMO_FOCUS",
            videoId = "d3",
            trackIndex = 2,
            positionMs = 45_000L,
            durationMs = 225_000L,
            currentCycle = 2,
            completedCycles = 1,
            cycleStartedAt = 1_000L,
        )
        repo.upsertPlaylistResume(
            playlistId = "DEMO_VAULT",
            videoId = "v1",
            trackIndex = 0,
            positionMs = 90_000L,
            durationMs = 275_000L,
            currentCycle = 1,
            completedCycles = 0,
            cycleStartedAt = 2_000L,
        )

        val focusResume = repo.getPlaylistResume("DEMO_FOCUS")
        val vaultResume = repo.getPlaylistResume("DEMO_VAULT")
        assertNotNull(focusResume)
        assertNotNull(vaultResume)
        assertEquals("d3", focusResume.videoId)
        assertEquals(45_000L, focusResume.positionMs)
        assertEquals(2L, focusResume.currentCycle)
        assertEquals(1L, focusResume.completedCycles)
        assertEquals("v1", vaultResume.videoId)
        assertEquals(90_000L, vaultResume.positionMs)

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = PlatformAudioEngine()
        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = testScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )

        val focusTracks = repo.getTracks("DEMO_FOCUS")
        controller.playPlaylistWithResume("DEMO_FOCUS", focusTracks)
        kotlinx.coroutines.delay(50L)
        assertEquals("d3", controller.state.value.currentTrack?.videoId)
        assertEquals(2, controller.state.value.activeCycle)
        assertEquals(1, controller.state.value.activeCompletedCycles)
        assertEquals(45_000L, controller.progress.value.positionMs)

        // Ensure DEMO_VAULT resume remained intact
        assertEquals(90_000L, repo.getPlaylistResume("DEMO_VAULT")?.positionMs)

        repo.clearPlaylistResume("DEMO_FOCUS")
        assertNull(repo.getPlaylistResume("DEMO_FOCUS"))
        assertNotNull(repo.getPlaylistResume("DEMO_VAULT"))

        controller.release()
        testScope.cancel()
    }

    @Test
    fun advanceToNextCycleIncrementsCompletedCyclesAndResetsTrackProgress() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()

        val focusTracks = repo.getTracks("DEMO_FOCUS")
        repo.markTrackPlayed(focusTracks[0], true)
        repo.markTrackPlayed(focusTracks[1], true)
        repo.upsertPlaylistResume("DEMO_FOCUS", "d3", 2, 60_000L, 225_000L, 1, 0, 100L)

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = PlatformAudioEngine()
        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = testScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )

        controller.playPlaylistWithResume("DEMO_FOCUS", focusTracks)
        kotlinx.coroutines.delay(40L)

        controller.advanceActivePlaylistCycle("DEMO_FOCUS")
        kotlinx.coroutines.delay(40L)

        val updatedResume = repo.getPlaylistResume("DEMO_FOCUS")
        assertNotNull(updatedResume)
        assertEquals(2L, updatedResume.currentCycle)
        assertEquals(1L, updatedResume.completedCycles)
        assertEquals(0L, updatedResume.trackIndex)
        assertEquals(0L, updatedResume.positionMs)
        assertTrue(updatedResume.cycleStartedAt > 0L)

        val refreshedTracks = repo.getTracks("DEMO_FOCUS")
        assertTrue(refreshedTracks.all { it.isPlayedInCycle == 0L })
        assertEquals(2, controller.state.value.activeCycle)
        assertEquals(1, controller.state.value.activeCompletedCycles)
        assertEquals(0, controller.state.value.currentIndex)

        controller.release()
        testScope.cancel()
    }

    @Test
    fun playbackHistoryTracksPlayCountPositionOrderAndDelete() = runBlocking {
        val repo = createInMemoryRepo()
        val t1 = QueueTrack("k1", -1L, "REMOTE", "vid_1", null, "First Track", "Artist 1", "3:00", 180, "https://img/1.jpg")
        val t2 = QueueTrack("k2", -1L, "REMOTE", "vid_2", null, "Second Track", "Artist 2", "4:00", 240, "https://img/2.jpg")

        repo.recordPlaybackHistoryPlay(t1, positionMs = 0L, durationMs = 180_000L)
        kotlinx.coroutines.delay(5L)
        repo.recordPlaybackHistoryPlay(t2, positionMs = 0L, durationMs = 240_000L)
        kotlinx.coroutines.delay(5L)
        repo.recordPlaybackHistoryPlay(t1, positionMs = 10_000L, durationMs = 180_000L)
        repo.updatePlaybackHistoryPositionSync("vid_1", positionMs = 75_000L, durationMs = 180_000L)

        val history = repo.getPlaybackHistory()
        assertEquals(listOf("vid_1", "vid_2"), history.map { it.videoId })
        assertEquals(2L, history[0].playCount)
        assertEquals(75_000L, history[0].positionMs)
        assertEquals(1L, history[1].playCount)

        repo.deletePlaybackHistoryItem("vid_2")
        assertEquals(listOf("vid_1"), repo.getPlaybackHistory().map { it.videoId })

        repo.clearAllPlaybackHistory()
        assertTrue(repo.getPlaybackHistory().isEmpty())
    }

    @Test
    fun playbackSpeedAndColdStartSessionRestoreInPausedState() = runBlocking {
        val db = createInMemoryDb()
        val repo = PlaylistRepository(db)
        repo.seedDemoForTest()
        val tracks = repo.getTracks("DEMO_FOCUS")

        assertEquals(listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f), SUPPORTED_PLAYBACK_SPEEDS)
        assertEquals(listOf(0.15f, 0.30f, 0.60f, 1.0f), PRE_GAIN_PRESETS)

        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine1 = PlatformAudioEngine()
        val controller1 = PlaybackController(
            engine = engine1,
            repository = repo,
            scope = scope1,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )

        controller1.playPlaylistWithResume("DEMO_FOCUS", tracks)
        kotlinx.coroutines.delay(40L)
        controller1.setVolume(0.80f)
        controller1.setPreGainVolume(0.15f)
        assertEquals(0.80f * 0.15f, engine1.volume.value, 0.001f)
        controller1.setPlaybackSpeed(1.5f)
        controller1.seekToMs(35_000L)
        kotlinx.coroutines.delay(40L)
        controller1.flushSnapshotSync(overridePositionMs = 35_000L, overrideDurationMs = 225_000L)
        controller1.release()
        scope1.cancel()

        // Simulate Cold Start with a brand-new controller bound to the same SQLite database
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine2 = PlatformAudioEngine()
        val controller2 = PlaybackController(
            engine = engine2,
            repository = repo,
            scope = scope2,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )

        val restored = controller2.restoreColdStartSession()
        assertTrue(restored)
        assertFalse(controller2.state.value.isPlaying)
        assertEquals(1.5f, controller2.state.value.playbackSpeed)
        assertEquals(0.15f, controller2.state.value.preGainVolume, 0.001f)
        assertEquals(1.0f * 0.15f, engine2.volume.value, 0.001f)
        assertEquals("DEMO_FOCUS", controller2.state.value.activePlaylistId)
        assertEquals("d1", controller2.state.value.currentTrack?.videoId)
        assertEquals(8, controller2.state.value.queue.size)
        assertEquals(35_000L, controller2.progress.value.positionMs)

        // Verify lower/upper clamp bounds for preGainVolume
        controller2.setPreGainVolume(-0.1f)
        assertEquals(PRE_GAIN_MIN, controller2.state.value.preGainVolume, 0.0001f)
        controller2.setPreGainVolume(1.5f)
        assertEquals(PRE_GAIN_MAX, controller2.state.value.preGainVolume, 0.0001f)

        controller2.release()
        scope2.cancel()
    }

    @Test
    fun playbackControllerTogglesVideoModeAndResetsOnBackground() = runBlocking {
        val repo = createInMemoryRepo()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = PlatformAudioEngine()
        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = testScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )
        assertFalse(controller.state.value.videoMode)
        controller.toggleVideoMode()
        assertTrue(controller.state.value.videoMode)
        controller.ensureAudioOnlyOnBackground()
        assertFalse(controller.state.value.videoMode)

        controller.release()
        testScope.cancel()
    }

    @Test
    fun searchHistoryUpsertAndDeleteWorkOnSqlite() = runBlocking {
        val repo = createInMemoryRepo()
        repo.saveSearchQuery("lofi chill")
        kotlinx.coroutines.delay(5L)
        repo.saveSearchQuery("sơn tùng")
        val list1 = repo.getRecentSearchQueries()
        assertEquals(listOf("sơn tùng", "lofi chill"), list1)

        repo.deleteSearchQuery("lofi chill")
        val list2 = repo.getRecentSearchQueries()
        assertEquals(listOf("sơn tùng"), list2)
    }

    @Test
    fun sleepTimerCountdownPausesPlaybackAndSupportsCancel() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()
        val demoTracks = repo.getTracks("DEMO_FOCUS")

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = PlatformAudioEngine()
        val notifications = mutableListOf<String>()
        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = testScope,
            onNotify = { notifications += it },
            onTrackCompletedInPlaylist = {},
        )

        controller.playFromPlaylist(demoTracks, demoTracks.first())
        kotlinx.coroutines.delay(50L)
        assertTrue(controller.state.value.isPlaying)

        controller.startSleepTimerMinutes(15)
        assertEquals(SleepTimerMode.DURATION, controller.sleepTimer.value.mode)
        assertEquals(15 * 60_000L, controller.sleepTimer.value.totalDurationMs)
        assertTrue(controller.sleepTimer.value.isActive)

        controller.extendSleepTimerMinutes(5)
        assertTrue(controller.sleepTimer.value.remainingMs > 19 * 60_000L)

        controller.cancelSleepTimer()
        assertEquals(SleepTimerMode.OFF, controller.sleepTimer.value.mode)
        assertFalse(controller.sleepTimer.value.isActive)
        assertTrue(controller.state.value.isPlaying)

        controller.startSleepTimerMs(1_100L)
        assertEquals(SleepTimerMode.DURATION, controller.sleepTimer.value.mode)
        kotlinx.coroutines.delay(1_400L)
        assertFalse(controller.sleepTimer.value.isActive)
        assertFalse(controller.state.value.isPlaying)

        controller.release()
        testScope.cancel()
    }

    @Test
    fun sleepTimerFadeOutMultipliesPreGainAndRestoresPreGainVolumeAfterPause() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var fakeClockMs = 10_000L
        val masterVolume = 0.80f
        var preGainVolume = 0.25f
        var fadeScale = 1.0f
        fun effectiveVolume(): Float = (masterVolume * preGainVolume * fadeScale).coerceIn(0f, 1f)
        var paused = false

        val manager = SleepTimerManager(
            scope = scope,
            elapsedRealtimeProvider = { fakeClockMs },
            onSchedulePlatformTimer = {},
            onSetPlatformEndOfTrack = {},
            onCancelPlatformTimer = {},
            onFadeScaleChanged = { fadeScale = it },
            onPausePlayback = { paused = true },
            onNotify = {},
        )

        manager.startDurationMs(6_000L)
        kotlinx.coroutines.delay(50L)
        assertEquals(0.20f, effectiveVolume(), 0.001f)

        // Move inside 5-second fade-out window (~2.5s left -> fadeScale ~0.5 -> effective ~0.10)
        fakeClockMs += 3_500L
        kotlinx.coroutines.delay(600L)
        assertTrue(effectiveVolume() in 0.06f..0.14f, "Expected faded volume in 0.06..0.14 but was ${effectiveVolume()}")
        assertFalse(paused)

        // Adjusting preGainVolume mid-fade should still preserve the new preGainVolume
        preGainVolume = 0.15f

        // Extend by +5 minutes during fade-out should restore fadeScale=1.0 -> 0.80 * 0.15 = 0.12
        manager.extendByMinutes(5)
        assertEquals(1.0f, fadeScale, 0.0001f)
        assertEquals(0.80f * 0.15f, effectiveVolume(), 0.001f)
        assertTrue(manager.state.value.remainingMs > 290_000L)

        // Trigger expiry cleanly and verify fadeScale=1.0 and preGainVolume (0.15f) remain intact after pause
        manager.startDurationMs(1_000L)
        fakeClockMs += 1_100L
        kotlinx.coroutines.delay(250L)
        assertTrue(paused)
        assertFalse(manager.state.value.isActive)
        assertEquals(0.15f, preGainVolume, 0.0001f)
        assertEquals(0.80f * 0.15f, effectiveVolume(), 0.001f)

        manager.release()
        scope.cancel()
    }

    @Test
    fun sleepTimerEndOfCurrentTrackPausesInsteadOfAdvancing() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = PlatformAudioEngine()
        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = testScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )

        val short1 = QueueTrack("q1", -1L, "DEMO_TEST", "d1", null, "Short 1", "Artist", "0:02", 2, null)
        val short2 = QueueTrack("q2", -1L, "DEMO_TEST", "d2", null, "Short 2", "Artist", "0:02", 2, null)
        controller.playSingleTrack(short1)
        controller.enqueueTrack(short2)
        kotlinx.coroutines.delay(50L)
        assertEquals(0, controller.state.value.currentIndex)
        assertTrue(controller.state.value.isPlaying)

        controller.startSleepAfterCurrentTrack()
        assertEquals(SleepTimerMode.END_OF_TRACK, controller.sleepTimer.value.mode)

        kotlinx.coroutines.delay(2_400L)
        assertFalse(controller.sleepTimer.value.isActive)
        assertFalse(controller.state.value.isPlaying)
        assertEquals(0, controller.state.value.currentIndex)

        assertEquals("05:00", formatSleepCountdown(300_000L))
        assertEquals("1:00:00", formatSleepCountdown(3_600_000L))

        controller.release()
        testScope.cancel()
    }

    @Test
    fun playbackLogRotationSanitizationAndClearWorkOnSqlite() = runBlocking {
        val redacted = PlaylistRepository.sanitizeLogDetail(
            "SAPISID=abc_secret_123; HSID=hsid_secret; Cookie=sid_cookie; Authorization=bearer_tok; track=Ok",
        )
        assertFalse(redacted.contains("abc_secret_123"))
        assertFalse(redacted.contains("hsid_secret"))
        assertFalse(redacted.contains("sid_cookie"))
        assertFalse(redacted.contains("bearer_tok"))
        assertTrue(redacted.contains("SAPISID=[REDACTED]"))
        assertTrue(redacted.contains("Authorization=[REDACTED]"))
        assertTrue(redacted.contains("track=Ok"))

        val repo = createInMemoryRepo()
        for (i in 1..15) {
            kotlinx.coroutines.delay(2L)
            repo.logPlaybackEvent(
                eventType = "EVT_$i",
                playlistId = "DEMO_FOCUS",
                videoId = "d1",
                positionMs = i * 1_000L,
                detail = "SID=hidden_$i msg=$i",
                maxEntries = 10L,
            )
        }

        val logs = repo.getRecentPlaybackLogs(limit = 50L)
        assertEquals(10, logs.size)
        assertEquals("EVT_15", logs.first().eventType)
        assertEquals("EVT_6", logs.last().eventType)
        assertTrue(logs.none { it.detail.contains("hidden_") })

        repo.clearPlaybackLogs()
        assertTrue(repo.getRecentPlaybackLogs().isEmpty())
    }

    @Test
    fun flushSnapshotSyncWritesDiagnosticLogWithReason() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()
        val tracks = repo.getTracks("DEMO_FOCUS")

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = testScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )

        controller.playFromPlaylist(tracks, tracks.first())
        kotlinx.coroutines.delay(40L)
        controller.setPreGainVolume(0.30f)
        controller.setPlaybackSpeed(1.25f)
        controller.flushSnapshotSync(
            overridePositionMs = 44_321L,
            overrideDurationMs = 200_000L,
            reason = "TASK_REMOVED",
        )

        val logs = repo.getRecentPlaybackLogs(limit = 20L)
        val flushLog = logs.firstOrNull { it.eventType == "TASK_REMOVED" }
        assertNotNull(flushLog)
        assertEquals("DEMO_FOCUS", flushLog.playlistId)
        assertEquals(44_321L, flushLog.positionMs)
        assertTrue(flushLog.detail.contains("speed=1.25"))
        assertTrue(flushLog.detail.contains("preGain=0.3"))

        controller.release()
        val afterReleaseLogs = repo.getRecentPlaybackLogs(limit = 20L)
        assertTrue(afterReleaseLogs.any { it.eventType == "APP_RELEASE" })
        testScope.cancel()
    }

    @Test
    fun filterPlaylistTracksPreservesOriginalIndexAndPlaysExactTrack() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()
        val tracks = repo.getTracks("DEMO_FOCUS")

        val allEntries = filterPlaylistTracks(tracks, "")
        assertEquals(8, allEntries.size)
        assertEquals((1..8).toList(), allEntries.map { it.originalIndex })

        val byArtist = filterPlaylistTracks(tracks, "tycho")
        assertEquals(1, byArtist.size)
        assertEquals(7, byArtist.first().originalIndex)
        assertEquals("d7", byArtist.first().track.videoId)

        val multiToken = filterPlaylistTracks(tracks, "  boards   roygbiv ")
        assertEquals(1, multiToken.size)
        assertEquals(6, multiToken.first().originalIndex)
        assertEquals("d6", multiToken.first().track.videoId)

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = testScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )
        controller.playFromPlaylist(tracks, byArtist.first().track)
        kotlinx.coroutines.delay(40L)
        assertEquals(8, controller.state.value.queue.size)
        assertEquals(6, controller.state.value.currentIndex)
        assertEquals("d7", controller.state.value.currentTrack?.videoId)

        controller.release()
        testScope.cancel()
    }

    @Test
    fun createPlaylistAndSingleTrackResumePreserveExactOrderAndMilliseconds() = runBlocking {
        val repo = createInMemoryRepo()
        val ordered = (0..4).map { idx ->
            RemoteTrack(
                videoId = "ord_$idx",
                setVideoId = null,
                title = "Ordered Song $idx",
                artistName = "Artist $idx",
                duration = "3:20",
                durationSeconds = 200,
            )
        }
        val clonedId = repo.createTestPlaylist(
            title = "Ordered Clone",
            tracks = ordered,
        )
        val stored = repo.getTracks(clonedId)
        assertEquals(listOf("ord_0", "ord_1", "ord_2", "ord_3", "ord_4"), stored.map { it.videoId })
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L), stored.map { it.position })

        // Verify single track playback resumes at exact milliseconds instead of truncated seconds
        repo.upsertPlaybackProgress("d3", positionMs = 123_456L, durationMs = 225_000L)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = testScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )
        val demoResumeTrack = QueueTrack("single_d3", -1L, "DEMO_TEST", "d3", null, "Resonance", "HOME", "3:45", 225, null)
        controller.playSingleTrack(demoResumeTrack, startPositionMs = 123_456L)
        kotlinx.coroutines.delay(50L)
        assertEquals("d3", controller.state.value.currentTrack?.videoId)
        assertTrue(
            controller.progress.value.positionMs in 123_456L..125_000L,
            "Expected exact ms resume >= 123456, got ${controller.progress.value.positionMs}",
        )

        controller.release()
        testScope.cancel()
    }

    @Test
    fun smartRewindAppliesAfterIdleAndSkipsRecentPauseOrOutOfRange() = runBlocking {
        // Pure helper boundaries
        val tooEarly = computeSmartResumePosition(4_000L, 200_000L, 1_000L, nowMs = 900_000L)
        assertEquals(0L, tooEarly.positionMs)
        assertFalse(tooEarly.didRewind)

        val stillMidway95 = computeSmartResumePosition(190_000L, 200_000L, 1_000L, nowMs = 900_000L)
        assertTrue(stillMidway95.positionMs > 0L)

        val nearEnd = computeSmartResumePosition(198_500L, 200_000L, 1_000L, nowMs = 900_000L)
        assertEquals(0L, nearEnd.positionMs)

        val recent = computeSmartResumePosition(60_000L, 200_000L, 100_000L, nowMs = 300_000L)
        assertEquals(60_000L, recent.positionMs)
        assertFalse(recent.didRewind)

        val idle = computeSmartResumePosition(
            positionMs = 60_000L,
            durationMs = 200_000L,
            lastActivityAtMs = 100_000L,
            nowMs = 100_000L + 11L * 60_000L,
        )
        assertTrue(idle.didRewind)
        assertEquals(PlaybackController.SMART_REWIND_DURATION_MS, idle.rewoundByMs)
        assertEquals(60_000L - PlaybackController.SMART_REWIND_DURATION_MS, idle.positionMs)

        // End-to-end with PlaybackController & playlist resume + in-memory pause/resume
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()
        val tracks = repo.getTracks("DEMO_FOCUS")

        var fakeClockMs = 5_000_000L
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val notifications = mutableListOf<String>()
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = testScope,
            onNotify = { notifications += it },
            onTrackCompletedInPlaylist = {},
            clockMsProvider = { fakeClockMs },
        )

        // Play, seek to 60s, pause -> advance clock 12 min -> resume -> verify 7s rewind!
        controller.playPlaylistWithResume("DEMO_FOCUS", tracks)
        kotlinx.coroutines.delay(40L)
        controller.seekToMs(60_000L)
        controller.togglePlayPause() // pause at fakeClockMs = 5_000_000L
        assertFalse(controller.state.value.isPlaying)

        fakeClockMs += 12L * 60_000L // idle > 10 min
        controller.togglePlayPause() // resume
        kotlinx.coroutines.delay(40L)
        assertTrue(controller.state.value.isPlaying)
        assertTrue(
            controller.progress.value.positionMs in 52_000L..55_000L,
            "Expected ~53s after 7s smart rewind from 60s, got ${controller.progress.value.positionMs}",
        )
        assertTrue(notifications.any { it.contains("Tự lùi") })

        controller.release()
        testScope.cancel()
    }

    @Test
    fun repeatModesOffOneAllBehaveCorrectlyAcrossPlaylistEndAndCycles() = runBlocking {
        val db = createInMemoryDb()
        val repo = PlaylistRepository(db)
        val shortRemote = listOf(
            RemoteTrack("d1", null, "Short One", "Artist A", "0:02", 2),
            RemoteTrack("d2", null, "Short Two", "Artist B", "0:02", 2),
        )
        val pid = repo.createTestPlaylist(
            title = "Repeat Mix",
            tracks = shortRemote,
        )
        val tracks = repo.getTracks(pid)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = { finished ->
                val match = repo.getTracks(pid).firstOrNull { it.id == finished.localTrackId }
                if (match != null) repo.markTrackPlayed(match, true)
            },
        )

        controller.playFromPlaylist(tracks, tracks.first(), playlistIdOverride = pid)
        kotlinx.coroutines.delay(50L)

        // Cycle 1: OFF -> ONE
        controller.cycleRepeatMode()
        assertEquals(RepeatMode.ONE, controller.state.value.repeatMode)
        kotlinx.coroutines.delay(2_400L)
        assertEquals(0, controller.state.value.currentIndex)
        assertEquals("d1", controller.state.value.currentTrack?.videoId)
        assertTrue(controller.state.value.isPlaying)

        // Cycle 2: ONE -> ALL (end of last track in playlist advances Cycle & keeps playing at track 0)
        controller.cycleRepeatMode()
        assertEquals(RepeatMode.ALL, controller.state.value.repeatMode)
        controller.playAtIndex(1, explicitStartMs = 0L)
        kotlinx.coroutines.delay(2_400L)
        assertEquals(0, controller.state.value.currentIndex)
        assertEquals("d1", controller.state.value.currentTrack?.videoId)
        assertTrue(controller.state.value.isPlaying)
        assertTrue(controller.state.value.activeCycle >= 2)
        assertTrue(controller.state.value.activeCompletedCycles >= 1)

        // Cycle 3: ALL -> OFF (persist mode verification + stops cleanly at end of playlist)
        controller.cycleRepeatMode()
        assertEquals(RepeatMode.OFF, controller.state.value.repeatMode)
        controller.playAtIndex(1, explicitStartMs = 0L)
        kotlinx.coroutines.delay(2_400L)
        assertFalse(controller.state.value.isPlaying)
        assertTrue(controller.state.value.statusNote?.contains("Không lặp") == true)

        // Verify RepeatMode survives Cold Start restore
        controller.cycleRepeatMode() // ONE
        assertEquals(RepeatMode.ONE, controller.state.value.repeatMode)
        controller.flushSnapshotSync(overridePositionMs = 1_000L, overrideDurationMs = 2_000L)
        controller.release()
        scope.cancel()

        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller2 = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope2,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )
        assertTrue(controller2.restoreColdStartSession())
        assertEquals(RepeatMode.ONE, controller2.state.value.repeatMode)
        controller2.release()
        scope2.cancel()
    }

    @Test
    fun quickSeekButtonsMoveAndClampPositionAccurately() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()
        val tracks = repo.getTracks("DEMO_FOCUS")

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = testScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )

        controller.playFromPlaylist(tracks, tracks.first())
        kotlinx.coroutines.delay(40L)
        controller.seekToMs(15_000L)
        assertEquals(15_000L, controller.progress.value.positionMs)

        controller.seekByMs(-10_000L)
        assertEquals(5_000L, controller.progress.value.positionMs)

        controller.seekByMs(-10_000L)
        assertEquals(0L, controller.progress.value.positionMs)

        controller.seekByMs(30_000L)
        assertEquals(30_000L, controller.progress.value.positionMs)

        controller.seekByMs(10_000L)
        assertEquals(40_000L, controller.progress.value.positionMs)

        controller.seekByMs(500_000L)
        assertEquals(225_000L, controller.progress.value.positionMs)

        controller.release()
        testScope.cancel()
    }

    @Test
    fun syncFromEngineSnapshotReconcilesPlayPauseAndDroppedServiceWithoutMismatch() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()
        val tracks = repo.getTracks("DEMO_FOCUS")

        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ctrl1 = PlaybackController(PlatformAudioEngine(), repo, scope1, {}, {})
        ctrl1.playFromPlaylist(tracks, tracks[2]) // d3
        kotlinx.coroutines.delay(40L)
        ctrl1.seekToMs(50_000L)
        ctrl1.flushSnapshotSync(overridePositionMs = 50_000L, overrideDurationMs = 225_000L)
        ctrl1.release()
        scope1.cancel()

        // Activity recreated while PlaybackService kept playing in background
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ctrl2 = PlaybackController(PlatformAudioEngine(), repo, scope2, {}, {})
        assertTrue(ctrl2.restoreColdStartSession())
        assertFalse(ctrl2.state.value.isPlaying)

        ctrl2.syncFromEngineSnapshot(
            EngineLiveSnapshot(
                mediaId = "d3",
                isPlaying = true,
                isBuffering = false,
                positionMs = 82_000L,
                durationMs = 225_000L,
            ),
        )
        assertTrue(ctrl2.state.value.isPlaying)
        assertTrue(ctrl2.state.value.streamResolved)
        assertEquals("d3", ctrl2.state.value.currentTrack?.videoId)
        assertEquals(82_000L, ctrl2.progress.value.positionMs)

        // System / XOS kills background service: UI must cleanly sync back to paused (no stale Playing icon)
        ctrl2.syncFromEngineSnapshot(
            EngineLiveSnapshot(
                mediaId = null,
                isPlaying = false,
                isBuffering = false,
                positionMs = 82_000L,
                durationMs = 225_000L,
            ),
        )
        assertFalse(ctrl2.state.value.isPlaying)
        assertFalse(ctrl2.state.value.streamResolved)
        assertEquals(82_000L, repo.getPlaybackProgress("d3")?.positionMs)

        ctrl2.release()
        scope2.cancel()
    }

    @Test
    fun persistentSigningKeystoreExistsAndMatchesExpectedCertificateSha256() {
        val rootDir = listOf(File("."), File(".."))
            .firstOrNull { File(it, "keystore/ycube-release.jks").isFile }
            ?: error("Could not locate keystore/ycube-release.jks")

        val propsFile = File(rootDir, "keystore/keystore.properties")
        assertTrue(propsFile.isFile)
        val props = Properties().apply { propsFile.inputStream().use { load(it) } }
        val jksFile = File(rootDir, "keystore/${props.getProperty("storeFile")}")
        assertTrue(jksFile.isFile)

        val ks = KeyStore.getInstance("PKCS12")
        jksFile.inputStream().use { ks.load(it, props.getProperty("storePassword").toCharArray()) }
        val cert = ks.getCertificate(props.getProperty("keyAlias"))
        assertNotNull(cert)
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(cert.encoded)
            .joinToString(":") { "%02X".format(it) }
        assertEquals(
            "75:CF:6B:F5:AB:E1:78:3F:01:93:C2:45:5F:22:E8:6E:4B:7F:D0:1D:04:99:E3:21:2D:D0:3C:9E:50:19:6B:1F",
            sha256,
        )

        val gradleConfig = File(rootDir, "composeApp/build.gradle.kts").readText()
        assertTrue(gradleConfig.contains("""create("release")"""))
        assertTrue(gradleConfig.contains("isShrinkResources = false"))
    }

    @Test
    fun youtubeHistoryMergePreservesNewerLocalProgressAndUpdatesYouTubeBadges() = runBlocking {
        val repo = createInMemoryRepo()

        // Track A already has meaningful local progress (180s) before first YT sync
        val baseTime = 10_000_000L
        repo.upsertPlaybackProgress("yt_a", positionMs = 180_000L, durationMs = 300_000L, updatedAtMs = baseTime - 5_000L)

        val remoteItems1 = listOf(
            YouTubeHistoryItem(
                videoId = "yt_a",
                title = "Audio Truyện A",
                artistName = "Kênh A",
                duration = "5:00",
                durationSeconds = 300,
                durationMs = 300_000L,
                thumbnailUrl = "https://img/a.jpg",
                percentDurationWatched = 25,
                watchedPositionMs = 75_000L,
            ),
            YouTubeHistoryItem(
                videoId = "yt_b",
                title = "Podcast B",
                artistName = "Kênh B",
                duration = "4:00",
                durationSeconds = 240,
                durationMs = 240_000L,
                thumbnailUrl = "https://img/b.jpg",
                percentDurationWatched = 50,
                watchedPositionMs = 120_000L,
            ),
        )
        repo.mergeYouTubeHistoryItems(remoteItems1, syncNowMs = baseTime)

        val progA = repo.getPlaybackProgress("yt_a")
        val progB = repo.getPlaybackProgress("yt_b")
        assertNotNull(progA)
        assertNotNull(progB)
        // Local 180_000L must NOT be overwritten by older/lower YT 75_000L, yet badge is marked!
        assertEquals(180_000L, progA.positionMs)
        assertEquals(1L, progA.isWatchedOnYouTube)
        assertEquals(25L, progA.youtubePercentWatched)

        assertEquals(120_000L, progB.positionMs)
        assertEquals(1L, progB.isWatchedOnYouTube)
        assertEquals(50L, progB.youtubePercentWatched)

        // Simulate local play on a third item (local_only) -> NOT marked as YouTube
        repo.recordPlaybackHistoryPlay(
            QueueTrack("k_loc", -1L, "REMOTE", "local_only", null, "Bài hát Local", "Nghệ sĩ L", "3:00", 180, null),
            positionMs = 45_000L,
            durationMs = 180_000L,
        )

        val allHist = repo.getPlaybackHistory()
        assertEquals(3, allHist.size)
        val ytOnly = filterPlaybackHistory(allHist, HistoryFilterTab.YOUTUBE)
        assertEquals(setOf("yt_a", "yt_b"), ytOnly.map { it.videoId }.toSet())

        // Simulate user watching yt_b further on YouTube (85%) while advancing yt_a locally after baseTime
        repo.upsertPlaybackProgress("yt_a", positionMs = 210_000L, durationMs = 300_000L, updatedAtMs = baseTime + 20_000L)
        repo.mergeYouTubeHistoryItems(
            listOf(
                remoteItems1[0].copy(percentDurationWatched = 40, watchedPositionMs = 120_000L),
                remoteItems1[1].copy(percentDurationWatched = 85, watchedPositionMs = 204_000L),
            ),
            syncNowMs = baseTime + 60_000L,
        )
        assertEquals(210_000L, repo.getPlaybackProgress("yt_a")?.positionMs)
        assertEquals(204_000L, repo.getPlaybackProgress("yt_b")?.positionMs)
        assertEquals(85L, repo.getPlaybackProgress("yt_b")?.youtubePercentWatched)
    }

    @Test
    fun longPauseStreamRecoveryAndNotificationResumePreservePositionAndQueue() = runBlocking {
        val repo = createInMemoryRepo()
        val plId = repo.createTestPlaylist(
            title = "Long Audio Series",
            tracks = listOf(
                RemoteTrack("long_vid_01", null, "Episode 1", "Author", "30:00", 1800),
                RemoteTrack("long_vid_02", null, "Episode 2", "Author", "30:00", 1800),
            ),
        )
        val tracks = repo.getTracks(plId)

        var fakeClockMs = 1_000_000L
        var streamFetchCount = 0
        val resolvedUrls = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = PlatformAudioEngine()

        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            clockMsProvider = { fakeClockMs },
            streamResolverOverride = { _, videoId, videoMode ->
                streamFetchCount++
                val url = "http://127.0.0.1:9/${videoId}_${streamFetchCount}.m4a?expire=9999999999"
                resolvedUrls += url
                PlaybackInfo(
                    videoId = videoId,
                    title = "Episode 1",
                    artistName = "Author",
                    streamUrl = url,
                    mimeType = if (videoMode) "video/mp4" else "audio/mp4",
                    durationSeconds = 1800,
                    isVideoStream = videoMode,
                )
            },
        )

        controller.playPlaylistWithResume(plId, tracks)
        kotlinx.coroutines.delay(50L)
        assertEquals(1, streamFetchCount)
        assertEquals("long_vid_01", controller.state.value.currentTrack?.videoId)
        assertEquals(2, controller.state.value.queue.size)

        // Simulate playing up to 240s, pausing, and reconciling snapshot in background (must NOT overwrite pause timestamp!)
        controller.seekToMs(240_000L)
        controller.syncFromEngineSnapshot(
            EngineLiveSnapshot(
                mediaId = "long_vid_01",
                isPlaying = false,
                isBuffering = false,
                positionMs = 240_000L,
                durationMs = 1_800_000L,
            ),
        )
        assertFalse(controller.state.value.isPlaying)

        // Advance clock 12 minutes (>= LONG_PAUSE_STREAM_REFRESH_MS & >= SMART_REWIND_IDLE_THRESHOLD_MS)
        fakeClockMs += 12L * 60_000L
        // Even if Android Activity resumes and calls syncFromEngineSnapshot again, pause age must remain intact!
        controller.syncFromEngineSnapshot(
            EngineLiveSnapshot(
                mediaId = "long_vid_01",
                isPlaying = false,
                isBuffering = false,
                positionMs = 240_000L,
                durationMs = 1_800_000L,
            ),
        )

        val fetchBeforeResume = streamFetchCount
        controller.togglePlayPause()
        kotlinx.coroutines.delay(50L)
        assertTrue(streamFetchCount > fetchBeforeResume, "Expected fresh stream fetch after long pause")
        assertEquals(240_000L - PlaybackController.SMART_REWIND_DURATION_MS, controller.progress.value.positionMs)
        assertEquals(2, controller.state.value.queue.size)
        assertEquals(plId, controller.state.value.activePlaylistId)

        // Simulate Media3 throwing error after resuming stale socket -> auto recovery re-fetches cleanly
        val fetchBeforeError = streamFetchCount
        controller.seekToMs(310_000L)
        engine.onStreamPlaybackFailed?.invoke("HTTP 403 Forbidden")
        kotlinx.coroutines.delay(50L)
        assertTrue(streamFetchCount > fetchBeforeError, "Expected auto stream recovery after playback error")
        assertEquals(310_000L, controller.progress.value.positionMs)
        assertEquals("long_vid_01", controller.state.value.currentTrack?.videoId)

        // Simulate service dropped (mediaId = null) while paused, then notification Play pressed
        controller.syncFromEngineSnapshot(
            EngineLiveSnapshot(
                mediaId = null,
                isPlaying = false,
                isBuffering = false,
                positionMs = 310_000L,
                durationMs = 1_800_000L,
            ),
        )
        assertFalse(controller.state.value.streamResolved)
        val fetchBeforeNotifPlay = streamFetchCount
        engine.onPlayRequestedWhenIdle?.invoke()
        kotlinx.coroutines.delay(50L)
        assertTrue(streamFetchCount > fetchBeforeNotifPlay, "Expected recovery when notification Play pressed while idle")
        assertEquals("long_vid_01", controller.state.value.currentTrack?.videoId)

        controller.release()
        scope.cancel()
    }

    @Test
    fun watchedOver30SecondsAndShortVideoRuleAppliesToLocalAndYouTubeHistory() = runBlocking {
        // Unfinished tracks (including >30s, 80%, or 95%) are NOT marked watched
        assertFalse(isConsideredWatched(positionMs = 30_000L, durationMs = 240_000L))
        assertFalse(isConsideredWatched(positionMs = 30_001L, durationMs = 240_000L))
        assertFalse(isConsideredWatched(positionMs = 16_000L, durationMs = 20_000L)) // 80%
        assertFalse(isConsideredWatched(positionMs = 228_000L, durationMs = 240_000L)) // 95% still NOT watched
        assertFalse(isConsideredWatched(positionMs = 3_420_000L, durationMs = 3_600_000L)) // 95% of 60min NOT watched

        // Only 100% / <=2s remaining marks watched
        assertTrue(isConsideredWatched(positionMs = 239_000L, durationMs = 240_000L))
        assertTrue(isConsideredWatched(positionMs = 18_500L, durationMs = 20_000L))

        // YouTube history synced with percentDurationWatched < 100% stays unwatched; 100% marks watched
        assertFalse(
            isConsideredWatched(
                positionMs = 0L,
                durationMs = 300_000L,
                youtubePercentWatched = 95L,
                isWatchedOnYouTube = true,
            ),
        )
        assertTrue(
            isConsideredWatched(
                positionMs = 0L,
                durationMs = 300_000L,
                youtubePercentWatched = 100L,
                isWatchedOnYouTube = true,
            ),
        )

        val repo = createInMemoryRepo()
        repo.recordPlaybackHistoryPlay(
            QueueTrack("k1", -1L, "REMOTE", "loc_watched", null, "Local 100%", "Artist", "3:00", 180, null),
            positionMs = 179_000L,
            durationMs = 180_000L,
        )
        repo.recordPlaybackHistoryPlay(
            QueueTrack("k2", -1L, "REMOTE", "loc_unwatched", null, "Local 45s", "Artist", "3:00", 180, null),
            positionMs = 45_000L,
            durationMs = 180_000L,
        )
        repo.mergeYouTubeHistoryItems(
            listOf(
                YouTubeHistoryItem(
                    videoId = "yt_watched_100",
                    title = "YT Watched 100%",
                    artistName = "Channel",
                    duration = "5:00",
                    durationSeconds = 300,
                    durationMs = 300_000L,
                    thumbnailUrl = null,
                    percentDurationWatched = 100,
                    watchedPositionMs = 300_000L,
                ),
                YouTubeHistoryItem(
                    videoId = "yt_watched_40",
                    title = "YT In Progress 40%",
                    artistName = "Channel",
                    duration = "5:00",
                    durationSeconds = 300,
                    durationMs = 300_000L,
                    thumbnailUrl = null,
                    percentDurationWatched = 40,
                    watchedPositionMs = 120_000L,
                ),
            ),
            syncNowMs = 50_000L,
        )

        val all = repo.getPlaybackHistory()
        assertEquals(2, all.count(::isHistoryItemWatched))
        val unWatchedOnly = filterPlaybackHistory(all, HistoryFilterTab.LOCAL, hideWatched = true)
        assertEquals(listOf("yt_watched_40"), unWatchedOnly.map { it.videoId })
    }

    @Test
    fun cycleResetClearsStrikeThroughForNewCycleWhilePreservingTotalHistoryAndCounters() = runBlocking {
        val repo = createInMemoryRepo()
        val pid = repo.createTestPlaylist(
            title = "Audiobook Cycle",
            tracks = listOf(
                RemoteTrack("d1", null, "Chapter 1", "Narrator", "4:00", 240),
                RemoteTrack("d2", null, "Chapter 2", "Narrator", "4:00", 240),
            ),
        )
        var fakeClockMs = 100_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = { finished ->
                val match = repo.getTracks(pid).firstOrNull { it.id == finished.localTrackId }
                if (match != null) repo.markTrackPlayed(match, true)
            },
            clockMsProvider = { fakeClockMs },
        )

        val tracks = repo.getTracks(pid)
        controller.playPlaylistWithResume(pid, tracks)
        kotlinx.coroutines.delay(40L)

        // Midway at 45s (<100%) only saves progress without marking watched
        fakeClockMs += 5_000L
        controller.seekToMs(45_000L)
        controller.flushSnapshotSync(overridePositionMs = 45_000L, overrideDurationMs = 240_000L)
        assertEquals(0L, repo.getTracks(pid)[0].isPlayedInCycle)
        assertFalse(isHistoryItemWatched(repo.getPlaybackHistory().first { it.videoId == "d1" }))

        // Reaching natural track end (100% / TRACK_END) marks watched in Cycle #1!
        fakeClockMs += 5_000L
        controller.seekToMs(240_000L)
        controller.flushSnapshotSync(overridePositionMs = 240_000L, overrideDurationMs = 240_000L, reason = "TRACK_END", markCompleted = true)

        val cycle1Tracks = repo.getTracks(pid)
        val progMap1 = repo.getAllPlaybackProgressMap()
        val stats1 = repo.getAllPlaylistsWithStats().first { it.playlist.id == pid }
        assertEquals(1L, cycle1Tracks[0].isPlayedInCycle)
        assertTrue(isTrackPlayedInCurrentCycle(cycle1Tracks[0].isPlayedInCycle, progMap1["d1"], 240L, stats1.playlist.cycleStartedAt))
        assertEquals(1, stats1.playedTracks)
        assertTrue(isHistoryItemWatched(repo.getPlaybackHistory().first { it.videoId == "d1" }))

        // Advance to Cycle #2 -> strike-through MUST reset for Cycle #2 while PlaybackHistory & counters persist
        fakeClockMs += 10_000L
        controller.advanceActivePlaylistCycle(pid)
        kotlinx.coroutines.delay(40L)

        val cycle2Tracks = repo.getTracks(pid)
        val progMap2 = repo.getAllPlaybackProgressMap()
        val stats2 = repo.getAllPlaylistsWithStats().first { it.playlist.id == pid }
        assertEquals(2L, stats2.playlist.currentCycle)
        assertEquals(1L, stats2.playlist.completedCycles)
        assertEquals(0, stats2.playedTracks)
        assertFalse(isTrackPlayedInCurrentCycle(cycle2Tracks[0].isPlayedInCycle, progMap2["d1"], 240L, stats2.playlist.cycleStartedAt))
        assertFalse(isTrackPlayedInCurrentCycle(cycle2Tracks[1].isPlayedInCycle, progMap2["d2"], 240L, stats2.playlist.cycleStartedAt))

        // Total PlaybackHistory still retains d1 as watched across cycles!
        assertTrue(isHistoryItemWatched(repo.getPlaybackHistory().first { it.videoId == "d1" }))

        // Re-listening to d1 to natural end inside Cycle #2 marks it struck-through for Cycle #2 again
        fakeClockMs += 5_000L
        controller.seekToMs(240_000L)
        controller.flushSnapshotSync(overridePositionMs = 240_000L, overrideDurationMs = 240_000L, reason = "TRACK_END", markCompleted = true)
        val stats2After = repo.getAllPlaylistsWithStats().first { it.playlist.id == pid }
        assertEquals(1, stats2After.playedTracks)

        controller.release()
        scope.cancel()
    }

    @Test
    fun fullHistoryWithoutPlaylistAndDirectSearchVideoPlaybackWorkSeamlessly() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoForTest()
        repo.upsertPlaylistResume("DEMO_FOCUS", "d2", 1, 55_000L, 225_000L, 1, 0, 1_000L)

        var lastVideoModeUsed: Boolean? = null
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            streamResolverOverride = { _, videoId, videoMode ->
                lastVideoModeUsed = videoMode
                PlaybackInfo(
                    videoId = videoId,
                    title = "Standalone Video $videoId",
                    artistName = "Search Channel",
                    streamUrl = "http://127.0.0.1:9/$videoId.mp4?expire=9999999999",
                    mimeType = if (videoMode) "video/mp4" else "audio/mp4",
                    durationSeconds = 600,
                    isVideoStream = videoMode,
                )
            },
        )

        // Direct play from Search result WITHOUT adding to any playlist (first audio-only, then videoMode=true)
        val searchResult = RemoteTrack("search_vid_99", null, "Full Lecture 99", "Channel Z", "10:00", 600)
        controller.playSingleTrack(searchResult.toQueueTrack())
        kotlinx.coroutines.delay(50L)
        assertEquals(false, lastVideoModeUsed)
        assertNull(controller.state.value.activePlaylistId)

        controller.seekToMs(75_000L)
        controller.toggleVideoMode()
        kotlinx.coroutines.delay(50L)
        assertEquals(true, lastVideoModeUsed)
        assertEquals(75_000L, controller.progress.value.positionMs)
        controller.flushSnapshotSync(overridePositionMs = 75_000L, overrideDurationMs = 600_000L)

        // Verify standalone track saved to PlaybackHistory & PlaybackProgress and DEMO_FOCUS resume remained untouched
        val histEntry = repo.getPlaybackHistory().firstOrNull { it.videoId == "search_vid_99" }
        assertNotNull(histEntry)
        assertEquals(75_000L, histEntry.positionMs)
        assertFalse(isHistoryItemWatched(histEntry)) // 75s / 600s is NOT watched yet
        controller.flushSnapshotSync(overridePositionMs = 600_000L, overrideDurationMs = 600_000L, reason = "TRACK_END", markCompleted = true)
        assertTrue(isHistoryItemWatched(repo.getPlaybackHistory().first { it.videoId == "search_vid_99" }))
        assertEquals("d2", repo.getPlaylistResume("DEMO_FOCUS")?.videoId)
        assertEquals(55_000L, repo.getPlaylistResume("DEMO_FOCUS")?.positionMs)

        // Verify YouTube FEhistory standalone item (not in any playlist) also persists fully
        repo.mergeYouTubeHistoryItems(
            listOf(
                YouTubeHistoryItem(
                    videoId = "yt_standalone_77",
                    title = "Standalone YT Podcast",
                    artistName = "Podcaster",
                    duration = "20:00",
                    durationSeconds = 1200,
                    durationMs = 1_200_000L,
                    thumbnailUrl = null,
                    percentDurationWatched = 100,
                    watchedPositionMs = 1_200_000L,
                ),
            ),
            syncNowMs = 99_000L,
        )
        val ytStandalone = repo.getPlaybackHistory().firstOrNull { it.videoId == "yt_standalone_77" }
        assertNotNull(ytStandalone)
        assertEquals(1_200_000L, ytStandalone.positionMs)
        assertEquals(1L, ytStandalone.isWatchedOnYouTube)
        assertTrue(isHistoryItemWatched(ytStandalone))

        controller.release()
        scope.cancel()
    }

    @Test
    fun autoSyncIntervalThresholdWorksAndTriggersOnlyWhenStale() = runBlocking {
        val repo = createInMemoryRepo()
        val t0 = 1_000_000L
        assertTrue(repo.shouldAutoSyncYouTubeHistory(nowMs = t0))

        repo.mergeYouTubeHistoryItems(
            listOf(
                YouTubeHistoryItem(
                    videoId = "auto_sync_1",
                    title = "Track Auto",
                    artistName = "Artist",
                    duration = "3:00",
                    durationSeconds = 180,
                    durationMs = 180_000L,
                    thumbnailUrl = null,
                    percentDurationWatched = 50,
                    watchedPositionMs = 90_000L,
                ),
            ),
            syncNowMs = t0,
        )

        assertFalse(repo.shouldAutoSyncYouTubeHistory(nowMs = t0 + 4L * 60_000L))
        assertTrue(repo.shouldAutoSyncYouTubeHistory(nowMs = t0 + HistoryRepository.AUTO_SYNC_INTERVAL_MS))
    }

    @Test
    fun coldStartFallsBackToPlaylistResumeAndPlaybackHistoryInPausedState() = runBlocking {
        // Case 1: No AppPlaybackSession, only PlaylistResumeState
        val db1 = createInMemoryDb()
        val repo1 = PlaylistRepository(db1)
        val pid = repo1.createTestPlaylist(
            title = "Audiobook Resume",
            tracks = listOf(
                RemoteTrack("ep1", null, "Tập 1", "Kênh Đọc Truyện", "10:00", 600),
                RemoteTrack("ep2", null, "Tập 2", "Kênh Đọc Truyện", "12:00", 720),
            ),
        )
        repo1.upsertPlaylistResume(
            playlistId = pid,
            videoId = "ep2",
            trackIndex = 1,
            positionMs = 150_000L,
            durationMs = 720_000L,
            currentCycle = 3,
            completedCycles = 2,
            cycleStartedAt = 10_000L,
        )

        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ctrl1 = PlaybackController(PlatformAudioEngine(), repo1, scope1, {}, {})
        assertTrue(ctrl1.restoreColdStartSession())
        assertFalse(ctrl1.state.value.isPlaying)
        assertEquals("ep2", ctrl1.state.value.currentTrack?.videoId)
        assertEquals(2, ctrl1.state.value.queue.size)
        assertEquals(3, ctrl1.state.value.activeCycle)
        assertEquals(150_000L, ctrl1.progress.value.positionMs)
        assertEquals(720_000L, ctrl1.progress.value.durationMs)
        ctrl1.release()
        scope1.cancel()

        // Case 2: Neither AppPlaybackSession nor PlaylistResumeState -> fallback to PlaybackHistory
        val db2 = createInMemoryDb()
        val repo2 = PlaylistRepository(db2)
        repo2.recordPlaybackHistoryPlay(
            QueueTrack("h1", -1L, "REMOTE", "solo_vid", null, "Podcast Riêng Lẻ", "Podcaster", "20:00", 1200, null),
            positionMs = 240_000L,
            durationMs = 1_200_000L,
        )
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ctrl2 = PlaybackController(PlatformAudioEngine(), repo2, scope2, {}, {})
        assertTrue(ctrl2.restoreColdStartSession())
        assertFalse(ctrl2.state.value.isPlaying)
        assertEquals("solo_vid", ctrl2.state.value.currentTrack?.videoId)
        assertEquals(240_000L, ctrl2.progress.value.positionMs)
        assertEquals(1_200_000L, ctrl2.progress.value.durationMs)
        ctrl2.release()
        scope2.cancel()
    }

    @Test
    fun markAllPreviousAsWatchedMarksPriorTracksSetsResumeAndResetsOnNewCycle() = runBlocking {
        val db = createInMemoryDb()
        val repo = PlaylistRepository(db)
        val pid = repo.createTestPlaylist(
            title = "Series 5 Tập",
            tracks = (1..5).map { idx ->
                RemoteTrack("d$idx", null, "Tập $idx", "Tác Giả", "05:00", 300)
            },
        )
        val tracks = repo.getTracks(pid)
        var fakeClockMs = 500_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            clockMsProvider = { fakeClockMs },
        )

        // Select targetIndex = 3 (Tập 4) when Tập 1..3 have never been in PlaybackHistory
        val result = controller.markAllPreviousAsWatched(pid, tracks[3].id)
        assertEquals(3, result.markedCount)
        assertEquals(3, result.newlyMarkedCount)
        assertEquals(3, result.targetIndex)
        assertEquals("d4", result.resumeState.videoId)
        assertEquals(3L, result.resumeState.trackIndex)
        assertTrue(repo.getPlaybackHistory().isEmpty())

        val afterMarkTracks = repo.getTracks(pid)
        assertEquals(listOf(1L, 1L, 1L, 0L, 0L), afterMarkTracks.map { it.isPlayedInCycle })
        val statsAfter = repo.getAllPlaylistsWithStats().first { it.playlist.id == pid }
        assertEquals(3, statsAfter.playedTracks)

        // Resuming the playlist MUST start at Tập 4 (index 3), NOT jump back to Tập 1!
        controller.playPlaylistWithResume(pid, afterMarkTracks)
        kotlinx.coroutines.delay(50L)
        assertEquals("d4", controller.state.value.currentTrack?.videoId)
        assertEquals(3, controller.state.value.currentIndex)

        // Advancing to Cycle #2 clears all strike-through marks cleanly
        fakeClockMs += 10_000L
        controller.advanceActivePlaylistCycle(pid)
        kotlinx.coroutines.delay(40L)
        val cycle2Tracks = repo.getTracks(pid)
        assertTrue(cycle2Tracks.all { it.isPlayedInCycle == 0L })
        val statsCycle2 = repo.getAllPlaylistsWithStats().first { it.playlist.id == pid }
        assertEquals(2L, statsCycle2.playlist.currentCycle)
        assertEquals(0, statsCycle2.playedTracks)

        controller.release()
        scope.cancel()
    }

    @Test
    fun youtubeHistoryContinuationTraversalMergesWebAndMusicPagesAndSupportsLocalSearch() = runBlocking {
        val jsonParser = Json { ignoreUnknownKeys = true }
        val session = AuthSession(
            cookies = mapOf("SAPISID" to "test_sapisid_value", "SID" to "test_sid_value"),
        )
        val client = InnerTubeClient()
        val requestedCalls = mutableListOf<String>()

        val items = client.fetchYouTubeWatchHistoryWithFetcher(session = session, maxPages = 10) { browseId, _, continuation, _ ->
            requestedCalls += "${browseId}:${continuation?.token ?: "INITIAL"}"
            val raw = when (browseId) {
                "FEhistory" -> when (continuation?.token) {
                    null -> """
                        {
                          "contents": {
                            "twoColumnBrowseResultsRenderer": {
                              "tabs": [{
                                "tabRenderer": {
                                  "content": {
                                    "sectionListRenderer": {
                                      "contents": [
                                        {
                                          "videoRenderer": {
                                            "videoId": "yt_hist_1",
                                            "title": {"runs": [{"text": "Tiên Nghịch Tập 10"}]},
                                            "ownerText": {"runs": [{"text": "Kênh Audio A"}]},
                                            "lengthText": {"simpleText": "20:00"},
                                            "thumbnailOverlays": [{"thumbnailOverlayResumePlaybackRenderer": {"percentDurationWatched": 45}}]
                                          }
                                        },
                                        {
                                          "continuationItemRenderer": {
                                            "continuationEndpoint": {"continuationCommand": {"token": "tok_fe_p2"}}
                                          }
                                        }
                                      ]
                                    }
                                  }
                                }
                              }]
                            }
                          }
                        }
                    """.trimIndent()
                    "tok_fe_p2" -> """
                        {
                          "onResponseReceivedActions": [{
                            "appendContinuationItemsAction": {
                              "continuationItems": [
                                {
                                  "videoRenderer": {
                                    "videoId": "yt_hist_2",
                                    "title": {"runs": [{"text": "Lofi Coding Beats"}]},
                                    "ownerText": {"runs": [{"text": "Chill Channel"}]},
                                    "lengthText": {"simpleText": "10:00"},
                                    "thumbnailOverlays": [{"thumbnailOverlayResumePlaybackRenderer": {"percentDurationWatched": 80}}]
                                  }
                                },
                                {
                                  "continuationItemRenderer": {
                                    "continuationEndpoint": {"continuationCommand": {"token": "tok_fe_p3"}}
                                  }
                                }
                              ]
                            }
                          }]
                        }
                    """.trimIndent()
                    "tok_fe_p3" -> """
                        {
                          "onResponseReceivedActions": [{
                            "appendContinuationItemsAction": {
                              "continuationItems": [
                                {
                                  "videoRenderer": {
                                    "videoId": "yt_hist_3",
                                    "title": {"runs": [{"text": "Kotlin Coroutines Deep Dive"}]},
                                    "ownerText": {"runs": [{"text": "Dev Talks"}]},
                                    "lengthText": {"simpleText": "30:00"},
                                    "thumbnailOverlays": [{"thumbnailOverlayResumePlaybackRenderer": {"percentDurationWatched": 15}}]
                                  }
                                }
                              ]
                            }
                          }]
                        }
                    """.trimIndent()
                    else -> "{}"
                }
                "FEmusic_history" -> when (continuation?.token) {
                    null -> """
                        {
                          "contents": {
                            "musicShelfRenderer": {
                              "contents": [
                                {
                                  "musicResponsiveListItemRenderer": {
                                    "playlistItemData": {"videoId": "ytm_hist_1"},
                                    "flexColumns": [
                                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Sơn Tùng M-TP - Lạc Trôi"}]}}},
                                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "M-TP Official"}, {"text": " • "}, {"text": "4:00"}]}}}
                                    ]
                                  }
                                }
                              ]
                            }
                          }
                        }
                    """.trimIndent()
                    else -> "{}"
                }
                else -> "{}"
            }
            jsonParser.parseToJsonElement(raw).jsonObject
        }

        assertEquals(
            listOf("FEhistory:INITIAL", "FEhistory:tok_fe_p2", "FEhistory:tok_fe_p3", "FEmusic_history:INITIAL"),
            requestedCalls,
        )
        assertEquals(listOf("yt_hist_1", "yt_hist_2", "yt_hist_3", "ytm_hist_1"), items.map { it.videoId })

        val repo = createInMemoryRepo()
        repo.mergeYouTubeHistoryItems(items, syncNowMs = 1_000_000L)
        val stored = repo.getPlaybackHistory()
        assertEquals(4, stored.size)

        // Search locally by Vietnamese normalized title and by channel name
        val byVietnameseTitle = filterPlaybackHistory(stored, HistoryFilterTab.YOUTUBE, query = "tien nghich")
        assertEquals(listOf("yt_hist_1"), byVietnameseTitle.map { it.videoId })

        val byChannel = filterPlaybackHistory(stored, HistoryFilterTab.YOUTUBE, query = "chill channel")
        assertEquals(listOf("yt_hist_2"), byChannel.map { it.videoId })

        val byMusicTitle = filterPlaybackHistory(stored, HistoryFilterTab.LOCAL, query = "lac troi")
        assertEquals(listOf("ytm_hist_1"), byMusicTitle.map { it.videoId })
    }

    @Test
    fun unifiedHistoryMergesYouTubeAndLocalProgressSortedByRecency() = runBlocking {
        val repo = createInMemoryRepo()
        val syncTime = 500_000L
        repo.mergeYouTubeHistoryItems(
            items = listOf(
                YouTubeHistoryItem(
                    videoId = "yt_recent_done",
                    title = "Done On YouTube",
                    artistName = "Artist 1",
                    duration = "04:00",
                    durationSeconds = 240,
                    durationMs = 240_000L,
                    percentDurationWatched = 100,
                    watchedPositionMs = 240_000L,
                ),
                YouTubeHistoryItem(
                    videoId = "yt_paused_local",
                    title = "Paused Mid Podcast",
                    artistName = "Artist 2",
                    duration = "10:00",
                    durationSeconds = 600,
                    durationMs = 600_000L,
                    percentDurationWatched = 5,
                    watchedPositionMs = 30_000L,
                ),
            ),
            syncNowMs = syncTime,
        )

        // Newer local pause snapshot should surface yt_paused_local first in unified history with updated positionMs
        repo.upsertPlaybackProgress(
            videoId = "yt_paused_local",
            positionMs = 123_000L,
            durationMs = 600_000L,
            updatedAtMs = syncTime + 50_000L,
        )

        val unified = repo.getUnifiedPlaybackHistory()
        assertEquals(listOf("yt_paused_local", "yt_recent_done"), unified.map { it.videoId })
        assertEquals(123_000L, unified[0].positionMs)
        assertEquals(1L, unified[0].isWatchedOnYouTube)

        val unwatchedOnly = filterUnifiedHistory(unified, hideWatched = true)
        assertEquals(listOf("yt_paused_local"), unwatchedOnly.map { it.videoId })
    }

    @Test
    fun unifiedHistoryExcludesUnwatchedZeroPositionLocalAndDemoItemsAndProvidesThumbnailFallback() = runBlocking {
        val repo = createInMemoryRepo()

        // Polluted local 0ms unplayed playlist track and offline demo track
        repo.recordPlaybackHistoryPlay(
            QueueTrack("k_zero", -1L, "PL_1", "unwatched_zero", null, "Chưa từng phát", "Artist Z", "3:00", 180, null),
            positionMs = 0L,
            durationMs = 180_000L,
        )
        repo.recordPlaybackHistoryPlay(
            QueueTrack("k_demo", -1L, "DEMO", "d1", null, "Demo Track", "Demo", "3:00", 180, null),
            positionMs = 15_000L,
            durationMs = 180_000L,
        )
        // Actually played local track + YouTube watched track (blank thumbnail)
        repo.recordPlaybackHistoryPlay(
            QueueTrack("k_played", -1L, "REMOTE", "local_played_1", null, "Đang nghe dở", "Artist L", "3:00", 180, null),
            positionMs = 42_000L,
            durationMs = 180_000L,
        )
        repo.mergeYouTubeHistoryItems(
            items = listOf(
                YouTubeHistoryItem(
                    videoId = "yt_no_thumb_1",
                    title = "YouTube Track No Thumb",
                    artistName = "Artist YT",
                    duration = "04:00",
                    durationSeconds = 240,
                    durationMs = 240_000L,
                    thumbnailUrl = null,
                    percentDurationWatched = 80,
                    watchedPositionMs = 192_000L,
                ),
            ),
            syncNowMs = 900_000L,
        )

        val unified = repo.getUnifiedPlaybackHistory()
        assertEquals(listOf("yt_no_thumb_1"), unified.map { it.videoId })
        assertFalse(unified.any { it.videoId == "unwatched_zero" || it.videoId == "d1" || it.videoId == "local_played_1" })
        assertEquals(
            "https://i.ytimg.com/vi/yt_no_thumb_1/hqdefault.jpg",
            unified.first { it.videoId == "yt_no_thumb_1" }.thumbnailUrl,
        )
    }

    @Test
    fun historyRepositoryDisplaysOnlyFiveYouTubeItemsEvenWhenDatabaseHasThousandPlaylistTracks() = runBlocking {
        val repo = createInMemoryRepo()
        val playlistTracks = (1..1000).map { idx ->
            RemoteTrack(
                videoId = "pl_vid_$idx",
                setVideoId = "set_$idx",
                title = "Playlist Song $idx",
                artistName = "Artist $idx",
                duration = "03:00",
                durationSeconds = 180,
                thumbnailUrl = null,
            )
        }
        repo.createTestPlaylist(
            title = "Thousand Track Playlist",
            tracks = playlistTracks,
        )

        // Pollute PlaybackHistory with old playlist entries and record progress on playlist-only tracks
        (1..20).forEach { idx ->
            repo.recordPlaybackHistoryPlay(
                QueueTrack("k_$idx", -1L, "PL_1000", "pl_vid_$idx", null, "Playlist Song $idx", "Artist $idx", "03:00", 180, null),
                positionMs = 35_000L,
                durationMs = 180_000L,
            )
            repo.upsertPlaybackProgress("pl_vid_$idx", positionMs = 35_000L, durationMs = 180_000L, updatedAtMs = 10_000L + idx)
        }

        // One-time upgrade purge clears polluted PlaybackHistory once and is idempotent afterwards
        assertTrue(repo.ensureOneTimeHistoryPurgeIfNeeded())
        assertTrue(repo.getPlaybackHistory().isEmpty())
        assertFalse(repo.ensureOneTimeHistoryPurgeIfNeeded())

        // Add local progress on 2 of the 5 YouTube history items (simulating resume point & watched state)
        val syncNow = 500_000L
        repo.upsertPlaybackProgress("yt_real_2", positionMs = 95_000L, durationMs = 600_000L, updatedAtMs = syncNow + 5_000L)
        repo.upsertPlaybackProgress("yt_real_4", positionMs = 239_000L, durationMs = 240_000L, updatedAtMs = syncNow + 10_000L)

        val ytItems = (1..5).map { idx ->
            YouTubeHistoryItem(
                videoId = "yt_real_$idx",
                title = "YouTube Video $idx",
                artistName = "Channel $idx",
                duration = if (idx == 2) "10:00" else "04:00",
                durationSeconds = if (idx == 2) 600 else 240,
                durationMs = if (idx == 2) 600_000L else 240_000L,
                thumbnailUrl = null,
                percentDurationWatched = if (idx == 1) 100 else 10,
                watchedPositionMs = if (idx == 1) 240_000L else 24_000L,
            )
        }
        repo.mergeYouTubeHistoryItems(ytItems, syncNowMs = syncNow)

        val unified = repo.getUnifiedPlaybackHistory()
        assertEquals(5, unified.size)
        assertEquals(
            setOf("yt_real_1", "yt_real_2", "yt_real_3", "yt_real_4", "yt_real_5"),
            unified.map { it.videoId }.toSet(),
        )
        assertFalse(unified.any { it.videoId.startsWith("pl_vid_") })
        assertEquals(95_000L, unified.first { it.videoId == "yt_real_2" }.positionMs)
        assertEquals(239_000L, unified.first { it.videoId == "yt_real_4" }.positionMs)
        assertTrue(isHistoryItemWatched(unified.first { it.videoId == "yt_real_4" }))
        assertTrue(unified.all { it.thumbnailUrl == "https://i.ytimg.com/vi/${it.videoId}/hqdefault.jpg" })
    }

    @Test
    fun listeningTo95PercentOf60MinEpisodeAndPausingOrSkippingDoesNotMarkCompletedUntilEnded() = runBlocking {
        val repo = createInMemoryRepo()
        val pid = repo.createTestPlaylist(
            title = "Long Audio 60m",
            tracks = listOf(
                RemoteTrack("ep60_1", null, "Episode 1 (60m)", "Narrator", "60:00", 3600),
                RemoteTrack("ep60_2", null, "Episode 2 (60m)", "Narrator", "60:00", 3600),
            ),
        )
        var fakeClockMs = 100_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = PlatformAudioEngine()
        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = { finished ->
                val match = repo.getTracks(pid).firstOrNull { it.id == finished.localTrackId }
                if (match != null && match.isPlayedInCycle == 0L) {
                    repo.markTrackPlayed(match, true)
                }
            },
            clockMsProvider = { fakeClockMs },
            streamResolverOverride = { _, vid, _ ->
                PlaybackInfo(
                    videoId = vid,
                    title = vid,
                    artistName = "Narrator",
                    streamUrl = "http://127.0.0.1:9/$vid.m4a?expire=9999999999",
                    mimeType = "audio/mp4",
                    durationSeconds = 3600,
                    isVideoStream = false,
                )
            },
        )

        val tracks = repo.getTracks(pid)
        controller.playPlaylistWithResume(pid, tracks, explicitStartPositionMs = 0L)
        kotlinx.coroutines.delay(40L)

        // Advance to 95% (57 minutes / 3_420_000 ms), then Pause and skip Next mid-episode
        val pos95Ms = 3_420_000L
        val dur60mMs = 3_600_000L
        controller.seekToMs(pos95Ms)
        controller.flushSnapshotSync(overridePositionMs = pos95Ms, overrideDurationMs = dur60mMs, reason = "PAUSE")
        assertFalse(isConsideredWatched(pos95Ms, dur60mMs))
        assertEquals(0L, repo.getTracks(pid)[0].isPlayedInCycle)
        assertEquals(0L, repo.getTracks(pid)[0].playCount)
        assertEquals(pos95Ms, repo.getPlaybackProgress("ep60_1")?.positionMs)

        controller.next()
        kotlinx.coroutines.delay(40L)
        assertEquals("ep60_2", controller.state.value.currentTrack?.videoId)
        assertEquals(0L, repo.getTracks(pid)[0].isPlayedInCycle)
        assertEquals(0L, repo.getTracks(pid)[0].playCount)

        // Go back to Episode 1 and simulate natural completion (STATE_ENDED -> onTrackEnded)
        controller.playPlaylistWithResume(pid, repo.getTracks(pid), forceTrack = repo.getTracks(pid)[0], explicitStartPositionMs = 3_599_000L)
        kotlinx.coroutines.delay(40L)
        controller.seekToMs(dur60mMs)
        engine.onTrackEnded?.invoke()
        kotlinx.coroutines.delay(50L)

        val ep1AfterEnd = repo.getTracks(pid)[0]
        assertEquals(1L, ep1AfterEnd.isPlayedInCycle)
        assertEquals(1L, ep1AfterEnd.playCount)

        controller.release()
        scope.cancel()
    }

    @Test
    fun openingPlaylistSelectsNewestFeHistoryIntersectionAndCleanStartDoesNotAutoLoad() = runBlocking {
        val repo = createInMemoryRepo()
        val pid = repo.createTestPlaylist(
            title = "Audiobook Series",
            tracks = (1..10).map { idx ->
                RemoteTrack("ep_$idx", null, "Tập $idx", "Tác giả", "15:00", 900)
            },
        )
        // Simulate saved local progress from a previous session on episode 5 + unrelated global session
        repo.upsertPlaybackProgress("ep_5", positionMs = 420_000L, durationMs = 900_000L, updatedAtMs = 90_000L)
        repo.saveAppPlaybackSessionSync(
            playlistId = "OTHER_PL",
            videoId = "unrelated_vid",
            trackIndex = 0,
            positionMs = 30_000L,
            durationMs = 180_000L,
            currentCycle = 1,
            completedCycles = 0,
            cycleStartedAt = 1_000L,
            playbackSpeed = 1.5f,
            preGainVolume = 0.8f,
            repeatMode = RepeatMode.ONE,
            queueJson = "[]",
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )

        // Clean startup must NOT auto-load a track globally; only saved audio settings restore
        controller.restoreSavedAudioSettings()
        assertNull(controller.state.value.currentTrack)
        assertEquals(1.5f, controller.state.value.playbackSpeed)
        assertEquals(0.8f, controller.state.value.preGainVolume)
        assertEquals(RepeatMode.ONE, controller.state.value.repeatMode)

        // Opening specific playlist intersects FEhistory (ep_5 newer than ep_2) and selects ep_5 @ 420s
        val feHistory = listOf(
            YouTubeHistoryItem("other_yt_video", "Other Video", "Ch", "05:00", 300, 300_000L),
            YouTubeHistoryItem("ep_5", "Tập 5", "Tác giả", "15:00", 900, 900_000L),
            YouTubeHistoryItem("ep_2", "Tập 2", "Tác giả", "15:00", 900, 900_000L),
        )
        val tracks = repo.getTracks(pid)
        val intersection = findLatestWatchedTrackInPlaylist(feHistory, tracks)
        assertEquals("ep_5", intersection?.first?.videoId)

        controller.preparePlaylistResumePaused(pid, tracks, feHistoryOverride = feHistory)
        assertEquals("ep_5", controller.state.value.currentTrack?.videoId)
        assertEquals(420_000L, controller.progress.value.positionMs)
        assertFalse(controller.state.value.isPlaying)

        // Opening playlist with empty intersection falls back to episode 1 at 00:00
        val emptyFe = listOf(YouTubeHistoryItem("completely_unrelated", "Other", "Ch", "05:00", 300, 300_000L))
        controller.preparePlaylistResumePaused(pid, tracks, feHistoryOverride = emptyFe)
        assertEquals("ep_1", controller.state.value.currentTrack?.videoId)
        assertEquals(0L, controller.progress.value.positionMs)

        controller.release()
        scope.cancel()
    }

    @Test
    fun feHistoryParserAndDisplayListPreserveExactOrderPrependActiveTrackAndIgnoreLegacySqlite() = runBlocking {
        val repo = createInMemoryRepo()
        val jsonParser = Json { ignoreUnknownKeys = true }

        // Pollute legacy SQLite PlaybackHistory with unrelated playlist tracks
        repo.recordPlaybackHistoryPlay(
            QueueTrack("old_k", -1L, "OLD_PL", "stale_sqlite_vid", null, "Stale SQLite Song", "Old", "03:00", 180, null),
            positionMs = 60_000L,
            durationMs = 180_000L,
        )
        // Add local PlaybackProgress for v2
        repo.upsertPlaybackProgress("fe_v2", positionMs = 155_000L, durationMs = 600_000L, updatedAtMs = 50_000L)

        val feJson = jsonParser.parseToJsonElement(
            """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "itemSectionRenderer": {
                                  "contents": [
                                    {
                                      "lockupViewModel": {
                                        "contentId": "fe_v1",
                                        "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                        "metadata": {
                                          "lockupMetadataViewModel": {
                                            "title": {"content": "Newest Video One"},
                                            "metadata": {
                                              "contentMetadataViewModel": {
                                                "metadataRows": [{"metadataParts": [{"text": {"content": "Channel A"}}]}]
                                              }
                                            }
                                          }
                                        },
                                        "contentImage": {
                                          "thumbnailViewModel": {
                                            "image": {"sources": [{"url": "https://i.ytimg.com/vi/fe_v1/hqdefault.jpg"}]},
                                            "overlays": [{
                                              "thumbnailOverlayBadgeViewModel": {
                                                "thumbnailBadges": [{"thumbnailBadgeViewModel": {"text": "04:00"}}]
                                              }
                                            }]
                                          }
                                        }
                                      }
                                    },
                                    {
                                      "videoRenderer": {
                                        "videoId": "fe_v2",
                                        "title": {"runs": [{"text": "Second Paused Episode"}]},
                                        "ownerText": {"runs": [{"text": "Channel B"}]},
                                        "lengthText": {"simpleText": "10:00"}
                                      }
                                    },
                                    {
                                      "videoRenderer": {
                                        "videoId": "fe_v3",
                                        "title": {"runs": [{"text": "Third Video Oldest"}]},
                                        "ownerText": {"runs": [{"text": "Channel C"}]},
                                        "lengthText": {"simpleText": "05:00"}
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = InnerTubeClient.parseYouTubeHistoryPage(feJson)
        assertEquals(listOf("fe_v1", "fe_v2", "fe_v3"), parsed.items.map { it.videoId })

        val progMap = repo.getAllPlaybackProgressMap()
        val displayNoActive = buildLiveHistoryDisplayList(parsed.items, progMap)
        assertEquals(listOf("fe_v1", "fe_v2", "fe_v3"), displayNoActive.map { it.videoId })
        assertEquals(155_000L, displayNoActive[1].positionMs)
        assertFalse(displayNoActive.any { it.videoId == "stale_sqlite_vid" })

        // Active playing track fe_v3 is prepended to #1 and deduplicated from position #3
        val activeTrack = QueueTrack("act_1", -1L, "REMOTE", "fe_v3", null, "Third Video Oldest", "Channel C", "05:00", 300, null)
        val displayWithActive = buildLiveHistoryDisplayList(
            feHistoryItems = parsed.items,
            progressMap = progMap,
            activeTrack = activeTrack,
            isActivelyPlaying = true,
            activePositionMs = 22_000L,
            activeDurationMs = 300_000L,
        )
        assertEquals(listOf("fe_v3", "fe_v1", "fe_v2"), displayWithActive.map { it.videoId })
        assertEquals(22_000L, displayWithActive.first().positionMs)
    }

    @Test
    fun liveCookieMergeAndInterleavedHistoryStreamsPreserveFreshItemsFromBothEndpoints() {
        val persisted = AuthSession(
            cookies = mapOf(
                "SAPISID" to "old_sap",
                "SID" to "old_sid",
                "__Secure-1PSIDTS" to "stale_ts",
            ),
            updatedAtMillis = 1_000L,
        )
        val mergedSession = mergeSessionWithLiveCookies(
            persisted,
            mapOf("__Secure-1PSIDTS" to "fresh_ts", "SAPISID" to "fresh_sap"),
        )
        assertEquals("fresh_sap", mergedSession.cookies["SAPISID"])
        assertEquals("fresh_ts", mergedSession.cookies["__Secure-1PSIDTS"])
        assertEquals("old_sid", mergedSession.cookies["SID"])

        val musicItems = listOf(
            YouTubeHistoryItem("m1", "Music 1", "A", "3:00", 180, 180_000L, percentDurationWatched = 20),
            YouTubeHistoryItem("shared", "Shared", "A", "3:00", 180, 180_000L, percentDurationWatched = 30),
        )
        val webItems = listOf(
            YouTubeHistoryItem("w1", "Web 1", "B", "25:00", 1500, 1_500_000L, percentDurationWatched = 10),
            YouTubeHistoryItem("shared", "Shared", "A", "3:00", 180, 180_000L, percentDurationWatched = 90),
        )
        val combined = interleaveHistoryStreams(musicItems, webItems)
        assertEquals(listOf("m1", "w1", "shared"), combined.map { it.videoId })
        assertEquals(90, combined.first { it.videoId == "shared" }.percentDurationWatched)
    }

    @Test
    fun playQueuePersistsToSqliteAutoAppendsUpNextAndSkipToPreviousNeverResetsAfter15Seconds() = runBlocking {
        val repo = createInMemoryRepo()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
            streamResolverOverride = { _, vid, _ ->
                if (vid == "t2") {
                    kotlinx.coroutines.delay(250L)
                }
                PlaybackInfo(
                    videoId = vid,
                    title = "Track $vid",
                    artistName = "Artist",
                    streamUrl = "http://127.0.0.1:9/$vid.m4a?expire=9999999999",
                    durationSeconds = 300,
                )
            },
            upNextResolverOverride = { _, seedVid, _, _ ->
                if (seedVid == "solo_1") {
                    listOf(
                        RemoteTrack("up_1", null, "Auto UpNext 1", "Up Artist", "3:15", 195),
                        RemoteTrack("up_2", null, "Auto UpNext 2", "Up Artist", "4:10", 250),
                    )
                } else {
                    emptyList()
                }
            },
        )

        // 1. Single track via playQueue auto-fetches Up Next & persists queue to SQLite
        val solo = RemoteTrack("solo_1", null, "Solo Seed", "Artist A", "3:40", 220).toQueueTrack()
        controller.playQueue(listOf(solo), startIndex = 0)
        kotlinx.coroutines.delay(60L)
        assertEquals(listOf("solo_1", "up_1", "up_2"), controller.state.value.queue.map { it.videoId })

        val freshController = PlaybackController(
            engine = PlatformAudioEngine(),
            repository = repo,
            scope = scope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )
        assertTrue(freshController.restoreQueueFromSqliteForService())
        assertEquals(listOf("solo_1", "up_1", "up_2"), freshController.state.value.queue.map { it.videoId })
        freshController.release()

        // 2. skipToPrevious() after 15 seconds MUST return to previous track, NOT reset to 00:00
        val qTracks = listOf("t1", "t2", "t3").map { vid ->
            RemoteTrack(vid, null, "Song $vid", "Artist", "5:00", 300).toQueueTrack()
        }
        controller.playQueue(qTracks, startIndex = 0)
        kotlinx.coroutines.delay(40L)
        controller.skipToNext() // starts t2 (250ms stream resolve)
        assertEquals("t2", controller.state.value.currentTrack?.videoId)
        controller.skipToNext() // rapid tap cancels t2 loadTrackJob and resolves t3 cleanly!
        kotlinx.coroutines.delay(300L)
        assertEquals("t3", controller.state.value.currentTrack?.videoId)

        // Advance past 15s -> skipToPrevious() MUST jump back to t2 (not reset t3 to 0s)
        controller.seekToMs(15_000L)
        controller.skipToPrevious()
        assertEquals("t2", controller.state.value.currentTrack?.videoId)
        kotlinx.coroutines.delay(280L)

        // Step back once more -> lands on t1
        controller.seekToMs(20_000L)
        controller.skipToPrevious()
        assertEquals("t1", controller.state.value.currentTrack?.videoId)

        // At head with empty stack -> skipToPrevious() stays on t1 and seeks to 0
        controller.seekToMs(15_000L)
        controller.skipToPrevious()
        assertEquals("t1", controller.state.value.currentTrack?.videoId)
        assertEquals(0L, controller.progress.value.positionMs)

        controller.release()
        scope.cancel()
    }
}
