package com.ytmkmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ytmkmp.api.RemoteBrowseItem
import com.ytmkmp.api.RemoteTrack
import com.ytmkmp.api.SearchFilter
import com.ytmkmp.api.SearchResponse
import com.ytmkmp.data.PlaylistStats

@Composable
fun SearchScreen(
    response: SearchResponse,
    browseDetailTitle: String?,
    browseDetailTracks: List<RemoteTrack>,
    playlists: List<PlaylistStats>,
    selectedTracks: Map<String, RemoteTrack>,
    searching: Boolean,
    authenticated: Boolean,
    onSearch: (String, SearchFilter) -> Unit,
    onOpenBrowseItem: (RemoteBrowseItem) -> Unit,
    onCloseBrowseDetail: () -> Unit,
    onToggleSelectTrack: (RemoteTrack) -> Unit,
    onRemoveSelectedTrack: (String) -> Unit,
    onClearSelectedTracks: () -> Unit,
    onOpenCreatePlaylistWithSelected: () -> Unit,
    onAddToPlaylist: (String, RemoteTrack) -> Unit,
    onEnqueueTrack: (RemoteTrack) -> Unit,
    onPlayRemoteTrack: (RemoteTrack) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(SearchFilter.SONGS) }
    var showReviewDialog by remember { mutableStateOf(false) }
    val selectedList = selectedTracks.values.toList()

    if (showReviewDialog) {
        AlertDialog(
            onDismissRequest = { showReviewDialog = false },
            title = { Text("Đã chọn ${selectedList.size} bài hát") },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(selectedList, key = { it.videoId }) { track ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        ) {
                            RemoteThumbnail(track.thumbnailUrl, track.title, size = 38.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(track.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${track.artistName} · ${track.duration}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    onValueChange = { query = it },
                    placeholder = { Text("Tìm bài hát, nghệ sĩ, album...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            if (!searching && query.isNotBlank()) {
                                onCloseBrowseDetail()
                                onSearch(query, filter)
                            }
                        },
                    ),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        onCloseBrowseDetail()
                        onSearch(query, filter)
                    },
                    enabled = !searching && query.isNotBlank(),
                ) {
                    Text("Tìm")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SearchFilter.entries) { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = {
                            filter = f
                            if (query.isNotBlank()) {
                                onCloseBrowseDetail()
                                onSearch(query, f)
                            }
                        },
                        label = { Text(f.label) },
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
                    tracks = browseDetailTracks,
                    playlists = playlists,
                    selectedVideoIds = selectedTracks.keys,
                    onToggleSelect = onToggleSelectTrack,
                    onPlay = onPlayRemoteTrack,
                    onEnqueue = onEnqueueTrack,
                    onAddToPlaylist = onAddToPlaylist,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (filter == SearchFilter.ARTISTS || filter == SearchFilter.ALBUMS) {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(response.browseItems, key = { it.browseId }) { item ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenBrowseItem(item) }
                                .padding(vertical = 8.dp),
                        ) {
                            RemoteThumbnail(item.thumbnailUrl, item.title, size = 48.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(
                                text = item.kind,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    }
                }
            } else {
                TrackSearchResultList(
                    tracks = response.tracks,
                    playlists = playlists,
                    selectedVideoIds = selectedTracks.keys,
                    onToggleSelect = onToggleSelectTrack,
                    onPlay = onPlayRemoteTrack,
                    onEnqueue = onEnqueueTrack,
                    onAddToPlaylist = onAddToPlaylist,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (selectedList.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Surface(color = MaterialTheme.colorScheme.surface) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Đã chọn ${selectedList.size} bài hát",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = { showReviewDialog = true }) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("Xem lại")
                    }
                    Button(onClick = onOpenCreatePlaylistWithSelected) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("Tạo Playlist Mới")
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackSearchResultList(
    tracks: List<RemoteTrack>,
    playlists: List<PlaylistStats>,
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
        items(tracks, key = { it.videoId }) { track ->
            var menuOpen by remember { mutableStateOf(false) }
            val isChecked = track.videoId in selectedVideoIds

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (isChecked) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                        } else {
                            MaterialTheme.colorScheme.background
                        },
                    )
                    .clickable { onPlay(track) }
                    .padding(vertical = 6.dp, horizontal = 4.dp),
            ) {
                Checkbox(
                    checked = isChecked,
                    onCheckedChange = { onToggleSelect(track) },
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track.artistName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = track.duration,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = { onEnqueue(track) }) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Thêm vào hàng đợi")
                }
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        enabled = playlists.isNotEmpty(),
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
                                    onAddToPlaylist(pl.playlist.id, track)
                                },
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        }
    }
}
