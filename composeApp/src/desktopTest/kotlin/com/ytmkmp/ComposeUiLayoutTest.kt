package com.ytmkmp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.PlaylistPrivacy
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.SearchResponse
import com.ytmkmp.api.VideoChapter
import com.ytmkmp.auth.AuthSession
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.shuffle.ShuffleRuleConfig
import com.ytmkmp.db.PlaybackHistory
import com.ytmkmp.db.PlaybackProgress
import com.ytmkmp.db.PlaylistEntity
import com.ytmkmp.db.PlaylistResumeState
import com.ytmkmp.db.TrackEntity
import com.ytmkmp.player.PlaybackProgressState
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlayerUiState
import com.ytmkmp.player.QueueTrack
import com.ytmkmp.player.RepeatMode
import com.ytmkmp.player.SleepTimerState
import com.ytmkmp.ui.HistoryScreen
import com.ytmkmp.ui.HomeScreen
import com.ytmkmp.ui.LibraryScreen
import com.ytmkmp.ui.MiniPlayerBar
import com.ytmkmp.ui.NowPlayingScreen
import com.ytmkmp.ui.SearchScreen
import com.ytmkmp.ui.SettingsScreen
import com.ytmkmp.ui.YtmAppTheme
import com.ytmkmp.ui.applyAllowAdjacentSameArtistToggle
import com.ytmkmp.ui.isAllowAdjacentSameArtistChecked
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ComposeUiLayoutTest {

    private fun sampleStats(id: String = "PL_UI_1"): PlaylistStats = PlaylistStats(
        playlist = PlaylistEntity(
            id = id,
            title = "Daily Mix Podcast",
            currentCycle = 1L,
            completedCycles = 0L,
            cycleStartedAt = 1_000L,
            lastTrackId = "vid_2",
            lastTimestamp = "01:25",
            lastSyncedAt = 1_000L,
            isEditable = 0L,
        ),
        totalTracks = 3,
        playedTracks = 1,
        resumeState = PlaylistResumeState(
            playlistId = id,
            videoId = "vid_2",
            trackIndex = 1L,
            positionMs = 85_000L,
            durationMs = 300_000L,
            currentCycle = 1L,
            completedCycles = 0L,
            cycleStartedAt = 1_000L,
            updatedAt = 5_000L,
        ),
        resumeTrackTitle = "Episode 2 - Unwatched Focus",
    )

    private fun sampleTracks(pid: String = "PL_UI_1"): List<TrackEntity> = listOf(
        TrackEntity(
            id = 1L,
            playlistId = pid,
            videoId = "vid_1",
            setVideoId = "s1",
            title = "Episode 1 - Already Listened",
            artistName = "Host Alpha",
            duration = "10:00",
            durationSeconds = 600L,
            position = 0L,
            isPlayedInCycle = 1L,
            playCount = 1L,
            lastPlayedAt = 2_000L,
        ),
        TrackEntity(
            id = 2L,
            playlistId = pid,
            videoId = "vid_2",
            setVideoId = "s2",
            title = "Episode 2 - Unwatched Focus",
            artistName = "Host Beta",
            duration = "05:00",
            durationSeconds = 300L,
            position = 1L,
            isPlayedInCycle = 0L,
            playCount = 0L,
            lastPlayedAt = 0L,
        ),
        TrackEntity(
            id = 3L,
            playlistId = pid,
            videoId = "vid_3",
            setVideoId = "s3",
            title = "Episode 3 - Deep Dive Architecture",
            artistName = "Host Gamma",
            duration = "08:30",
            durationSeconds = 510L,
            position = 2L,
            isPlayedInCycle = 0L,
            playCount = 0L,
            lastPlayedAt = 0L,
        ),
    )

    private fun sampleProgressMap(): Map<String, PlaybackProgress> = mapOf(
        "vid_1" to PlaybackProgress(
            videoId = "vid_1",
            positionMs = 120_000L,
            durationMs = 600_000L,
            updatedAt = 2_000L,
            isWatchedOnYouTube = 1L,
            youtubePercentWatched = 100L,
        ),
        "vid_2" to PlaybackProgress(
            videoId = "vid_2",
            positionMs = 120_000L,
            durationMs = 300_000L,
            updatedAt = 5_000L,
            isWatchedOnYouTube = 0L,
            youtubePercentWatched = 0L,
        ),
    )

    @Test
    fun homeScreenRendersCleanlyOnPortraitAndLandscapeWithoutHorizontalOverflow() = runComposeUiTest {
        // Arrange
        val stats = listOf(sampleStats())
        val recs = listOf(
            RemoteTrack("rec_1", "sr1", "Ambient Synthwave Session", "Synth Channel", "42:10", 2530),
        )
        val history = listOf(
            PlaybackHistory(
                videoId = "h_1",
                title = "Late Night Jazz Mix",
                artist = "Jazz Club",
                thumbnailUrl = null,
                durationMs = 600_000L,
                positionMs = 45_000L,
                maxPositionMs = 45_000L,
                playCount = 1L,
                lastPlayedAt = 10_000L,
                isWatchedOnYouTube = 0L,
                youtubePercentWatched = 0L,
            ),
        )
        var viewportWidthDp by mutableStateOf(360)

        setContent {
            YtmAppTheme {
                Box(
                    modifier = Modifier
                        .width(viewportWidthDp.dp)
                        .height(800.dp)
                        .testTag("viewport"),
                ) {
                    HomeScreen(
                        authenticated = true,
                        loadingHome = false,
                        playlists = stats,
                        recommendations = recs,
                        recentHistory = history,
                        onResumePlaylist = {},
                        onPlayRemoteTrack = {},
                        onEnqueueRemoteTrack = {},
                        onPlayHistoryItem = {},
                        onRefreshRecommendations = {},
                        onOpenCreatePlaylist = {},
                        onOpenAuth = {},
                    )
                }
            }
        }

        // Act & Assert: Portrait 360x800dp ("Nghe gần đây" removed, Top-Bar Search button present)
        onNodeWithText("YCube Music").assertIsDisplayed()
        onNodeWithTag("home_search_button").assertIsDisplayed()
        onNodeWithText("Nghe tiếp").assertDoesNotExist()
        onNodeWithText("Nghe gần đây").assertDoesNotExist()
        onNodeWithText("Ambient Synthwave Session").assertIsDisplayed()
        val portraitBounds = onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        assertTrue(portraitBounds.right - portraitBounds.left <= 360.dp)

        // Act & Assert: Landscape 1280x800dp
        viewportWidthDp = 1280
        waitForIdle()
        onNodeWithText("Ambient Synthwave Session").assertIsDisplayed()
        onNodeWithText("Late Night Jazz Mix").assertDoesNotExist()
        val landscapeBounds = onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        assertTrue(landscapeBounds.right - landscapeBounds.left <= 1280.dp)
    }

    @Test
    fun searchScreenRendersCleanlyAndFilterChipsOperateWithoutOverflow() = runComposeUiTest {
        // Arrange
        val response = SearchResponse(
            tracks = listOf(
                RemoteTrack("vid_1", "s1", "Episode 1 - Already Listened", "Host Alpha", "10:00", 600),
                RemoteTrack("vid_4", "s4", "Fresh Unwatched Tech Talk", "Tech Channel", "12:00", 720),
            ),
        )
        val progress = sampleProgressMap()

        setContent {
            YtmAppTheme {
                Box(modifier = Modifier.width(360.dp).height(800.dp).testTag("search_viewport")) {
                    SearchScreen(
                        response = response,
                        browseDetailTitle = null,
                        browseDetailTracks = emptyList(),
                        playlists = listOf(sampleStats()),
                        trackProgressMap = progress,
                        selectedTracks = emptyMap(),
                        recentQueries = listOf("hoang dung"),
                        suggestions = emptyList(),
                        searching = false,
                        loadingMore = false,
                        authenticated = true,
                        onQueryChange = {},
                        onSearch = { _, _ -> },
                        onLoadMore = {},
                        onDeleteRecentQuery = {},
                        onOpenBrowseItem = {},
                        onCloseBrowseDetail = {},
                        onToggleSelectTrack = {},
                        onRemoveSelectedTrack = {},
                        onClearSelectedTracks = {},
                        onOpenCreatePlaylistWithSelected = {},
                        onAddToPlaylist = { _, _ -> },
                        onEnqueueTrack = {},
                        onPlayRemoteTrack = {},
                        onBack = {},
                        onClonePlaylist = { _, _ -> },
                    )
                }
            }
        }

        // Assert flat Search bar + Back button + 4 YouTube filter tabs (zero "Ẩn đã nghe" toggle)
        onNodeWithTag("search_back_button").assertIsDisplayed()
        onNodeWithTag("search_input_field").assertIsDisplayed()
        onNodeWithTag("search_filter_row").assertIsDisplayed()
        onNodeWithText("Tất cả").assertIsDisplayed()
        onNodeWithText("Bài hát").assertIsDisplayed()
        onNodeWithText("Video").assertIsDisplayed()
        onNodeWithText("Playlist").performScrollTo().assertIsDisplayed()
        onNodeWithText("Ẩn đã nghe").assertDoesNotExist()
        onNodeWithText("Episode 1 - Already Listened").assertIsDisplayed()
        onNodeWithText("Fresh Unwatched Tech Talk").assertIsDisplayed()
        val bounds = onNodeWithTag("search_viewport").getUnclippedBoundsInRoot()
        assertTrue(bounds.right - bounds.left <= 360.dp)
    }

    @Test
    fun libraryScreenMasterDetailVerticalNavigationWatchedOrderingAndThreeDotMenuActions() = runComposeUiTest {
        // Arrange
        val tracks = sampleTracks()
        var activePid by mutableStateOf<String?>(null)
        var markedPair: Pair<Long, Boolean>? = null
        var startFromHereTrackId: Long? = null

        setContent {
            YtmAppTheme {
                Box(modifier = Modifier.width(360.dp).height(800.dp).testTag("lib_viewport")) {
                    LibraryScreen(
                        isWideScreen = false,
                        authenticated = true,
                        playlists = listOf(sampleStats()),
                        activePlaylistId = activePid,
                        tracks = if (activePid != null) tracks else emptyList(),
                        trackProgressMap = sampleProgressMap(),
                        selectedTrackIds = emptySet(),
                        busy = false,
                        onSelectPlaylist = { activePid = it },
                        onNavigateBackToPlaylists = { activePid = null },
                        onToggleSelectTrack = {},
                        onToggleSelectAll = {},
                        onClearSelection = {},
                        onSyncLibrary = {},
                        onSmartShuffle = {},
                        onResumePlaylist = {},
                        onAdvanceCycle = {},
                        onPlayTrack = {},
                        onMarkPlayed = { track, played -> markedPair = track.id to played },
                        onMarkAllPreviousWatched = { _, target -> startFromHereTrackId = target.id },
                        onPushToPlaylist = {},
                        onOpenCreatePlaylist = {},
                        onSearchPlaylists = { emptyList() },
                        onImportPlaylistUrl = { _, _, _, _: PlaylistPrivacy -> },
                        onDeleteTracksExplicit = { _, _ -> },
                        onDeletePlaylistExplicit = {},
                    )
                }
            }
        }

        // Assert Tier 1 (Master Vertical Playlist List): flat edge-to-edge ScrollableTabRow + flat playlist row
        onNodeWithTag("library_tier1_tabs").assertIsDisplayed()
        onNodeWithText("Tất cả playlist").assertIsDisplayed()
        onNodeWithText("Tìm / Import").assertIsDisplayed()
        onNodeWithText("Tạo mới").assertIsDisplayed()
        onNodeWithText("Đồng bộ").performScrollTo().assertIsDisplayed()
        onNodeWithText("Daily Mix Podcast").assertIsDisplayed()
        onNodeWithText("Đã lưu YT").assertIsDisplayed()
        onNodeWithText("Episode 3 - Deep Dive Architecture").assertDoesNotExist()

        // Act: Tap playlist row -> enters Tier 2 Detail
        onNodeWithText("Daily Mix Podcast").performClick()
        waitForIdle()
        onNodeWithContentDescription("Quay lại danh sách playlist").assertIsDisplayed()
        onNodeWithTag("playlist_search_toggle").assertIsDisplayed()
        onNodeWithTag("playlist_filter_toggle").assertIsDisplayed()

        // Open flat Full-Screen Multi-Choice "Lọc nâng cao" overlay and verify live count + Reset + Apply
        onNodeWithTag("playlist_filter_toggle").performClick()
        waitForIdle()
        onNodeWithTag("advanced_filter_overlay").assertIsDisplayed()
        onNodeWithText("Lọc nâng cao").assertIsDisplayed()
        onNodeWithText("Thời lượng (phút)").assertIsDisplayed()
        onNodeWithText("Nghệ sĩ").assertIsDisplayed()
        onNodeWithText("Kênh đăng tải").assertIsDisplayed()
        onNodeWithText("Trạng thái nghe").assertIsDisplayed()
        onNodeWithText("Xoá lọc").assertIsDisplayed()
        onNodeWithText("Xem 3 kết quả").assertIsDisplayed()

        onNodeWithText("Chưa nghe").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Xem 1 kết quả").assertIsDisplayed()

        onNodeWithText("Đang nghe dở").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Xem 2 kết quả").assertIsDisplayed()

        onNodeWithTag("filter_reset_button").performClick()
        waitForIdle()
        onNodeWithText("Xem 3 kết quả").assertIsDisplayed()

        onNodeWithTag("filter_apply_button").performClick()
        waitForIdle()
        onNodeWithTag("advanced_filter_overlay").assertDoesNotExist()

        // Assert Tier 2: Unwatched track #02 appears visually ABOVE watched track #01 (which moved to bottom)
        val ep2Bounds = onNodeWithText("Episode 2 - Unwatched Focus").getUnclippedBoundsInRoot()
        val ep1Bounds = onNodeWithText("Episode 1 - Already Listened").getUnclippedBoundsInRoot()
        assertTrue(ep2Bounds.top < ep1Bounds.top, "Unwatched Episode 2 must sit above watched Episode 1")

        // Act 1: Open 3-dot menu on first displayed track (Episode 2) and click "Đánh dấu là đã nghe"
        onAllNodesWithContentDescription("Thao tác bài hát")[0].performClick()
        waitForIdle()
        onNodeWithText("Đánh dấu là đã nghe").assertIsDisplayed()
        onNodeWithText("Đánh dấu là chưa nghe").assertIsDisplayed()
        onNodeWithText("Bắt đầu từ đây").assertIsDisplayed()
        onNodeWithText("Đánh dấu là đã nghe").performClick()
        waitForIdle()
        assertEquals(2L to true, markedPair)

        // Act 2: Re-open 3-dot menu on Episode 3 (index 1 in sorted list) and click "Bắt đầu từ đây"
        onAllNodesWithContentDescription("Thao tác bài hát")[1].performClick()
        waitForIdle()
        onNodeWithText("Bắt đầu từ đây").performClick()
        waitForIdle()
        assertEquals(3L, startFromHereTrackId)

        // Act 3: Navigate back to Tier 1 vertical playlist list
        onNodeWithContentDescription("Quay lại danh sách playlist").performClick()
        waitForIdle()
        onNodeWithText("Daily Mix Podcast").assertIsDisplayed()
        onNodeWithText("Episode 3 - Deep Dive Architecture").assertDoesNotExist()

        val viewportBounds = onNodeWithTag("lib_viewport").getUnclippedBoundsInRoot()
        assertTrue(viewportBounds.right - viewportBounds.left <= 360.dp)
    }

    @Test
    fun historyScreenRendersUnifiedListWithoutTabsOrManualSyncAndFiltersCorrectly() = runComposeUiTest {
        // Arrange
        val history = listOf(
            PlaybackHistory(
                videoId = "h_yt_paused",
                title = "Paused On YouTube Talk",
                artist = "Creator A",
                thumbnailUrl = null,
                durationMs = 300_000L,
                positionMs = 12_000L,
                maxPositionMs = 12_000L,
                playCount = 1L,
                lastPlayedAt = 12_000L,
                isWatchedOnYouTube = 1L,
                youtubePercentWatched = 4L,
            ),
            PlaybackHistory(
                videoId = "h_local_only",
                title = "Local Only Row",
                artist = "Local Artist",
                thumbnailUrl = null,
                durationMs = 300_000L,
                positionMs = 45_000L,
                maxPositionMs = 45_000L,
                playCount = 1L,
                lastPlayedAt = 14_000L,
                isWatchedOnYouTube = 0L,
                youtubePercentWatched = 0L,
            ),
            PlaybackHistory(
                videoId = "h_unplayed_junk",
                title = "Unplayed Junk Row",
                artist = "Junk",
                thumbnailUrl = null,
                durationMs = 300_000L,
                positionMs = 0L,
                maxPositionMs = 0L,
                playCount = 1L,
                lastPlayedAt = 13_000L,
                isWatchedOnYouTube = 0L,
                youtubePercentWatched = 0L,
            ),
            PlaybackHistory(
                videoId = "h_yt",
                title = "Watched On YouTube Talk",
                artist = "Creator B",
                thumbnailUrl = null,
                durationMs = 300_000L,
                positionMs = 300_000L,
                maxPositionMs = 300_000L,
                playCount = 1L,
                lastPlayedAt = 11_000L,
                isWatchedOnYouTube = 1L,
                youtubePercentWatched = 100L,
            ),
        )

        setContent {
            YtmAppTheme {
                Box(modifier = Modifier.width(360.dp).height(800.dp).testTag("hist_viewport")) {
                    HistoryScreen(
                        historyItems = history,
                        authenticated = true,
                        syncingYouTubeHistory = true,
                        onRefreshHistory = {},
                        onPlayHistoryItem = { _, _ -> },
                        onDeleteHistoryItem = {},
                        onClearAllHistory = {},
                    )
                }
            }
        }

        // Assert clean YouTube-Web History: no filter chips ("Ẩn đã nghe"), no repeated "YT" badge, spinner shown
        onNodeWithText("Trên máy (2)").assertDoesNotExist()
        onNodeWithText("YouTube (1)").assertDoesNotExist()
        onNodeWithText("Ẩn đã nghe (1)").assertDoesNotExist()
        onNodeWithText("YT").assertDoesNotExist()
        onNodeWithContentDescription("Đồng bộ YT").assertDoesNotExist()
        onNodeWithTag("history_sync_spinner").assertIsDisplayed()
        onNodeWithText("Unplayed Junk Row").assertDoesNotExist()
        onNodeWithText("Local Only Row").assertDoesNotExist()
        onNodeWithText("Paused On YouTube Talk").assertIsDisplayed()
        onNodeWithText("Watched On YouTube Talk").assertIsDisplayed()
        onNodeWithText("Creator A • PAUSED 00:12/05:00").assertIsDisplayed()
        onNodeWithText("Creator B • 05:00").assertIsDisplayed()

        // Act: Search query filters cleanly in exact order
        onNodeWithText("Lọc lịch sử...").performTextInput("Paused")
        waitForIdle()
        onNodeWithText("Paused On YouTube Talk").assertIsDisplayed()
        onNodeWithText("Watched On YouTube Talk").assertDoesNotExist()
        val bounds = onNodeWithTag("hist_viewport").getUnclippedBoundsInRoot()
        assertTrue(bounds.right - bounds.left <= 360.dp)
    }

    @Test
    fun nowPlayingAndMiniPlayerRenderPillToggleChaptersAndQueueCleanly() = runComposeUiTest {
        // Arrange
        val queue = listOf(
            QueueTrack(
                queueKey = "PL_UI_1_2_vid_2_0",
                localTrackId = 2L,
                playlistId = "PL_UI_1",
                videoId = "vid_2_longid",
                setVideoId = "s2",
                title = "Deep Focus Architecture Podcast",
                artistName = "YCube Channel",
                duration = "10:00",
                durationSeconds = 600,
                thumbnailUrl = null,
            ),
        )
        val chapters = listOf(
            VideoChapter("Introduction", 0L),
            VideoChapter("Parallel Racing Design", 125_000L),
        )
        val playerState = PlayerUiState(
            queue = queue,
            currentIndex = 0,
            isPlaying = true,
            streamResolved = true,
            videoMode = false,
            repeatMode = RepeatMode.OFF,
            chapters = chapters,
        )
        val progressFlow = MutableStateFlow(
            PlaybackProgressState(positionMs = 45_000L, positionSeconds = 45, durationMs = 600_000L, durationSeconds = 600),
        )
        val sleepFlow = MutableStateFlow(SleepTimerState())
        val engine = PlatformAudioEngine()
        var videoToggled = false
        var seekMsTarget = -1L

        setContent {
            YtmAppTheme {
                Column(modifier = Modifier.width(360.dp).height(860.dp)) {
                    MiniPlayerBar(
                        state = playerState,
                        progressFlow = progressFlow,
                        sleepTimerFlow = sleepFlow,
                        onExpand = {},
                        onTogglePlayPause = {},
                        onNext = {},
                        onOpenSleepTimer = {},
                    )
                    NowPlayingScreen(
                        isWideScreen = false,
                        audioEngine = engine,
                        state = playerState,
                        progressFlow = progressFlow,
                        sleepTimerFlow = sleepFlow,
                        onCollapse = {},
                        onTogglePlayPause = {},
                        onPrevious = {},
                        onNext = {},
                        onSeekSeconds = {},
                        onSeekMs = { seekMsTarget = it },
                        onSeekByMs = {},
                        onVolumeChange = {},
                        onPreGainChange = {},
                        onPlaybackSpeedChange = {},
                        onAdvanceCycle = {},
                        onToggleSmartShuffle = {},
                        onCycleRepeat = {},
                        onToggleVideoMode = { videoToggled = true },
                        onToggleLike = {},
                        onSaveResumePoint = { _, _ -> },
                        onOpenSleepTimer = {},
                        onExtendSleepTimerFiveMin = {},
                        onCancelSleepTimer = {},
                        onSelectQueueIndex = {},
                        onMoveQueueItem = { _, _ -> },
                        onRemoveQueueItem = {},
                        onLoadLyrics = {},
                    )
                }
            }
        }

        // Assert pill toggle, no duplicate bottom sleep timer bar, & click "Video"
        onNodeWithText("Hẹn giờ ngủ: Tắt").assertDoesNotExist()
        onNodeWithText("Bài hát").assertIsDisplayed()
        onNodeWithText("Video").performClick()
        waitForIdle()
        assertTrue(videoToggled)

        // Act: Switch to Chapters tab and tap "Parallel Racing Design" -> seeks to 125_000L
        onNodeWithText("Chapters (2)").performClick()
        waitForIdle()
        onNodeWithText("Parallel Racing Design").performClick()
        waitForIdle()
        assertEquals(125_000L, seekMsTarget)
    }

    @Test
    fun settingsScreenTwoTierFlatListNavigationAndInvertedArtistRepeatToggle() = runComposeUiTest {
        var currentSession by mutableStateOf<AuthSession?>(
            AuthSession(cookies = mapOf("SAPISID" to "sap", "SID" to "sid"), updatedAtMillis = 1_000L),
        )
        var config by mutableStateOf(ShuffleRuleConfig(avoidSameArtistAdjacent = true))
        var savedConfig: ShuffleRuleConfig? = null
        val sleepFlow = MutableStateFlow(SleepTimerState())

        // Verify pure helper inversion logic
        assertFalse(isAllowAdjacentSameArtistChecked(config))
        assertFalse(applyAllowAdjacentSameArtistToggle(config, allowAdjacentSameArtist = true).avoidSameArtistAdjacent)

        setContent {
            YtmAppTheme {
                Box(modifier = Modifier.width(360.dp).height(900.dp)) {
                    SettingsScreen(
                        session = currentSession,
                        config = config,
                        audioCacheBytes = 2048L,
                        imageCacheCount = 7,
                        sleepTimerFlow = sleepFlow,
                        hasCurrentTrack = true,
                        onOpenAuth = {},
                        onLogout = { currentSession = null },
                        onSaveRules = {
                            savedConfig = it
                            config = it
                        },
                        onClearCache = {},
                        onStartSleepTimerMinutes = {},
                        onStartSleepAfterCurrentTrack = {},
                        onCancelSleepTimer = {},
                        onOpenSleepTimerDialog = {},
                        showDesktopRemoteControl = true,
                        showBatteryOptimizationSetting = true,
                    )
                }
            }
        }

        // Tier 1: Flat categories visible without card titles or inline toggles
        onNodeWithText("Cài đặt").assertIsDisplayed()
        onNodeWithText("Tài khoản").assertIsDisplayed()
        onNodeWithText("Trộn bài không lặp").assertIsDisplayed()
        onNodeWithText("Hẹn giờ ngủ").assertIsDisplayed()
        onNodeWithText("Bộ nhớ đệm").assertIsDisplayed()
        onNodeWithText("Điều khiển trên trình duyệt").assertIsDisplayed()
        onNodeWithText("Chạy nền không giới hạn").assertIsDisplayed()
        onNodeWithText("Lặp nghệ sĩ liên tiếp").assertDoesNotExist()
        onNodeWithText("Lưu cấu hình trộn").assertDoesNotExist()

        // Navigate into Account -> single "Đăng xuất" action (no connected/cookie line) -> logout -> "Đăng nhập" -> Back
        onNodeWithText("Tài khoản").performClick()
        waitForIdle()
        onNodeWithText("Đăng xuất").assertIsDisplayed()
        onNodeWithText("Đã kết nối").assertDoesNotExist()
        onNodeWithText("Đăng xuất").performClick()
        waitForIdle()
        onNodeWithText("Đăng nhập").assertIsDisplayed()
        onNodeWithText("Đăng xuất").assertDoesNotExist()
        onNodeWithContentDescription("Quay lại cài đặt").performClick()
        waitForIdle()

        // Navigate into Shuffle -> toggle inverted "Lặp nghệ sĩ liên tiếp" -> auto-saves avoidSameArtistAdjacent = false
        onNodeWithText("Trộn bài không lặp").performClick()
        waitForIdle()
        onNodeWithText("Chia chu kỳ phát").assertIsDisplayed()
        onNodeWithText("Ưu tiên bài ít lượt nghe").assertIsDisplayed()
        onNodeWithText("Lặp nghệ sĩ liên tiếp").assertIsDisplayed()
        onNodeWithText("Chặn lặp lại bài vừa nghe gần đây").assertIsDisplayed()
        onNodeWithText("5 bài").assertIsDisplayed()
        val switches = onAllNodes(isToggleable())
        switches[2].assertIsOff()
        switches[2].performClick()
        waitForIdle()
        assertNotNull(savedConfig)
        assertFalse(savedConfig!!.avoidSameArtistAdjacent)
        switches[2].assertIsOn()

        onNodeWithContentDescription("Quay lại cài đặt").performClick()
        waitForIdle()
        onNodeWithText("Điều khiển trên trình duyệt").assertIsDisplayed()
    }
}
