@file:OptIn(androidx.compose.foundation.style.ExperimentalFoundationStyleApi::class)

package com.ytmkmp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSeparator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.ytmkmp.api.InnerTubeClient
import com.ytmkmp.api.InnerTubeJson
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.SearchFilter
import com.ytmkmp.api.SearchResponse
import com.ytmkmp.api.YouTubeHistoryItem
import com.ytmkmp.api.createPlatformHttpClient
import com.ytmkmp.auth.AuthStorage
import com.ytmkmp.auth.WebAuthDialog
import com.ytmkmp.auth.currentUnixMillis
import com.ytmkmp.data.DatabaseDriverFactory
import com.ytmkmp.data.PlaylistRepository
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.data.YouTubePlaylistTrack
import com.ytmkmp.data.buildLiveHistoryDisplayList
import com.ytmkmp.data.createDatabase
import com.ytmkmp.db.PlaybackHistory
import com.ytmkmp.db.PlaybackProgress
import com.ytmkmp.player.BackgroundWebViewHost
import com.ytmkmp.player.PlatformAudioEngine
import com.ytmkmp.player.PlaybackController
import com.ytmkmp.player.PlayerUiState
import com.ytmkmp.player.QueueTrack
import com.ytmkmp.player.VideoSlotBounds
import com.ytmkmp.player.shouldAutoResumeProgress
import com.ytmkmp.player.toQueueTrack
import com.ytmkmp.shuffle.ShuffleEngine
import com.ytmkmp.shuffle.ShuffleRuleConfig
import com.ytmkmp.shuffle.ShuffleTrackCandidate
import com.ytmkmp.ui.CreatePlaylistScreen
import com.ytmkmp.ui.HistoryScreen
import com.ytmkmp.ui.HomeScreen
import com.ytmkmp.ui.ImageMemoryCache
import com.ytmkmp.ui.LibraryScreen
import com.ytmkmp.ui.LumenColors
import com.ytmkmp.ui.MiniPlayerBar
import com.ytmkmp.ui.NowPlayingScreen
import com.ytmkmp.ui.SearchScreen
import com.ytmkmp.ui.SettingsScreen
import com.ytmkmp.ui.SleepTimerDialog
import com.ytmkmp.ui.YtmAppTheme
import com.ytmkmp.ui.isIgnoringBatteryOptimizations
import com.ytmkmp.ui.requestIgnoreBatteryOptimizations
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private enum class AppTab(val label: String) {
    HOME("Trang chủ"),
    LIBRARY("Thư viện"),
    HISTORY("Lịch sử"),
    SETTINGS("Cài đặt"),
}

@Composable
fun YtmKmpApp(
    authStorage: AuthStorage,
    driverFactory: DatabaseDriverFactory,
    audioEngine: PlatformAudioEngine,
    isInPipMode: Boolean = false,
    onEnterPip: (() -> Unit)? = null,
    onPlayerStateChanged: ((PlayerUiState) -> Unit)? = null,
    onControllerReady: ((PlaybackController) -> Unit)? = null,
    sessionReloadSignal: Int = 0,
    openAuthSignal: Int = 0,
    autoPlayVideoId: String? = null,
    playSignal: Int = 0,
    stopSignal: Int = 0,
    verifyHistoryVideoId: String? = null,
    verifyHistorySignal: Int = 0,
) {
    val db = remember { createDatabase(driverFactory) }
    val repository = remember { PlaylistRepository(db) }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    fun showMessage(msg: String) {
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    var session by remember { mutableStateOf(authStorage.loadSession()) }
    var showAuthDialog by remember { mutableStateOf(false) }
    var activeTab by remember { mutableStateOf(AppTab.HOME) }
    var showSearchScreen by remember { mutableStateOf(false) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showNowPlaying by remember { mutableStateOf(false) }
    var showSleepTimerDialog by remember { mutableStateOf(false) }

    var playlists by remember { mutableStateOf<List<PlaylistStats>>(emptyList()) }
    var activePlaylistId by remember { mutableStateOf<String?>(null) }
    var tracks by remember { mutableStateOf<List<YouTubePlaylistTrack>>(emptyList()) }
    var trackProgressMap by remember { mutableStateOf<Map<String, PlaybackProgress>>(emptyMap()) }
    var selectedTrackIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var videoSlotBounds by remember { mutableStateOf<VideoSlotBounds?>(null) }

    var homeRecommendations by remember { mutableStateOf<List<RemoteTrack>>(emptyList()) }
    var homeContinuationToken by remember { mutableStateOf<String?>(null) }
    var homeBrowseIdUsed by remember { mutableStateOf("FEwhat_to_watch") }
    var loadingHome by remember { mutableStateOf(false) }
    var loadingMoreHome by remember { mutableStateOf(false) }

    var searchResponse by remember { mutableStateOf(SearchResponse()) }
    var searchQueryDraft by remember { mutableStateOf("") }
    var submittedSearchQuery by remember { mutableStateOf("") }
    var recentSearchQueries by remember { mutableStateOf<List<String>>(emptyList()) }
    var autocompleteSuggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var browseDetailTitle by remember { mutableStateOf<String?>(null) }
    var browseDetailTracks by remember { mutableStateOf<List<RemoteTrack>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var loadingMoreSearch by remember { mutableStateOf(false) }

    var batchSearchResults by remember { mutableStateOf<List<RemoteTrack>>(emptyList()) }
    var batchSearching by remember { mutableStateOf(false) }
    var batchSelectedTracks by remember { mutableStateOf<Map<String, RemoteTrack>>(linkedMapOf()) }

    var shuffleRules by remember { mutableStateOf(ShuffleRuleConfig()) }
    var liveFeHistory by remember { mutableStateOf<List<YouTubeHistoryItem>>(emptyList()) }
    var syncingYouTubeHistory by remember { mutableStateOf(false) }
    var lastYouTubeSyncAtMs by remember { mutableStateOf(0L) }
    var audioCacheBytes by remember { mutableStateOf(0L) }
    var imageCacheCount by remember { mutableStateOf(0) }
    var delayedHistoryRefreshJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val delayedSyncTrigger = remember { mutableStateOf<(() -> Unit)?>(null) }

    fun scheduleDelayedHistoryRefresh() {
        if (session == null) return
        delayedHistoryRefreshJob?.cancel()
        delayedHistoryRefreshJob = scope.launch {
            delay(4_000L)
            delayedSyncTrigger.value?.invoke()
        }
    }

    suspend fun refreshLocalState(preferredPlaylistId: String? = activePlaylistId) {
        val list = repository.getAllPlaylistsWithStats()
        playlists = list
        val nextId = preferredPlaylistId?.takeIf { id -> list.any { it.playlist.id == id } }
        activePlaylistId = nextId
        tracks = if (nextId != null) repository.getTracks(nextId) else emptyList()
        trackProgressMap = repository.getAllPlaybackProgressMap()
        shuffleRules = repository.getShuffleRules()
        liveFeHistory = repository.getCachedFeHistory()
        lastYouTubeSyncAtMs = repository.getLastYouTubeSyncAt()
        recentSearchQueries = repository.getRecentSearchQueries()
        audioCacheBytes = audioEngine.getCacheSizeBytes()
        imageCacheCount = ImageMemoryCache.count()
    }

    val controller = remember {
        PlaybackController(
            engine = audioEngine,
            repository = repository,
            scope = scope,
            onNotify = ::showMessage,
            onTrackCompletedInPlaylist = { finished ->
                if (finished.playlistId.isNotBlank() && finished.playlistId != "REMOTE" && finished.playlistId != "SINGLE") {
                    refreshLocalState(finished.playlistId)
                }
            },
            onProgressPersisted = {
                trackProgressMap = repository.getAllPlaybackProgressMap()
                playlists = repository.getAllPlaylistsWithStats()
                activePlaylistId?.let { pid ->
                    tracks = repository.getTracks(pid)
                }
            },
            onTrackPlaybackStabilized = { scheduleDelayedHistoryRefresh() },
        )
    }

    val playerState by controller.state.collectAsState()
    val recentHistory = remember(
        liveFeHistory,
        trackProgressMap,
        playerState.currentTrack?.videoId,
        playerState.isPlaying,
    ) {
        val curProg = controller.progress.value
        buildLiveHistoryDisplayList(
            feHistoryItems = liveFeHistory,
            progressMap = trackProgressMap,
            activeTrack = playerState.currentTrack,
            isActivelyPlaying = playerState.isPlaying,
            activePositionMs = curProg.positionMs,
            activeDurationMs = curProg.durationMs,
        )
    }

    LaunchedEffect(controller) {
        onControllerReady?.invoke(controller)
    }

    LaunchedEffect(session) {
        controller.updateSession(session)
    }

    LaunchedEffect(shuffleRules) {
        controller.updateShuffleRules(shuffleRules)
    }

    LaunchedEffect(playerState) {
        onPlayerStateChanged?.invoke(playerState)
    }

    LaunchedEffect(playerState.currentTrack?.videoId, activeTab) {
        if (activeTab == AppTab.SETTINGS || playerState.currentTrack != null) {
            audioCacheBytes = controller.getAudioCacheSizeBytes()
            imageCacheCount = ImageMemoryCache.count()
        }
    }

    LaunchedEffect(searchQueryDraft) {
        val trimmed = searchQueryDraft.trim()
        if (trimmed.isEmpty()) {
            autocompleteSuggestions = emptyList()
            return@LaunchedEffect
        }
        delay(300L)
        autocompleteSuggestions = runCatching {
            repository.fetchAutocompleteSuggestions(trimmed)
        }.getOrDefault(emptyList())
    }

    DisposableEffect(Unit) {
        onDispose {
            controller.release()
        }
    }

    fun loadHomeFeed() {
        scope.launch {
            loadingHome = true
            runCatching { repository.fetchHomeFeedPage(session) }
                .onSuccess { page ->
                    homeRecommendations = page.tracks
                    homeContinuationToken = page.continuationToken
                    homeBrowseIdUsed = page.browseIdUsed
                }
                .onFailure {
                    if (session != null) showMessage("Không tải được gợi ý: ${it.message}")
                }
            loadingHome = false
        }
    }

    fun loadMoreHomeFeed() {
        val token = homeContinuationToken ?: return
        if (loadingMoreHome || loadingHome) return
        scope.launch {
            loadingMoreHome = true
            runCatching {
                repository.fetchHomeFeedPage(
                    session = session,
                    continuationToken = token,
                    preferBrowseId = homeBrowseIdUsed,
                )
            }.onSuccess { page ->
                if (page.tracks.isNotEmpty()) {
                    homeRecommendations = (homeRecommendations + page.tracks).distinctBy { it.videoId }
                }
                homeContinuationToken = page.continuationToken?.takeUnless { it == token }
            }.onFailure {
                homeContinuationToken = null
            }
            loadingMoreHome = false
        }
    }

    fun syncYouTubeHistory(notifyUser: Boolean = true, force: Boolean = false) {
        val activeSession = session
        if (activeSession == null) {
            if (notifyUser) showAuthDialog = true
            return
        }
        if (syncingYouTubeHistory) return
        syncingYouTubeHistory = true
        scope.launch {
            try {
                val now = currentUnixMillis()
                if (!force && lastYouTubeSyncAtMs > 0L && (now - lastYouTubeSyncAtMs) < 60_000L && liveFeHistory.isNotEmpty()) {
                    return@launch
                }
                runCatching { repository.fetchLiveYouTubeWebHistory(activeSession) }
                    .onSuccess { items ->
                        trackProgressMap = repository.getAllPlaybackProgressMap()
                        liveFeHistory = items
                        lastYouTubeSyncAtMs = now
                        if (notifyUser) {
                            showMessage("Đã đồng bộ ${items.size} mục từ Lịch sử YouTube.")
                        }
                    }
                    .onFailure { err ->
                        if (notifyUser) {
                            showMessage("Đồng bộ lịch sử YouTube lỗi: ${err.message}")
                        }
                    }
            } finally {
                syncingYouTubeHistory = false
            }
        }
    }

    delayedSyncTrigger.value = { syncYouTubeHistory(notifyUser = false, force = true) }

    fun loadDirectLibrary(notifyUser: Boolean = false) {
        val activeSession = session ?: return
        scope.launch {
            busy = true
            runCatching { repository.fetchDirectLibraryPlaylists(activeSession) }
                .onSuccess { list ->
                    playlists = list
                    if (notifyUser) {
                        showMessage("Đã tải ${list.size} playlist trực tiếp từ YouTube.")
                    }
                }
                .onFailure { err ->
                    if (notifyUser) showMessage("Tải thư viện lỗi: ${err.message}")
                }
            busy = false
        }
    }

    fun loadDirectPlaylistTracks(pid: String, stagePausedResume: Boolean = true) {
        val activeSession = session
        scope.launch {
            busy = true
            val cachedTracks = repository.getTracks(pid)
            if (cachedTracks.isNotEmpty()) {
                tracks = cachedTracks
            }
            if (activeSession != null) {
                runCatching { repository.fetchDirectPlaylistTracks(activeSession, pid) }
                    .onSuccess { fetched ->
                        tracks = fetched
                        playlists = repository.getAllPlaylistsWithStats()
                        if (stagePausedResume && fetched.isNotEmpty() && !playerState.isPlaying && playerState.activePlaylistId != pid) {
                            controller.preparePlaylistResumePaused(
                                playlistId = pid,
                                tracks = fetched,
                                feHistoryOverride = liveFeHistory.takeIf { it.isNotEmpty() },
                            )
                        }
                    }
                    .onFailure { err ->
                        showMessage("Tải danh sách bài lỗi: ${err.message}")
                    }
            }
            busy = false
        }
    }

    // Initial progress & saved preferences load + direct YouTube library/feed/history load
    LaunchedEffect(Unit) {
        repository.ensureOneTimeHistoryPurgeIfNeeded()
        refreshLocalState()
        controller.restoreSavedAudioSettings()
        if (session != null) {
            loadHomeFeed()
            loadDirectLibrary(notifyUser = false)
            syncYouTubeHistory(notifyUser = false, force = true)
        }
    }

    // Fetch live FEhistory / direct YouTube Library when opening tabs
    LaunchedEffect(activeTab, session) {
        if (activeTab == AppTab.HISTORY && session != null) {
            syncYouTubeHistory(notifyUser = false, force = true)
        } else if (activeTab == AppTab.LIBRARY && session != null && playlists.isEmpty() && !busy) {
            loadDirectLibrary(notifyUser = false)
        }
    }

    // Periodic background Auto-Sync while authenticated
    LaunchedEffect(session) {
        val activeSession = session ?: return@LaunchedEffect
        while (isActive && session === activeSession) {
            delay(60_000L)
            syncYouTubeHistory(notifyUser = false, force = false)
        }
    }

    // Reload tracks when activePlaylistId changes
    LaunchedEffect(activePlaylistId) {
        selectedTrackIds = emptySet()
        tracks = if (activePlaylistId != null) repository.getTracks(activePlaylistId!!) else emptyList()
    }

    LaunchedEffect(sessionReloadSignal) {
        if (sessionReloadSignal > 0) {
            session = authStorage.loadSession()
            if (session != null) {
                loadDirectLibrary(notifyUser = false)
            }
        }
    }

    LaunchedEffect(openAuthSignal) {
        if (openAuthSignal > 0 && session == null) {
            showAuthDialog = true
        }
    }

    LaunchedEffect(autoPlayVideoId, playSignal) {
        val vid = autoPlayVideoId?.trim()?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        delay(800L)
        val rt = RemoteTrack(
            videoId = vid,
            title = "Recap Verification Track ($vid)",
            artistName = "YouTube Music",
            duration = "",
            durationSeconds = 0,
        )
        controller.playSingleTrack(rt.toQueueTrack())
    }

    LaunchedEffect(stopSignal) {
        if (stopSignal > 0) {
            while (controller.state.value.queue.isNotEmpty()) {
                controller.removeQueueItem(0)
            }
        }
    }

    LaunchedEffect(verifyHistoryVideoId, verifyHistorySignal, session) {
        val targetVid = verifyHistoryVideoId?.trim()?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        val activeSession = session ?: return@LaunchedEffect
        val verifyClient = InnerTubeClient(createPlatformHttpClient())
        runCatching {
            val musicItems = runCatching {
                verifyClient.fetchYouTubeMusicHistory(activeSession, maxPages = 1)
            }.getOrDefault(emptyList())
            val allItems = verifyClient.fetchYouTubeWatchHistory(activeSession, maxPages = 1)
            musicItems to allItems
        }.onSuccess { (musicItems, items) ->
            val musicIndex = musicItems.indexOfFirst { it.videoId == targetVid }
            val musicRank = if (musicIndex >= 0) musicIndex + 1 else -1
            val index = items.indexOfFirst { it.videoId == targetVid }
            val rank = if (index >= 0) index + 1 else -1
            val matched = musicRank > 0 || rank > 0
            val musicTopSummary = musicItems.take(5).joinToString(" | ") { "${it.videoId}:${it.title}(${it.percentDurationWatched}%)" }
            val topSummary = items.take(5).joinToString(" | ") { "${it.videoId}:${it.title}(${it.percentDurationWatched}%)" }
            println(
                "RECAP_VERIFY target=$targetVid matched=$matched musicRank=$musicRank rank=$rank inTop3=${musicRank in 1..3 || rank in 1..3} musicTotal=${musicItems.size} total=${items.size} musicTop=[$musicTopSummary] top=[$topSummary]",
            )
        }.onFailure { err ->
            println("RECAP_VERIFY_ERROR target=$targetVid error=${err.message}")
        }
    }

    YtmAppTheme {
        Box(modifier = Modifier.fillMaxSize()) {
            BackgroundWebViewHost(
                engine = audioEngine,
                videoSlotBounds = videoSlotBounds,
                isInPipMode = isInPipMode,
                videoModeActive = showNowPlaying && playerState.videoMode && playerState.currentTrack != null && !playerState.currentTrack!!.isDemoTrack,
            )
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(0f)
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
            val isWide = maxWidth >= 840.dp

            LaunchedEffect(isWide, activeTab, playlists.size) {
                if (isWide && activeTab == AppTab.LIBRARY && activePlaylistId == null && playlists.isNotEmpty()) {
                    activePlaylistId = playlists.first().playlist.id
                }
            }

            Scaffold(
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (!showNowPlaying) {
                        Column {
                            MiniPlayerBar(
                                state = playerState,
                                progressFlow = controller.progress,
                                sleepTimerFlow = controller.sleepTimer,
                                onExpand = {
                                    if (playerState.currentTrack != null) {
                                        showNowPlaying = true
                                    }
                                },
                                onTogglePlayPause = { controller.togglePlayPause() },
                                onNext = { controller.next() },
                                onOpenSleepTimer = { showSleepTimerDialog = true },
                            )

                            if (!isWide) {
                                ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))
                                NavigationBar(
                                    containerColor = LumenColors.Canvas,
                                    tonalElevation = 0.dp,
                                ) {
                                    AppTab.entries.forEach { tab ->
                                        val icon = when (tab) {
                                            AppTab.HOME -> Icons.Default.Home
                                            AppTab.LIBRARY -> Icons.Default.LibraryMusic
                                            AppTab.HISTORY -> Icons.Default.History
                                            AppTab.SETTINGS -> Icons.Default.Settings
                                        }
                                        NavigationBarItem(
                                            selected = !showCreatePlaylist && !showSearchScreen && activeTab == tab,
                                            onClick = {
                                                showCreatePlaylist = false
                                                showSearchScreen = false
                                                activeTab = tab
                                            },
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = LumenColors.Primary,
                                                selectedTextColor = LumenColors.Primary,
                                                indicatorColor = Color.Transparent,
                                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            ),
                                            icon = { Icon(icon, contentDescription = tab.label) },
                                            label = { Text(tab.label, maxLines = 1) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                    if (isWide && !showNowPlaying) {
                        NavigationRail(modifier = Modifier.fillMaxHeight()) {
                            AppTab.entries.forEach { tab ->
                                val icon = when (tab) {
                                    AppTab.HOME -> Icons.Default.Home
                                    AppTab.LIBRARY -> Icons.Default.LibraryMusic
                                    AppTab.HISTORY -> Icons.Default.History
                                    AppTab.SETTINGS -> Icons.Default.Settings
                                }
                                NavigationRailItem(
                                    selected = !showCreatePlaylist && !showSearchScreen && activeTab == tab,
                                    onClick = {
                                        showCreatePlaylist = false
                                        showSearchScreen = false
                                        activeTab = tab
                                    },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = LumenColors.Primary,
                                        selectedTextColor = LumenColors.Primary,
                                        indicatorColor = Color.Transparent,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    icon = { Icon(icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) },
                                )
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            IconButton(onClick = { showAuthDialog = true }) {
                                Icon(
                                    Icons.Default.AccountCircle,
                                    contentDescription = "Tài khoản Google",
                                    tint = if (session != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (session != null) {
                                IconButton(
                                    onClick = {
                                        authStorage.clearSession()
                                        session = null
                                        showMessage("Đã đăng xuất khỏi bộ nhớ local.")
                                    },
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = "Đăng xuất")
                                }
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        if (showCreatePlaylist) {
                            Column(modifier = Modifier.fillMaxSize()) {
                                Surface(color = MaterialTheme.colorScheme.surface) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                                    ) {
                                        IconButton(onClick = { showCreatePlaylist = false }) {
                                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại")
                                        }
                                        Text(
                                            text = "Tạo Playlist Mới & Chọn Bài Hàng Loạt",
                                            style = MaterialTheme.typography.titleMedium,
                                        )
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                                CreatePlaylistScreen(
                                    isWideScreen = isWide,
                                    authenticated = session != null,
                                    searching = batchSearching,
                                    creating = busy,
                                    searchResults = batchSearchResults,
                                    selectedTracks = batchSelectedTracks,
                                    onSearch = { q, filter ->
                                        val activeSession = session ?: return@CreatePlaylistScreen
                                        scope.launch {
                                            batchSearching = true
                                            runCatching { repository.searchRemoteSongs(activeSession, q, filter) }
                                                .onSuccess { batchSearchResults = it }
                                                .onFailure { err -> showMessage("Tìm kiếm lỗi: ${err.message}") }
                                            batchSearching = false
                                        }
                                    },
                                    onToggleSelectTrack = { track ->
                                        val next = LinkedHashMap(batchSelectedTracks)
                                        if (track.videoId in next) {
                                            next.remove(track.videoId)
                                        } else {
                                            next[track.videoId] = track
                                        }
                                        batchSelectedTracks = next
                                    },
                                    onRemoveSelectedTrack = { videoId ->
                                        val next = LinkedHashMap(batchSelectedTracks)
                                        next.remove(videoId)
                                        batchSelectedTracks = next
                                    },
                                    onClearSelectedTracks = {
                                        batchSelectedTracks = linkedMapOf()
                                    },
                                    onCreateAndPush = { title, description, privacy, selected ->
                                        val activeSession = session
                                        if (activeSession == null) {
                                            showAuthDialog = true
                                        } else {
                                            scope.launch {
                                                busy = true
                                                runCatching {
                                                    repository.createAndSyncPlaylist(
                                                        session = activeSession,
                                                        title = title,
                                                        description = description,
                                                        privacy = privacy,
                                                        initialTracks = selected,
                                                    )
                                                }.onSuccess { newId ->
                                                    batchSelectedTracks = linkedMapOf()
                                                    refreshLocalState(newId)
                                                    showCreatePlaylist = false
                                                    activeTab = AppTab.LIBRARY
                                                    showMessage("Đã tạo playlist '$title' (${selected.size} bài) và đẩy lên YouTube Music.")
                                                }.onFailure { err ->
                                                    showMessage("Tạo playlist lỗi: ${err.message}")
                                                }
                                                busy = false
                                            }
                                        }
                                    },
                                    onRequireAuth = { showAuthDialog = true },
                                )
                            }
                        } else if (showSearchScreen) {
                            SearchScreen(
                                response = searchResponse,
                                browseDetailTitle = browseDetailTitle,
                                browseDetailTracks = browseDetailTracks,
                                playlists = playlists,
                                trackProgressMap = trackProgressMap,
                                selectedTracks = batchSelectedTracks,
                                recentQueries = recentSearchQueries,
                                suggestions = autocompleteSuggestions,
                                searching = searching,
                                loadingMore = loadingMoreSearch,
                                authenticated = session != null,
                                onQueryChange = { draft -> searchQueryDraft = draft },
                                onSearch = { q, filter ->
                                    submittedSearchQuery = q
                                    scope.launch {
                                        searching = true
                                        runCatching {
                                            repository.saveSearchQuery(q)
                                            recentSearchQueries = repository.getRecentSearchQueries()
                                            repository.searchCatalog(session, q, filter)
                                        }.onSuccess { searchResponse = it }
                                            .onFailure { err -> showMessage("Tìm kiếm lỗi: ${err.message}") }
                                        searching = false
                                    }
                                },
                                onLoadMore = { filter ->
                                    val token = searchResponse.nextContinuation
                                    if (token != null && !loadingMoreSearch && !searching) {
                                        scope.launch {
                                            loadingMoreSearch = true
                                            runCatching {
                                                repository.searchCatalog(
                                                    session = session,
                                                    query = submittedSearchQuery,
                                                    filter = filter,
                                                    continuationToken = token,
                                                )
                                            }.onSuccess { more ->
                                                val mergedTracks = (searchResponse.tracks + more.tracks).distinctBy { it.videoId }
                                                val mergedBrowse = (searchResponse.browseItems + more.browseItems)
                                                    .distinctBy { it.browseId.removePrefix("VL") }
                                                searchResponse = SearchResponse(
                                                    tracks = mergedTracks,
                                                    browseItems = mergedBrowse,
                                                    nextContinuation = more.nextContinuation,
                                                )
                                            }.onFailure { err ->
                                                showMessage("Tải thêm lỗi: ${err.message}")
                                            }
                                            loadingMoreSearch = false
                                        }
                                    }
                                },
                                onDeleteRecentQuery = { target ->
                                    scope.launch {
                                        repository.deleteSearchQuery(target)
                                        recentSearchQueries = repository.getRecentSearchQueries()
                                    }
                                },
                                onOpenBrowseItem = { item ->
                                    scope.launch {
                                        searching = true
                                        runCatching { repository.fetchBrowseTracks(session, item.browseId) }
                                            .onSuccess { (title, list) ->
                                                browseDetailTitle = title
                                                browseDetailTracks = list
                                            }
                                            .onFailure { err -> showMessage("Không mở được: ${err.message}") }
                                        searching = false
                                    }
                                },
                                onCloseBrowseDetail = {
                                    browseDetailTitle = null
                                    browseDetailTracks = emptyList()
                                },
                                onToggleSelectTrack = { track ->
                                    val next = LinkedHashMap(batchSelectedTracks)
                                    if (track.videoId in next) next.remove(track.videoId) else next[track.videoId] = track
                                    batchSelectedTracks = next
                                },
                                onRemoveSelectedTrack = { vid ->
                                    val next = LinkedHashMap(batchSelectedTracks)
                                    next.remove(vid)
                                    batchSelectedTracks = next
                                },
                                onClearSelectedTracks = { batchSelectedTracks = linkedMapOf() },
                                onOpenCreatePlaylistWithSelected = { showCreatePlaylist = true },
                                onAddToPlaylist = { targetId, remoteTrack ->
                                    val activeSession = session
                                    if (activeSession == null) {
                                        showAuthDialog = true
                                    } else {
                                        scope.launch {
                                            runCatching {
                                                repository.addRemoteTrackToPlaylist(activeSession, targetId, remoteTrack)
                                            }.onSuccess {
                                                refreshLocalState()
                                                showMessage("Đã thêm '${remoteTrack.title}' vào playlist.")
                                            }.onFailure { err ->
                                                showMessage("Thêm bài lỗi: ${err.message}")
                                            }
                                        }
                                    }
                                },
                                onEnqueueTrack = { rt ->
                                    controller.enqueueTrack(rt.toQueueTrack())
                                },
                                onPlayRemoteTrack = { rt ->
                                    controller.playQueue(listOf(rt.toQueueTrack()), startIndex = 0)
                                    if (playerState.videoMode) {
                                        showNowPlaying = true
                                    }
                                },
                                onPlayRemoteQueue = { list, idx ->
                                    controller.playQueue(list.map { it.toQueueTrack() }, startIndex = idx)
                                    if (playerState.videoMode) {
                                        showNowPlaying = true
                                    }
                                },
                                onBack = { showSearchScreen = false },
                                onClonePlaylist = { item, saveToAccount ->
                                    scope.launch {
                                        searching = true
                                        runCatching {
                                            repository.importPlaylistFromUrl(
                                                session = session,
                                                urlOrId = item.browseId,
                                                saveToYouTubeAccount = saveToAccount,
                                                customTitle = item.title,
                                            )
                                        }.onSuccess { (newId, title, count) ->
                                            refreshLocalState(newId)
                                            val dest = if (saveToAccount) "tài khoản YouTube Music & SQLite" else "SQLite cục bộ"
                                            showMessage("Đã lưu '$title' ($count bài) vào $dest.")
                                        }.onFailure { err ->
                                            showMessage("Clone playlist lỗi: ${err.message}")
                                        }
                                        searching = false
                                    }
                                },
                            )
                        } else {
                            when (activeTab) {
                                AppTab.HOME -> HomeScreen(
                                    authenticated = session != null,
                                    loadingHome = loadingHome,
                                    playlists = playlists,
                                    recommendations = homeRecommendations,
                                    recentHistory = recentHistory,
                                    loadingMore = loadingMoreHome,
                                    hasMore = homeContinuationToken != null,
                                    onLoadMore = ::loadMoreHomeFeed,
                                    onOpenSearch = { showSearchScreen = true },
                                    onResumePlaylist = { stats ->
                                        scope.launch {
                                            var plTracks = repository.getTracks(stats.playlist.id)
                                            if (plTracks.isEmpty() && session != null) {
                                                busy = true
                                                plTracks = runCatching {
                                                    repository.fetchDirectPlaylistTracks(session!!, stats.playlist.id)
                                                }.getOrDefault(emptyList())
                                                busy = false
                                            }
                                            if (plTracks.isNotEmpty()) {
                                                activePlaylistId = stats.playlist.id
                                                controller.playPlaylistWithResume(
                                                    playlistId = stats.playlist.id,
                                                    tracks = plTracks,
                                                    feHistoryOverride = liveFeHistory.takeIf { it.isNotEmpty() },
                                                )
                                                showNowPlaying = true
                                            }
                                        }
                                    },
                                    onPlayRemoteTrack = { rt ->
                                        controller.playQueue(listOf(rt.toQueueTrack()), startIndex = 0)
                                        if (playerState.videoMode) {
                                            showNowPlaying = true
                                        }
                                    },
                                    onPlayQueue = { list, idx ->
                                        controller.playQueue(list.map { it.toQueueTrack() }, startIndex = idx)
                                        if (playerState.videoMode) {
                                            showNowPlaying = true
                                        }
                                    },
                                    onEnqueueRemoteTrack = { rt ->
                                        controller.enqueueTrack(rt.toQueueTrack())
                                    },
                                    onPlayHistoryItem = { hist ->
                                        val canResume = shouldAutoResumeProgress(hist.positionMs, hist.durationMs)
                                        val startMs = if (canResume) hist.positionMs else 0L
                                        controller.playQueue(
                                            tracks = listOf(
                                                QueueTrack(
                                                    queueKey = "hist_${hist.videoId}",
                                                    localTrackId = -1L,
                                                    playlistId = "REMOTE",
                                                    videoId = hist.videoId,
                                                    setVideoId = null,
                                                    title = hist.title,
                                                    artistName = hist.artist,
                                                    duration = formatHistoryDuration(hist.durationMs),
                                                    durationSeconds = (hist.durationMs / 1000L).toInt(),
                                                    thumbnailUrl = hist.thumbnailUrl,
                                                ),
                                            ),
                                            startIndex = 0,
                                            explicitStartMs = startMs,
                                        )
                                    },
                                    onRefreshRecommendations = ::loadHomeFeed,
                                    onOpenCreatePlaylist = { showCreatePlaylist = true },
                                    onOpenAuth = { showAuthDialog = true },
                                )

                                AppTab.LIBRARY -> LibraryScreen(
                                    isWideScreen = isWide,
                                    authenticated = session != null,
                                    playlists = playlists,
                                    activePlaylistId = activePlaylistId,
                                    tracks = tracks,
                                    trackProgressMap = trackProgressMap,
                                    selectedTrackIds = selectedTrackIds,
                                    busy = busy,
                                    onSelectPlaylist = { pid ->
                                        activePlaylistId = pid
                                        loadDirectPlaylistTracks(pid, stagePausedResume = true)
                                    },
                                    onNavigateBackToPlaylists = { activePlaylistId = null },
                                    onToggleSelectTrack = { tid ->
                                        selectedTrackIds = if (tid in selectedTrackIds) {
                                            selectedTrackIds - tid
                                        } else {
                                            selectedTrackIds + tid
                                        }
                                    },
                                    onToggleSelectAll = {
                                        selectedTrackIds = if (selectedTrackIds.size == tracks.size) {
                                            emptySet()
                                        } else {
                                            tracks.map { it.id }.toSet()
                                        }
                                    },
                                    onClearSelection = { selectedTrackIds = emptySet() },
                                    onSyncLibrary = {
                                        val activeSession = session
                                        if (activeSession == null) {
                                            showAuthDialog = true
                                        } else {
                                            loadDirectLibrary(notifyUser = true)
                                        }
                                    },
                                    onQuickCreatePlaylist = { title, privacy ->
                                        val activeSession = session
                                        if (activeSession == null) {
                                            showAuthDialog = true
                                        } else {
                                            scope.launch {
                                                busy = true
                                                runCatching {
                                                    repository.createAndSyncPlaylist(
                                                        session = activeSession,
                                                        title = title,
                                                        privacy = privacy,
                                                    )
                                                }.onSuccess { newId ->
                                                    refreshLocalState(newId)
                                                    showMessage("Đã tạo playlist '$title' trên YouTube.")
                                                }.onFailure { err ->
                                                    showMessage("Tạo playlist lỗi: ${err.message}")
                                                }
                                                busy = false
                                            }
                                        }
                                    },
                                    onSmartShuffle = {
                                        val pid = activePlaylistId ?: return@LibraryScreen
                                        scope.launch {
                                            busy = true
                                            runCatching { repository.smartShuffleLocal(pid) }
                                                .onSuccess { res ->
                                                    val shuffledTracks = repository.getTracks(pid)
                                                    refreshLocalState(pid)
                                                    if (shuffledTracks.isNotEmpty()) {
                                                        controller.playShuffledPlaylistFromStart(pid, shuffledTracks)
                                                    }
                                                    showMessage("Đã trộn thông minh ${res.shufflePlan.shuffledCount} bài · Phát từ bài #1")
                                                }
                                                .onFailure { err ->
                                                    showMessage("Shuffle lỗi: ${err.message}")
                                                }
                                            busy = false
                                        }
                                    },
                                    onPlayFilteredTracks = { filteredTracks, shuffle ->
                                        if (filteredTracks.isNotEmpty()) {
                                            val orderedTracks = if (shuffle) {
                                                val candidates = filteredTracks.map {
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
                                                val byId = filteredTracks.associateBy { it.id }
                                                ShuffleEngine.planShuffle(candidates, emptyList(), shuffleRules)
                                                    .orderedTracks
                                                    .mapNotNull { byId[it.id] }
                                            } else {
                                                filteredTracks
                                            }
                                            val queue = orderedTracks.mapIndexed { idx, t ->
                                                t.toQueueTrack("flt_${idx}_${t.videoId}")
                                            }
                                            controller.playQueue(queue, startIndex = 0)
                                            if (playerState.videoMode) {
                                                showNowPlaying = true
                                            }
                                        }
                                    },
                                    onResumePlaylist = { stats ->
                                        scope.launch {
                                            var plTracks = repository.getTracks(stats.playlist.id)
                                            if (plTracks.isEmpty() && session != null) {
                                                busy = true
                                                plTracks = runCatching {
                                                    repository.fetchDirectPlaylistTracks(session!!, stats.playlist.id)
                                                }.getOrDefault(emptyList())
                                                busy = false
                                            }
                                            if (plTracks.isNotEmpty()) {
                                                activePlaylistId = stats.playlist.id
                                                controller.playPlaylistWithResume(
                                                    playlistId = stats.playlist.id,
                                                    tracks = plTracks,
                                                    feHistoryOverride = liveFeHistory.takeIf { it.isNotEmpty() },
                                                )
                                                showNowPlaying = true
                                            }
                                        }
                                    },
                                    onAdvanceCycle = { pid ->
                                        scope.launch {
                                            busy = true
                                            runCatching { controller.advanceActivePlaylistCycle(pid) }
                                                .onSuccess { refreshLocalState(pid) }
                                                .onFailure { err -> showMessage("Lỗi qua cycle mới: ${err.message}") }
                                            busy = false
                                        }
                                    },
                                    onPlayTrack = { track ->
                                        scope.launch {
                                            controller.playPlaylistWithResume(track.playlistId, tracks, forceTrack = track)
                                        }
                                    },
                                    onMarkPlayed = { track, played ->
                                        scope.launch {
                                            val rolled = repository.markTrackPlayed(track, played)
                                            refreshLocalState(track.playlistId)
                                            if (rolled) {
                                                showMessage("Hoàn tất 100% playlist! Đã tự động chuyển sang Cycle mới.")
                                            }
                                        }
                                    },
                                    onMarkAllPreviousWatched = { playlistId, targetTrack ->
                                        scope.launch {
                                            busy = true
                                            runCatching {
                                                controller.markAllPreviousAsWatched(playlistId, targetTrack.id)
                                            }.onSuccess {
                                                refreshLocalState(playlistId)
                                            }.onFailure { err ->
                                                showMessage("Lỗi đánh dấu các bài trước: ${err.message}")
                                            }
                                            busy = false
                                        }
                                    },
                                    onPushToPlaylist = { targetId ->
                                        val srcId = activePlaylistId ?: return@LibraryScreen
                                        scope.launch {
                                            busy = true
                                            runCatching {
                                                repository.pushTracksToPlaylist(srcId, targetId, selectedTrackIds, session)
                                            }.onSuccess { added ->
                                                selectedTrackIds = emptySet()
                                                refreshLocalState(srcId)
                                                showMessage("Đã đẩy $added bài sang playlist đích.")
                                            }.onFailure { err ->
                                                showMessage("Lỗi đẩy bài: ${err.message}")
                                            }
                                            busy = false
                                        }
                                    },
                                    onOpenCreatePlaylist = { showCreatePlaylist = true },
                                    onSearchPlaylists = { query ->
                                        repository.searchCatalog(session, query, SearchFilter.PLAYLIST).browseItems
                                    },
                                    onImportPlaylistUrl = { urlOrId, saveToAccount, customTitle, privacy ->
                                        scope.launch {
                                            busy = true
                                            runCatching {
                                                repository.importPlaylistFromUrl(
                                                    session = session,
                                                    urlOrId = urlOrId,
                                                    saveToYouTubeAccount = saveToAccount,
                                                    customTitle = customTitle,
                                                    privacy = privacy,
                                                )
                                            }.onSuccess { (newId, title, count) ->
                                                refreshLocalState(newId)
                                                val targetDesc = if (saveToAccount) "tài khoản YouTube Music & SQLite" else "SQLite cục bộ"
                                                showMessage("Đã import '$title' ($count bài) vào $targetDesc.")
                                            }.onFailure { err ->
                                                showMessage("Import lỗi: ${err.message}")
                                            }
                                            busy = false
                                        }
                                    },
                                    onDeleteTracksExplicit = { playlistId, trackIds ->
                                        scope.launch {
                                            busy = true
                                            runCatching {
                                                repository.deleteTracksExplicit(playlistId, trackIds, session)
                                            }.onSuccess { removed ->
                                                selectedTrackIds = selectedTrackIds - trackIds
                                                refreshLocalState(playlistId)
                                                showMessage("Đã xóa $removed bài khỏi playlist.")
                                            }.onFailure { err ->
                                                showMessage("Xóa bài lỗi: ${err.message}")
                                            }
                                            busy = false
                                        }
                                    },
                                    onDeletePlaylistExplicit = { playlistId ->
                                        scope.launch {
                                            busy = true
                                            runCatching {
                                                repository.deletePlaylistExplicit(playlistId, session)
                                            }.onSuccess {
                                                selectedTrackIds = emptySet()
                                                refreshLocalState(null)
                                                showMessage("Đã xóa vĩnh viễn playlist.")
                                            }.onFailure { err ->
                                                showMessage("Xóa playlist lỗi: ${err.message}")
                                            }
                                            busy = false
                                        }
                                    },
                                )

                                AppTab.HISTORY -> HistoryScreen(
                                    historyItems = recentHistory,
                                    authenticated = session != null,
                                    syncingYouTubeHistory = syncingYouTubeHistory,
                                    onRefreshHistory = { syncYouTubeHistory(notifyUser = false, force = true) },
                                    onPlayHistoryItem = { hist, resumeFromSaved ->
                                        val startMs = if (resumeFromSaved) hist.positionMs else 0L
                                        controller.playQueue(
                                            tracks = listOf(
                                                QueueTrack(
                                                    queueKey = "hist_${hist.videoId}",
                                                    localTrackId = -1L,
                                                    playlistId = "REMOTE",
                                                    videoId = hist.videoId,
                                                    setVideoId = null,
                                                    title = hist.title,
                                                    artistName = hist.artist,
                                                    duration = formatHistoryDuration(hist.durationMs),
                                                    durationSeconds = (hist.durationMs / 1000L).toInt(),
                                                    thumbnailUrl = hist.thumbnailUrl,
                                                ),
                                            ),
                                            startIndex = 0,
                                            explicitStartMs = startMs,
                                        )
                                        showNowPlaying = true
                                    },
                                    onPlayHistoryQueue = { items, index, resumeFromSaved ->
                                        val target = items.getOrNull(index)
                                        val startMs = if (resumeFromSaved && target != null) target.positionMs else 0L
                                        val queue = items.map { h ->
                                            QueueTrack(
                                                queueKey = "hist_${h.videoId}",
                                                localTrackId = -1L,
                                                playlistId = "REMOTE",
                                                videoId = h.videoId,
                                                setVideoId = null,
                                                title = h.title,
                                                artistName = h.artist,
                                                duration = formatHistoryDuration(h.durationMs),
                                                durationSeconds = (h.durationMs / 1000L).toInt(),
                                                thumbnailUrl = h.thumbnailUrl,
                                            )
                                        }
                                        controller.playQueue(
                                            tracks = queue,
                                            startIndex = index,
                                            explicitStartMs = startMs,
                                        )
                                        showNowPlaying = true
                                    },
                                    onDeleteHistoryItem = { videoId ->
                                        val nextFe = liveFeHistory.filterNot { it.videoId == videoId }
                                        repository.updateCachedFeHistory(nextFe)
                                        liveFeHistory = nextFe
                                        scope.launch {
                                            repository.deletePlaybackHistoryItem(videoId)
                                        }
                                    },
                                    onClearAllHistory = {
                                        repository.updateCachedFeHistory(emptyList())
                                        liveFeHistory = emptyList()
                                        scope.launch {
                                            repository.clearAllPlaybackHistory()
                                            showMessage("Đã xóa danh sách lịch sử hiển thị.")
                                        }
                                    },
                                )

                                AppTab.SETTINGS -> SettingsScreen(
                                    session = session,
                                    config = shuffleRules,
                                    recentHistory = recentHistory,
                                    audioCacheBytes = audioCacheBytes,
                                    imageCacheCount = imageCacheCount,
                                    sleepTimerFlow = controller.sleepTimer,
                                    hasCurrentTrack = playerState.currentTrack != null,
                                    defaultPlaybackQuality = playerState.playbackQuality,
                                    onPlaybackQualityChange = { controller.setPlaybackQuality(it) },
                                    onOpenAuth = { showAuthDialog = true },
                                    onLogout = {
                                        authStorage.clearSession()
                                        session = null
                                        scope.launch {
                                            repository.clearDirectMemoryCache()
                                            refreshLocalState(null)
                                        }
                                        showMessage("Đã đăng xuất.")
                                    },
                                    onSaveRules = { updated ->
                                        scope.launch {
                                            repository.saveShuffleRules(updated)
                                            shuffleRules = updated
                                        }
                                    },
                                    onClearCache = {
                                        val freed = controller.clearAudioCache()
                                        ImageMemoryCache.clear()
                                        audioCacheBytes = controller.getAudioCacheSizeBytes()
                                        imageCacheCount = ImageMemoryCache.count()
                                        showMessage("Đã giải phóng ${freed / 1024} KB bộ nhớ đệm.")
                                    },
                                    onStartSleepTimerMinutes = { mins -> controller.startSleepTimerMinutes(mins) },
                                    onStartSleepAfterCurrentTrack = { controller.startSleepAfterCurrentTrack() },
                                    onCancelSleepTimer = { controller.cancelSleepTimer() },
                                    onOpenSleepTimerDialog = { showSleepTimerDialog = true },
                                    onRequestUnrestrictedBackground = {
                                        val already = isIgnoringBatteryOptimizations()
                                        val ok = if (already) {
                                            showMessage("Ứng dụng đã được bật chạy nền không giới hạn.")
                                            true
                                        } else {
                                            requestIgnoreBatteryOptimizations().also { launched ->
                                                if (!launched) {
                                                    showMessage("Không mở được cài đặt tối ưu hóa pin.")
                                                }
                                            }
                                        }
                                        ok
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (showNowPlaying && playerState.currentTrack != null) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    NowPlayingScreen(
                        isWideScreen = isWide,
                        audioEngine = audioEngine,
                        state = playerState,
                        progressFlow = controller.progress,
                        sleepTimerFlow = controller.sleepTimer,
                        onCollapse = { showNowPlaying = false },
                        onTogglePlayPause = { controller.togglePlayPause() },
                        onPrevious = { controller.previous() },
                        onNext = { controller.next() },
                        onSeekSeconds = { controller.seekTo(it) },
                        onSeekMs = { controller.seekToMs(it) },
                        onSeekByMs = { delta -> controller.seekByMs(delta) },
                        onVolumeChange = { controller.setVolume(it) },
                        onPreGainChange = { controller.setPreGainVolume(it) },
                        onPlaybackSpeedChange = { controller.setPlaybackSpeed(it) },
                        onPlaybackQualityChange = { controller.setPlaybackQuality(it) },
                        onEnterPip = onEnterPip,
                        onVideoSlotBoundsChanged = { videoSlotBounds = it },
                        onAdvanceCycle = { pid ->
                            scope.launch {
                                runCatching { controller.advanceActivePlaylistCycle(pid) }
                                    .onSuccess { refreshLocalState(pid) }
                                    .onFailure { err -> showMessage("Lỗi qua cycle mới: ${err.message}") }
                            }
                        },
                        onToggleSmartShuffle = { controller.toggleSmartShuffle() },
                        onCycleRepeat = { controller.cycleRepeatMode() },
                        onToggleVideoMode = { controller.toggleVideoMode() },
                        onToggleLike = { controller.toggleLikeCurrentTrack() },
                        onSaveResumePoint = { track, mmSs ->
                            scope.launch {
                                repository.saveResumePoint(track.playlistId, track.videoId, mmSs)
                                controller.flushSnapshotSync()
                                refreshLocalState(track.playlistId)
                                showMessage("Đã lưu điểm dừng '${track.title}' @ $mmSs")
                            }
                        },
                        onOpenSleepTimer = { showSleepTimerDialog = true },
                        onExtendSleepTimerFiveMin = { controller.extendSleepTimerMinutes(5) },
                        onCancelSleepTimer = { controller.cancelSleepTimer() },
                        onSelectQueueIndex = { idx -> controller.playAtIndex(idx) },
                        onMoveQueueItem = { from, to -> controller.moveQueueItem(from, to) },
                        onRemoveQueueItem = { idx -> controller.removeQueueItem(idx) },
                        onLoadLyrics = { force -> controller.loadLyricsForCurrentTrack(force) },
                    )
                }
            }

            if (showSleepTimerDialog) {
                SleepTimerDialog(
                    sleepTimerFlow = controller.sleepTimer,
                    currentTrackTitle = playerState.currentTrack?.title,
                    onStartMinutes = { mins -> controller.startSleepTimerMinutes(mins) },
                    onExtendFiveMinutes = { controller.extendSleepTimerMinutes(5) },
                    onStartEndOfTrack = { controller.startSleepAfterCurrentTrack() },
                    onCancel = { controller.cancelSleepTimer() },
                    onDismiss = { showSleepTimerDialog = false },
                )
            }

            if (showAuthDialog) {
                WebAuthDialog(
                    onAuthSuccess = { captured ->
                        authStorage.saveSession(captured)
                        session = captured
                        showAuthDialog = false
                        loadHomeFeed()
                        loadDirectLibrary(notifyUser = false)
                        syncYouTubeHistory(notifyUser = false, force = true)
                        showMessage("Đăng nhập thành công! Đã lưu cookie mã hóa local.")
                    },
                    onDismiss = { showAuthDialog = false },
                )
            }
            }
        }
    }
}

private fun formatHistoryDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).toInt().coerceAtLeast(0)
    if (totalSec <= 0) return "--:--"
    val mins = totalSec / 60
    val secs = totalSec % 60
    return "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
}
