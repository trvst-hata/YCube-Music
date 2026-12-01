package com.ytmkmp

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ytmkmp.api.PlaylistPrivacy
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.data.PlaylistRepository
import com.ytmkmp.db.YtmDatabase
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlaybackController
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
}
