@file:OptIn(ExperimentalFoundationStyleApi::class, ExperimentalLayoutApi::class)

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.style.ExperimentalFoundationStyleApi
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ytmkmp.api.RemoteBrowseItem
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.SearchFilter
import com.ytmkmp.api.SearchResponse
import com.ytmkmp.data.PlaylistStats
import com.ytmkmp.db.PlaybackProgress
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnButton
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnCheckbox
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnChip
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmpty
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyDescription
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyHeader
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnEmptyTitle
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnProgress
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSeparator
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnSpinner
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnText
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextField
import io.github.ronjunevaldoz.shadcncompose.components.ShadcnTextStyle
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonSize
import io.github.ronjunevaldoz.shadcncompose.styles.ButtonVariant
import io.github.ronjunevaldoz.shadcncompose.styles.TextFieldVariant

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
            containerColor = LumenColors.SurfaceElevated,
            shape = RoundedCornerShape(6.dp),
            title = {
                ShadcnText(
                    text = "Đã chọn ${selectedList.size} bài hát",
                    style = ShadcnTextStyle.TitleMedium,
                    color = LumenColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                )
            },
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
                                ShadcnText(
                                    text = track.title,
                                    style = ShadcnTextStyle.BodyMedium,
                                    color = LumenColors.TextPrimary,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                ShadcnText(
                                    text = "${track.artistName} · ${track.duration}",
                                    style = ShadcnTextStyle.BodySmall,
                                    color = LumenColors.TextMuted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ShadcnButton(
                                onClick = { onRemoveSelectedTrack(track.videoId) },
                                variant = ButtonVariant.Ghost,
                                size = ButtonSize.Icon,
                                style = YtmShadcnStyles.ghostIconButton,
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Bỏ tick", tint = LumenColors.TextMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                        ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.5f)))
                    }
                }
            },
            confirmButton = {
                ShadcnButton(
                    onClick = { showReviewDialog = false },
                    variant = ButtonVariant.Outline,
                    size = ButtonSize.Sm,
                    style = YtmShadcnStyles.secondaryButton,
                ) {
                    ShadcnText("Đóng", color = LumenColors.TextPrimary)
                }
            },
            dismissButton = {
                if (selectedList.isNotEmpty()) {
                    ShadcnButton(
                        onClick = {
                            onClearSelectedTracks()
                            showReviewDialog = false
                        },
                        variant = ButtonVariant.Outline,
                        size = ButtonSize.Sm,
                        style = YtmShadcnStyles.secondaryButton,
                    ) {
                        ShadcnText("Bỏ chọn tất cả", color = LumenColors.Danger)
                    }
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LumenColors.Canvas),
    ) {
        Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LumenColors.Canvas)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (onBack != null) {
                    ShadcnButton(
                        onClick = onBack,
                        variant = ButtonVariant.Ghost,
                        size = ButtonSize.Icon,
                        style = YtmShadcnStyles.ghostIconButton,
                        modifier = Modifier.testTag("search_back_button"),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Quay lại",
                            tint = LumenColors.TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                ShadcnTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        onQueryChange(it)
                        showSuggestionsBox = true
                    },
                    placeholder = "Tìm bài hát, video, playlist...",
                    singleLine = true,
                    variant = TextFieldVariant.Default,
                    style = YtmShadcnStyles.flatInput,
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = {
                                    query = ""
                                    onQueryChange("")
                                    showSuggestionsBox = true
                                },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    Icons.Default.Clear,
                                    contentDescription = "Xóa",
                                    tint = LumenColors.TextMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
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
                )
                ShadcnButton(
                    onClick = { submitSearch(query) },
                    enabled = !searching && query.isNotBlank(),
                    variant = ButtonVariant.Default,
                    size = ButtonSize.Icon,
                    style = if (!searching && query.isNotBlank()) YtmShadcnStyles.primaryButton else YtmShadcnStyles.secondaryButton,
                    modifier = Modifier.testTag("search_submit_button"),
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = "Tìm",
                        tint = if (!searching && query.isNotBlank()) LumenColors.OnPrimary else LumenColors.TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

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
                                tint = LumenColors.Primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            ShadcnText(
                                text = sug,
                                style = ShadcnTextStyle.BodyMedium,
                                color = LumenColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
                    }
                }
            }

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.fillMaxWidth().testTag("search_filter_row"),
            ) {
                items(SearchFilter.entries, key = { it.name }) { f ->
                    val tabLabel = if (f == SearchFilter.VIDEOS) "Video" else f.label
                    val selected = filter == f
                    ShadcnChip(
                        label = tabLabel,
                        selected = selected,
                        onClick = {
                            filter = f
                            if (query.isNotBlank()) {
                                submitSearch(query)
                            }
                        },
                        style = if (selected) YtmShadcnStyles.chipSelected else YtmShadcnStyles.chipUnselected,
                    )
                }
            }
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))

            if (searching) {
                ShadcnProgress(value = 0.5f, modifier = Modifier.fillMaxWidth().height(2.dp))
            }

            if (browseDetailTitle != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    ShadcnButton(
                        onClick = onCloseBrowseDetail,
                        variant = ButtonVariant.Ghost,
                        size = ButtonSize.Icon,
                        style = YtmShadcnStyles.ghostIconButton,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = LumenColors.TextPrimary, modifier = Modifier.size(20.dp))
                    }
                    ShadcnText(
                        text = browseDetailTitle,
                        style = ShadcnTextStyle.TitleSmall,
                        color = LumenColors.TextPrimary,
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
                        ShadcnEmpty {
                            ShadcnEmptyHeader {
                                ShadcnEmptyTitle("Tìm kiếm nhạc & playlist")
                                ShadcnEmptyDescription("Nhập từ khóa để tìm bài hát, video hoặc playlist.")
                            }
                        }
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
                                    tint = LumenColors.TextMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                ShadcnText(
                                    text = histQ,
                                    style = ShadcnTextStyle.BodyMedium,
                                    color = LumenColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                ShadcnButton(
                                    onClick = { onDeleteRecentQuery(histQ) },
                                    variant = ButtonVariant.Ghost,
                                    size = ButtonSize.Icon,
                                    style = YtmShadcnStyles.ghostIconButton,
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Xóa lịch sử",
                                        tint = LumenColors.TextMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.45f)))
                        }
                    }
                }
            } else if (filter == SearchFilter.PLAYLIST) {
                if (response.browseItems.isEmpty() && !searching) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        ShadcnEmpty {
                            ShadcnEmptyHeader {
                                ShadcnEmptyTitle("Tìm kiếm Playlist")
                                ShadcnEmptyDescription("Nhập từ khóa và chọn Tìm để tìm playlist cộng đồng / YouTube.")
                            }
                        }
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
                            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.5f)))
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
                            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.5f)))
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
                        ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.5f)))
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
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border))
            Box(modifier = Modifier.fillMaxWidth().background(LumenColors.SurfaceElevated)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Đã chọn ${selectedList.size} bài hát",
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = LumenColors.Primary,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    ShadcnButton(
                        onClick = { showReviewDialog = true },
                        variant = ButtonVariant.Outline,
                        size = ButtonSize.Sm,
                        style = YtmShadcnStyles.secondaryButton,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = null, tint = LumenColors.TextPrimary, modifier = Modifier.size(16.dp))
                        ShadcnText("Xem lại", color = LumenColors.TextPrimary, maxLines = 1)
                    }
                    ShadcnButton(
                        onClick = onOpenCreatePlaylistWithSelected,
                        variant = ButtonVariant.Default,
                        size = ButtonSize.Sm,
                        style = YtmShadcnStyles.primaryButton,
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, tint = LumenColors.OnPrimary, modifier = Modifier.size(16.dp))
                        ShadcnText("Tạo Playlist Mới", color = LumenColors.OnPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1)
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
            ShadcnSpinner(modifier = Modifier.padding(4.dp).size(20.dp))
        } else {
            ShadcnButton(
                onClick = onLoadMore,
                variant = ButtonVariant.Outline,
                size = ButtonSize.Sm,
                style = YtmShadcnStyles.secondaryButton,
            ) {
                ShadcnText("Tải thêm kết quả", color = LumenColors.TextPrimary)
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
            .padding(vertical = 8.dp, horizontal = 12.dp),
    ) {
        RemoteThumbnail(item.thumbnailUrl, item.title, size = 50.dp)
        Column(modifier = Modifier.weight(1f)) {
            ShadcnText(
                text = item.title,
                style = ShadcnTextStyle.BodyMedium,
                color = LumenColors.TextPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            ShadcnText(
                text = item.subtitle.ifBlank { "Playlist" },
                style = ShadcnTextStyle.BodySmall,
                color = LumenColors.TextMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            ShadcnButton(
                onClick = {
                    if (authenticated) {
                        cloneMenuOpen = true
                    } else {
                        onClone(false)
                    }
                },
                enabled = !busy,
                variant = ButtonVariant.Outline,
                size = ButtonSize.Sm,
                style = YtmShadcnStyles.secondaryButton,
            ) {
                Icon(
                    Icons.Default.BookmarkAdd,
                    contentDescription = null,
                    tint = LumenColors.Primary,
                    modifier = Modifier.size(16.dp),
                )
                ShadcnText("Lưu / Clone", color = LumenColors.TextPrimary, maxLines = 1)
            }
            DropdownMenu(
                expanded = cloneMenuOpen,
                onDismissRequest = { cloneMenuOpen = false },
            ) {
                DropdownMenuItem(
                    text = { ShadcnText("Lưu bản sao trên máy", color = LumenColors.TextPrimary) },
                    onClick = {
                        cloneMenuOpen = false
                        onClone(false)
                    },
                )
                DropdownMenuItem(
                    text = { ShadcnText("Clone lên YouTube Music", color = LumenColors.TextPrimary) },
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
            ShadcnSeparator(modifier = Modifier.height(0.5.dp).background(LumenColors.Border.copy(alpha = 0.5f)))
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
            Box(modifier = Modifier.padding(horizontal = 6.dp)) {
                ShadcnCheckbox(
                    checked = isChecked,
                    onCheckedChange = { onToggleSelect() },
                )
            }
        },
        trailingContent = {
            Box {
                ShadcnButton(
                    onClick = { menuOpen = true },
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Icon,
                    style = YtmShadcnStyles.ghostIconButton,
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "Thao tác",
                        tint = LumenColors.TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null, tint = LumenColors.Primary) },
                        text = { ShadcnText("Phát ngay", color = LumenColors.TextPrimary) },
                        onClick = {
                            menuOpen = false
                            onPlay()
                        },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = LumenColors.TextPrimary) },
                        text = { ShadcnText("Thêm vào hàng đợi", color = LumenColors.TextPrimary) },
                        onClick = {
                            menuOpen = false
                            onEnqueue()
                        },
                    )
                    if (playlists.isNotEmpty()) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, tint = LumenColors.TextPrimary) },
                            text = { ShadcnText("Thêm vào Playlist...", color = LumenColors.TextPrimary) },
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
                            text = { ShadcnText(pl.playlist.title, color = LumenColors.TextPrimary) },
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
