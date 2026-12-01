package com.ytmkmp

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ytmkmp.api.PlaylistPrivacy
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.data.PlaylistRepository
import com.ytmkmp.db.YtmDatabase
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlaybackController
import com.ytmkmp.player.QueueTrack
import com.ytmkmp.player.SleepTimerMode
import com.ytmkmp.ui.formatSleepCountdown
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaylistRepositoryTest {
    private fun createInMemoryRepo(): PlaylistRepository {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YtmDatabase.Schema.create(driver)
        return PlaylistRepository(YtmDatabase(driver))
    }

    @Test
    fun localSmartShuffleAndExplicitDeleteWorkOnSqlite() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoDataIfEmpty()

        val initial = repo.getTracks("DEMO_FOCUS")
        assertEquals(8, initial.size)

        val shuffleResult = repo.smartShuffleLocal("DEMO_FOCUS")
        assertFalse(shuffleResult.syncedToRemote)
        assertEquals(0, shuffleResult.remoteMoves)
        assertEquals(8, shuffleResult.shufflePlan.shuffledCount)

        val toDelete = initial.take(2).map { it.id }.toSet()
        val removed = repo.deleteTracksExplicit("DEMO_FOCUS", toDelete, session = null)
        assertEquals(2, removed)

        val remaining = repo.getTracks("DEMO_FOCUS")
        assertEquals(6, remaining.size)
        assertEquals((0L..5L).toList(), remaining.map { it.position })

        repo.deletePlaylistExplicit("DEMO_VAULT", session = null)
        val playlists = repo.getAllPlaylistsWithStats()
        assertTrue(playlists.none { it.playlist.id == "DEMO_VAULT" })
    }

    @Test
    fun createPlaylistStoresTracksLocally() = runBlocking {
        val repo = createInMemoryRepo()
        val tracks = listOf(
            RemoteTrack("vid1", null, "Song 1", "Artist 1", "3:10", 190),
            RemoteTrack("vid2", null, "Song 2", "Artist 2", "4:05", 245),
        )
        val newId = repo.createAndSyncPlaylist(
            session = null,
            title = "My New Mix",
            description = "Test desc",
            privacy = PlaylistPrivacy.UNLISTED,
            initialTracks = tracks,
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
        repo.seedDemoDataIfEmpty()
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

        // Start a 15-minute preset, verify active state, then cancel
        controller.startSleepTimerMinutes(15)
        assertEquals(SleepTimerMode.DURATION, controller.sleepTimer.value.mode)
        assertEquals(15 * 60_000L, controller.sleepTimer.value.totalDurationMs)
        assertTrue(controller.sleepTimer.value.isActive)

        controller.cancelSleepTimer()
        assertEquals(SleepTimerMode.OFF, controller.sleepTimer.value.mode)
        assertFalse(controller.sleepTimer.value.isActive)
        assertTrue(controller.state.value.isPlaying)

        // Start a short 1.1s sleep timer and verify it automatically pauses playback
        controller.startSleepTimerMs(1_100L)
        assertEquals(SleepTimerMode.DURATION, controller.sleepTimer.value.mode)
        kotlinx.coroutines.delay(1_400L)
        assertFalse(controller.sleepTimer.value.isActive)
        assertFalse(controller.state.value.isPlaying)

        controller.release()
        testScope.cancel()
    }

    @Test
    fun sleepTimerEndOfCurrentTrackPausesInsteadOfAdvancing() = runBlocking {
        val repo = createInMemoryRepo()
        repo.seedDemoDataIfEmpty()
        val demoTracks = repo.getTracks("DEMO_FOCUS")

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = PlatformAudioEngine()
        val controller = PlaybackController(
            engine = engine,
            repository = repo,
            scope = testScope,
            onNotify = {},
            onTrackCompletedInPlaylist = {},
        )

        // Enqueue 2 short 2-second demo tracks
        val short1 = QueueTrack("q1", -1L, "DEMO_TEST", "d1", null, "Short 1", "Artist", "0:02", 2, null)
        val short2 = QueueTrack("q2", -1L, "DEMO_TEST", "d2", null, "Short 2", "Artist", "0:02", 2, null)
        controller.playSingleTrack(short1)
        controller.enqueueTrack(short2)
        kotlinx.coroutines.delay(50L)
        assertEquals(0, controller.state.value.currentIndex)
        assertTrue(controller.state.value.isPlaying)

        controller.startSleepAfterCurrentTrack()
        assertEquals(SleepTimerMode.END_OF_TRACK, controller.sleepTimer.value.mode)

        // Wait for Short 1 (2s) to finish; should pause at index 0 rather than advancing to Short 2
        kotlinx.coroutines.delay(2_400L)
        assertFalse(controller.sleepTimer.value.isActive)
        assertFalse(controller.state.value.isPlaying)
        assertEquals(0, controller.state.value.currentIndex)

        // Formatting check
        assertEquals("05:00", formatSleepCountdown(300_000L))
        assertEquals("1:00:00", formatSleepCountdown(3_600_000L))

        controller.release()
        testScope.cancel()
    }
}
