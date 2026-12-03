package com.ytmkmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.RemoteBrowseItem
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.SearchFilter
import com.ytmkmp.api.SearchResponse
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.db.PlaybackProgress
import com.ytmkmp.player.isConsideredWatched

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    response: SearchResponse,
    browseDetailTitle: String?,
    browseDetailTracks: List<RemoteTrack>,
    playlists: List<PlaylistStats>,
    trackProgressMap: Map<String, PlaybackProgress> = emptyMap(),
    selectedTracks: Map<String, RemoteTrack>,
    recentQueries: List<String>,
    suggestions: List<String>,
    searching: Boolean,
    loadingMore: Boolean,
    authenticated: Boolean,
    onQueryChange: (String) -> Unit,
    onSearch: (String, SearchFilter) -> Unit,
    onLoadMore: (SearchFilter) -> Unit,
    onDeleteRecentQuery: (String) -> Unit,
    onOpenBrowseItem: (RemoteBrowseItem) -> Unit,
    onCloseBrowseDetail: () -> Unit,
    onToggleSelectTrack: (RemoteTrack) -> Unit,
    onRemoveSelectedTrack: (String) -> Unit,
    onClearSelectedTracks: () -> Unit,
    onOpenCreatePlaylistWithSelected: () -> Unit,
    onAddToPlaylist: (String, RemoteTrack) -> Unit,
    onEnqueueTrack: (RemoteTrack) -> Unit,
    onPlayRemoteTrack: (RemoteTrack) -> Unit,
    onClonePlaylist: (RemoteBrowseItem, saveToYouTubeAccount: Boolean) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(SearchFilter.ALL) }
    var hideWatched by remember { mutableStateOf(false) }
    var showReviewDialog by remember { mutableStateOf(false) }
    var showSuggestionsBox by remember { mutableStateOf(false) }
    val selectedList = selectedTracks.values.toList()

    fun isRemoteTrackWatched(t: RemoteTrack): Boolean {
        val prog = trackProgressMap[t.videoId] ?: return false
        val effDur = prog.durationMs.takeIf { it > 0L } ?: (t.durationSeconds.coerceAtLeast(0) * 1000L)
        return isConsideredWatched(
            positionMs = prog.positionMs,
            durationMs = effDur,
            youtubePercentWatched = prog.youtubePercentWatched,
            isWatchedOnYouTube = prog.isWatchedOnYouTube != 0L,
        )
    }

    val visibleSearchTracks = remember(response.tracks, hideWatched, trackProgressMap) {
        if (hideWatched) response.tracks.filterNot(::isRemoteTrackWatched) else response.tracks
    }
    val visibleBrowseTracks = remember(browseDetailTracks, hideWatched, trackProgressMap) {
        if (hideWatched) browseDetailTracks.filterNot(::isRemoteTrackWatched) else browseDetailTracks
    }

    fun submitSearch(targetQuery: String) {
        val clean = targetQuery.trim()
        if (clean.isEmpty()) return
        query = clean
        onQueryChange(clean)
        showSuggestionsBox = false
        onCloseBrowseDetail()
        onSearch(clean, filter)
    }

    if (showReviewDialog) {
        AlertDialog(
            onDismissRequest = { showReviewDialog = false },
            title = { Text("Đã chọn ${selectedList.size} bài hát") },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(selectedList, key = { it.videoId }, contentType = { "selected_review_track" }) { track ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().wrapContentHeight().padding(vertical = 8.dp),
                        ) {
                            RemoteThumbnail(track.thumbnailUrl, track.title, size = 38.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(track.title, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                Text("${track.artistName} · ${track.duration}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { onRemoveSelectedTrack(track.videoId) }) {
                                Icon(Icons.Default.Close, contentDescription = "Bỏ tick")
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showReviewDialog = false }) { Text("Đóng") }
            },
            dismissButton = {
                if (selectedList.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            onClearSelectedTracks()
                            showReviewDialog = false
                        },
                    ) { Text("Bỏ chọn tất cả") }
                }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
            Text("Tìm kiếm YouTube Music", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        onQueryChange(it)
                        showSuggestionsBox = true
                    },
                    placeholder = { Text("Tìm bài hát, video YouTube, podcast, playlist...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    query = ""
                                    onQueryChange("")
                                    showSuggestionsBox = true
                                },
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = "Xóa")
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            if (!searching && query.isNotBlank()) {
                                submitSearch(query)
                            }
                        },
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { focusState ->
                            if (focusState.isFocused) {
                                showSuggestionsBox = true
                            }
                        },
                )
                Button(
                    onClick = { submitSearch(query) },
                    enabled = !searching && query.isNotBlank(),
                ) {
                    Text("Tìm")
                }
            }

            // Live YouTube Autocomplete + SQLite Recent Search History panel
            val hasDropdownEntries = if (query.isBlank()) recentQueries.isNotEmpty() else suggestions.isNotEmpty()
            if (showSuggestionsBox && hasDropdownEntries && browseDetailTitle == null) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.small,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                ) {
                    LazyColumn(modifier = Modifier.fillMaxWidth()) {
                        if (query.isBlank()) {
                            items(recentQueries, key = { "hist_q_$it" }, contentType = { "recent_query" }) { histQ ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { submitSearch(histQ) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                ) {
                                    Icon(
                                        Icons.Default.History,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.padding(horizontal = 6.dp))
                                    Text(
                                        text = histQ,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = { onDeleteRecentQuery(histQ) }) {
                                        Icon(Icons.Default.Close, contentDescription = "Xóa lịch sử")
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                            }
                        } else {
                            items(suggestions, key = { "sug_$it" }, contentType = { "autocomplete_suggestion" }) { sug ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { submitSearch(sug) }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Search,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(modifier = Modifier.padding(horizontal = 6.dp))
                                    Text(
                                        text = sug,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SearchFilter.entries, key = { it.name }, contentType = { "search_filter_chip" }) { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = {
                            filter = f
                            if (query.isNotBlank()) {
                                submitSearch(query)
                            }
                        },
                        label = { Text(f.label) },
                    )
                }
                item(key = "hide_watched_chip", contentType = { "search_filter_chip" }) {
                    FilterChip(
                        selected = hideWatched,
                        onClick = { hideWatched = !hideWatched },
                        label = { Text("Ẩn đã xem >30s", maxLines = 1) },
                    )
                }
            }

            if (!authenticated) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Gợi ý: Đăng nhập Google để kết quả tìm kiếm cá nhân hóa và thêm vào playlist trên YouTube Music.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (searching) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (browseDetailTitle != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    IconButton(onClick = onCloseBrowseDetail) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại")
                    }
                    Text(
                        text = browseDetailTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TrackSearchResultList(
                    tracks = visibleBrowseTracks,
                    playlists = playlists,
                    trackProgressMap = trackProgressMap,
                    selectedVideoIds = selectedTracks.keys,
                    onToggleSelect = onToggleSelectTrack,
                    onPlay = onPlayRemoteTrack,
                    onEnqueue = onEnqueueTrack,
                    onAddToPlaylist = onAddToPlaylist,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (filter == SearchFilter.PLAYLIST) {
                if (response.browseItems.isEmpty() && !searching) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text(
                            text = "Nhập từ khóa và chọn Tìm để tìm playlist cộng đồng / YouTube.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    val playlistListState = rememberLazyListState()
                    val reachedEnd by remember(response.nextContinuation, loadingMore, searching) {
                        derivedStateOf {
                            val total = playlistListState.layoutInfo.totalItemsCount
                            val lastVisible = playlistListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                            total > 0 && lastVisible >= total - 4
                        }
                    }
                    LaunchedEffect(reachedEnd, response.nextContinuation, loadingMore, searching) {
                        if (reachedEnd && response.nextContinuation != null && !loadingMore && !searching) {
                            onLoadMore(filter)
                        }
                    }
                    LazyColumn(state = playlistListState, modifier = Modifier.fillMaxSize()) {
                        items(response.browseItems, key = { "pl_${it.browseId}" }, contentType = { "search_playlist_card" }) { item ->
                            PlaylistSearchCard(
                                item = item,
                                authenticated = authenticated,
                                busy = searching,
                                onOpen = { onOpenBrowseItem(item) },
                                onClone = { saveRemote -> onClonePlaylist(item, saveRemote) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                        }
                        if (response.nextContinuation != null || loadingMore) {
                            item(key = "pl_load_more", contentType = "load_more_footer") {
                                SearchLoadMoreFooter(loadingMore = loadingMore, onLoadMore = { onLoadMore(filter) })
                            }
                        }
                    }
                }
            } else {
                val mainListState = rememberLazyListState()
                val reachedEnd by remember(response.nextContinuation, loadingMore, searching) {
                    derivedStateOf {
                        val total = mainListState.layoutInfo.totalItemsCount
                        val lastVisible = mainListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        total > 0 && lastVisible >= total - 4
                    }
                }
                LaunchedEffect(reachedEnd, response.nextContinuation, loadingMore, searching) {
                    if (reachedEnd && response.nextContinuation != null && !loadingMore && !searching) {
                        onLoadMore(filter)
                    }
                }
                LazyColumn(
                    state = mainListState,
                    contentPadding = PaddingValues(bottom = 12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (filter == SearchFilter.ALL && response.browseItems.isNotEmpty()) {
                        items(response.browseItems, key = { "all_pl_${it.browseId}" }, contentType = { "search_playlist_card" }) { item ->
                            PlaylistSearchCard(
                                item = item,
                                authenticated = authenticated,
                                busy = searching,
                                onOpen = { onOpenBrowseItem(item) },
                                onClone = { saveRemote -> onClonePlaylist(item, saveRemote) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                        }
                    }
                    items(visibleSearchTracks, key = { "tr_${it.videoId}" }, contentType = { "search_track_row" }) { track ->
                        TrackSearchRow(
                            track = track,
                            progress = trackProgressMap[track.videoId],
                            playlists = playlists,
                            isChecked = track.videoId in selectedTracks.keys,
                            onToggleSelect = { onToggleSelectTrack(track) },
                            onPlay = { onPlayRemoteTrack(track) },
                            onEnqueue = { onEnqueueTrack(track) },
                            onAddToPlaylist = { pid -> onAddToPlaylist(pid, track) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    }
                    if (response.nextContinuation != null || loadingMore) {
                        item(key = "main_load_more", contentType = "load_more_footer") {
                            SearchLoadMoreFooter(loadingMore = loadingMore, onLoadMore = { onLoadMore(filter) })
                        }
                    }
                }
            }
        }

        if (selectedList.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Surface(color = MaterialTheme.colorScheme.surface) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Đã chọn ${selectedList.size} bài hát",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    OutlinedButton(onClick = { showReviewDialog = true }) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("Xem lại", maxLines = 1)
                    }
                    Button(onClick = onOpenCreatePlaylistWithSelected) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("Tạo Playlist Mới", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchLoadMoreFooter(
    loadingMore: Boolean,
    onLoadMore: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
    ) {
        if (loadingMore) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(4.dp))
        } else {
            OutlinedButton(onClick = onLoadMore) {
                Text("Tải thêm kết quả")
            }
        }
    }
}

@Composable
private fun PlaylistSearchCard(
    item: RemoteBrowseItem,
    authenticated: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    onClone: (saveToYouTubeAccount: Boolean) -> Unit,
) {
    var cloneMenuOpen by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .clickable(onClick = onOpen)
            .padding(vertical = 8.dp, horizontal = 4.dp),
    ) {
        RemoteThumbnail(item.thumbnailUrl, item.title, size = 50.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.subtitle.ifBlank { "Playlist" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            OutlinedButton(
                onClick = {
                    if (authenticated) {
                        cloneMenuOpen = true
                    } else {
                        onClone(false)
                    }
                },
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(
                    Icons.Default.BookmarkAdd,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 4.dp),
                )
                Text("Lưu / Clone", maxLines = 1)
            }
            DropdownMenu(
                expanded = cloneMenuOpen,
                onDismissRequest = { cloneMenuOpen = false },
            ) {
                DropdownMenuItem(
                    text = { Text("Lưu bản sao Local (SQLite)") },
                    onClick = {
                        cloneMenuOpen = false
                        onClone(false)
                    },
                )
                DropdownMenuItem(
                    text = { Text("Clone lên YouTube Music") },
                    onClick = {
                        cloneMenuOpen = false
                        onClone(true)
                    },
                )
            }
        }
    }
}

@Composable
private fun TrackSearchResultList(
    tracks: List<RemoteTrack>,
    playlists: List<PlaylistStats>,
    trackProgressMap: Map<String, PlaybackProgress>,
    selectedVideoIds: Set<String>,
    onToggleSelect: (RemoteTrack) -> Unit,
    onPlay: (RemoteTrack) -> Unit,
    onEnqueue: (RemoteTrack) -> Unit,
    onAddToPlaylist: (String, RemoteTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        contentPadding = PaddingValues(bottom = 12.dp),
        modifier = modifier,
    ) {
        items(tracks, key = { it.videoId }, contentType = { "browse_track_row" }) { track ->
            TrackSearchRow(
                track = track,
                progress = trackProgressMap[track.videoId],
                playlists = playlists,
                isChecked = track.videoId in selectedVideoIds,
                onToggleSelect = { onToggleSelect(track) },
                onPlay = { onPlay(track) },
                onEnqueue = { onEnqueue(track) },
                onAddToPlaylist = { pid -> onAddToPlaylist(pid, track) },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackSearchRow(
    track: RemoteTrack,
    progress: PlaybackProgress?,
    playlists: List<PlaylistStats>,
    isChecked: Boolean,
    onToggleSelect: () -> Unit,
    onPlay: () -> Unit,
    onEnqueue: () -> Unit,
    onAddToPlaylist: (String) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val effDurMs = progress?.durationMs?.takeIf { it > 0L } ?: (track.durationSeconds.coerceAtLeast(0) * 1000L)
    val isWatched = progress != null && isConsideredWatched(
        positionMs = progress.positionMs,
        durationMs = effDurMs,
        youtubePercentWatched = progress.youtubePercentWatched,
        isWatchedOnYouTube = progress.isWatchedOnYouTube != 0L,
    )
    val watchedRatio = when {
        progress != null && effDurMs > 0L && progress.positionMs > 0L ->
            (progress.positionMs.toFloat() / effDurMs.toFloat()).coerceIn(0f, 1f)
        progress != null && progress.youtubePercentWatched > 0L ->
            (progress.youtubePercentWatched.toFloat() / 100f).coerceIn(0f, 1f)
        else -> 0f
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .background(
                if (isChecked) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                } else {
                    MaterialTheme.colorScheme.background
                },
            )
            .clickable(onClick = onPlay)
            .padding(vertical = 8.dp, horizontal = 4.dp),
    ) {
        Checkbox(
            checked = isChecked,
            onCheckedChange = { onToggleSelect() },
        )
        RemoteThumbnail(
            url = track.thumbnailUrl,
            contentDescription = track.title,
            size = 42.dp,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyMedium,
                textDecoration = if (isWatched) TextDecoration.LineThrough else TextDecoration.None,
                color = if (isWatched) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = if (track.duration.isNotBlank()) {
                "${track.artistName} · ${track.duration}"
            } else {
                track.artistName
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isWatched) {
                    WatchedStatusBadge(label = "Đã xem (>30s)")
                }
                if (progress != null && progress.isWatchedOnYouTube != 0L) {
                    YouTubeWatchedBadge(percentWatched = progress.youtubePercentWatched.toInt())
                } else if (progress != null && progress.positionMs > 5_000L) {
                    Text(
                        text = "Đã nghe ${formatMmSs((progress.positionMs / 1000L).toInt())}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (watchedRatio > 0f) {
                Spacer(modifier = Modifier.height(3.dp))
                LinearProgressIndicator(
                    progress = { watchedRatio },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                )
            }
        }
        IconButton(
            onClick = onPlay,
            modifier = Modifier.width(36.dp),
        ) {
            Icon(
                Icons.Default.PlayArrow,
                contentDescription = "Phát / Xem ngay",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        IconButton(
            onClick = onEnqueue,
            modifier = Modifier.width(38.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Thêm vào hàng đợi")
        }
        Box {
            IconButton(
                onClick = { menuOpen = true },
                enabled = playlists.isNotEmpty(),
                modifier = Modifier.width(38.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Thêm vào Playlist")
            }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
            ) {
                playlists.forEach { pl ->
                    DropdownMenuItem(
                        text = { Text(pl.playlist.title) },
                        onClick = {
                            menuOpen = false
                            onAddToPlaylist(pl.playlist.id)
                        },
                    )
                }
            }
        }
    }
}
