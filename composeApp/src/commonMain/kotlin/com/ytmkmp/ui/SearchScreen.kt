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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.RemoteBrowseItem
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.SearchFilter
import com.ytmkmp.api.SearchResponse
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.db.PlaybackProgress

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
    onPlayRemoteQueue: ((List<RemoteTrack>, Int) -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    onClonePlaylist: (RemoteBrowseItem, saveToYouTubeAccount: Boolean) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(SearchFilter.ALL) }
    var showReviewDialog by remember { mutableStateOf(false) }
    var showSuggestionsBox by remember { mutableStateOf(false) }
    val selectedList = selectedTracks.values.toList()
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(onBack) {
        if (onBack != null) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    val visibleSearchTracks = response.tracks
    val visibleBrowseTracks = browseDetailTracks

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
        Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (onBack != null) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(40.dp).testTag("search_back_button"),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Quay lại",
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .background(LumenColors.SurfaceElevated, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        BasicTextField(
                            value = query,
                            onValueChange = {
                                query = it
                                onQueryChange(it)
                                showSuggestionsBox = true
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onBackground,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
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
                                .focusRequester(focusRequester)
                                .onFocusChanged { focusState ->
                                    if (focusState.isFocused) {
                                        showSuggestionsBox = true
                                    }
                                }
                                .testTag("search_input_field"),
                            decorationBox = { innerTextField ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (query.isEmpty()) {
                                        Text(
                                            text = "Tìm bài hát, video, playlist...",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                        )
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    query = ""
                                    onQueryChange("")
                                    showSuggestionsBox = true
                                },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    Icons.Default.Clear,
                                    contentDescription = "Xóa",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
                IconButton(
                    onClick = { submitSearch(query) },
                    enabled = !searching && query.isNotBlank(),
                    modifier = Modifier.size(40.dp).testTag("search_submit_button"),
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = "Tìm",
                        tint = if (!searching && query.isNotBlank()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            // Live YouTube Autocomplete dropdown when typing
            if (showSuggestionsBox && query.isNotBlank() && suggestions.isNotEmpty() && browseDetailTitle == null) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .testTag("search_autocomplete_list"),
                ) {
                    items(suggestions, key = { "sug_$it" }, contentType = { "autocomplete_suggestion" }) { sug ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { submitSearch(sug) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = sug,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    }
                }
            }

            // Flat YouTube ScrollableTabRow filter tabs
            val selectedTabIdx = SearchFilter.entries.indexOf(filter).coerceAtLeast(0)
            ScrollableTabRow(
                selectedTabIndex = selectedTabIdx,
                edgePadding = 16.dp,
                containerColor = MaterialTheme.colorScheme.background,
                contentColor = MaterialTheme.colorScheme.primary,
                indicator = { tabPositions ->
                    if (selectedTabIdx in tabPositions.indices) {
                        TabRowDefaults.SecondaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTabIdx]),
                            height = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
                divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)) },
                modifier = Modifier.fillMaxWidth().testTag("search_filter_row"),
            ) {
                SearchFilter.entries.forEach { f ->
                    val tabLabel = if (f == SearchFilter.VIDEOS) "Video" else f.label
                    Tab(
                        selected = filter == f,
                        onClick = {
                            filter = f
                            if (query.isNotBlank()) {
                                submitSearch(query)
                            }
                        },
                        text = {
                            Text(
                                text = tabLabel,
                                maxLines = 1,
                                fontWeight = if (filter == f) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        selectedContentColor = MaterialTheme.colorScheme.primary,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (searching) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
            }

            if (browseDetailTitle != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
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
                    onPlay = { idx, track ->
                        onPlayRemoteQueue?.invoke(visibleBrowseTracks, idx) ?: onPlayRemoteTrack(track)
                    },
                    onEnqueue = onEnqueueTrack,
                    onAddToPlaylist = onAddToPlaylist,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (query.isBlank() && response.tracks.isEmpty() && response.browseItems.isEmpty() && !searching) {
                if (recentQueries.isEmpty()) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text(
                            text = "Nhập từ khóa để tìm bài hát, video hoặc playlist.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize().testTag("search_history_list")) {
                        items(recentQueries, key = { "hist_q_$it" }, contentType = { "recent_query" }) { histQ ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { submitSearch(histQ) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            ) {
                                Icon(
                                    Icons.Default.History,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = histQ,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { onDeleteRecentQuery(histQ) },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Xóa lịch sử",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                        }
                    }
                }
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
                    itemsIndexed(
                        visibleSearchTracks,
                        key = { _, it -> "tr_${it.videoId}" },
                        contentType = { _, _ -> "search_track_row" },
                    ) { index, track ->
                        TrackSearchRow(
                            track = track,
                            playlists = playlists,
                            isChecked = track.videoId in selectedTracks.keys,
                            onToggleSelect = { onToggleSelectTrack(track) },
                            onPlay = {
                                onPlayRemoteQueue?.invoke(visibleSearchTracks, index)
                                    ?: onPlayRemoteTrack(track)
                            },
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
                    OutlinedButton(
                        onClick = { showReviewDialog = true },
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("Xem lại", maxLines = 1)
                    }
                    Button(
                        onClick = onOpenCreatePlaylistWithSelected,
                        shape = RoundedCornerShape(6.dp),
                    ) {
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
            OutlinedButton(
                onClick = onLoadMore,
                shape = RoundedCornerShape(6.dp),
            ) {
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
                shape = RoundedCornerShape(6.dp),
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
                    text = { Text("Lưu bản sao trên máy") },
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
    onPlay: (Int, RemoteTrack) -> Unit,
    onEnqueue: (RemoteTrack) -> Unit,
    onAddToPlaylist: (String, RemoteTrack) -> Unit,
    modifier: Modifier = Modifier,
) {
    @Suppress("UNUSED_VARIABLE")
    val keepProgressMapRef = trackProgressMap.size
    LazyColumn(
        contentPadding = PaddingValues(bottom = 12.dp),
        modifier = modifier,
    ) {
        itemsIndexed(tracks, key = { _, it -> it.videoId }, contentType = { _, _ -> "browse_track_row" }) { index, track ->
            TrackSearchRow(
                track = track,
                playlists = playlists,
                isChecked = track.videoId in selectedVideoIds,
                onToggleSelect = { onToggleSelect(track) },
                onPlay = { onPlay(index, track) },
                onEnqueue = { onEnqueue(track) },
                onAddToPlaylist = { pid -> onAddToPlaylist(pid, track) },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        }
    }
}

@Composable
private fun TrackSearchRow(
    track: RemoteTrack,
    playlists: List<PlaylistStats>,
    isChecked: Boolean,
    onToggleSelect: () -> Unit,
    onPlay: () -> Unit,
    onEnqueue: () -> Unit,
    onAddToPlaylist: (String) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var playlistPickerOpen by remember { mutableStateOf(false) }
    val subtitle = if (track.duration.isNotBlank() && track.duration != "--:--") {
        "${track.artistName} • ${track.duration}"
    } else {
        track.artistName
    }

    MediaTrackRow(
        title = track.title,
        subtitle = subtitle,
        thumbnailUrl = track.thumbnailUrl,
        progressRatio = 0f,
        isWatched = false,
        isSelected = isChecked,
        badgeText = null,
        badgeIsPrimary = true,
        onClick = onPlay,
        leadingContent = {
            Checkbox(
                checked = isChecked,
                onCheckedChange = { onToggleSelect() },
            )
        },
        trailingContent = {
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "Thao tác",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                        text = { Text("Phát ngay") },
                        onClick = {
                            menuOpen = false
                            onPlay()
                        },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                        text = { Text("Thêm vào hàng đợi") },
                        onClick = {
                            menuOpen = false
                            onEnqueue()
                        },
                    )
                    if (playlists.isNotEmpty()) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null) },
                            text = { Text("Thêm vào Playlist...") },
                            onClick = {
                                menuOpen = false
                                playlistPickerOpen = true
                            },
                        )
                    }
                }
                DropdownMenu(
                    expanded = playlistPickerOpen,
                    onDismissRequest = { playlistPickerOpen = false },
                ) {
                    playlists.forEach { pl ->
                        DropdownMenuItem(
                            text = { Text(pl.playlist.title) },
                            onClick = {
                                playlistPickerOpen = false
                                onAddToPlaylist(pl.playlist.id)
                            },
                        )
                    }
                }
            }
        },
    )
}
